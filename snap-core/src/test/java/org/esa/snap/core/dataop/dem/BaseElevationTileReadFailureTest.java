package org.esa.snap.core.dataop.dem;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.runtime.Config;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assume.assumeTrue;

public class BaseElevationTileReadFailureTest {

    private static final int SIZE = 8;
    private static final float NO_DATA = -32768f;

    @Test
    @STTM("SNAP-4411")
    public void aLineThatKeepsFailingIsAnErrorWithoutLosingTheOtherLines() throws Exception {
        final Model model = new Model();
        final AtomicInteger readsOfBadLine = new AtomicInteger();
        final Product product = productWithBand(new Band("elevation", ProductData.TYPE_FLOAT32, SIZE, SIZE) {
            @Override
            public float[] readPixels(int x, int y, int w, int h, float[] pixels, ProgressMonitor pm) throws IOException {
                if (y == BAD_LINE) {
                    readsOfBadLine.incrementAndGet();
                    throw new IOException("truncated strip");
                }
                Arrays.fill(pixels, 100f);
                return pixels;
            }
        });
        final BaseElevationTile tile = new NoGeoidTile(model, product);
        try {
            for (int i = 0; i < 100; i++) {
                assertThrows("must never become no-data", IOException.class, () -> tile.getSample(0, BAD_LINE));
            }
            assertEquals("a failing line must stop being read after " + BaseElevationTile.MAX_READ_FAILURES
                                 + " failures", BaseElevationTile.MAX_READ_FAILURES, readsOfBadLine.get());
            for (int y = 0; y < SIZE; y++) {
                if (y != BAD_LINE) {
                    assertEquals("good line " + y + " must keep its data", 100f, tile.getSample(0, y), 0f);
                }
            }
        } finally {
            tile.dispose();
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void aPassingReadErrorIsNotSeenByTheCaller() throws Exception {
        final Model model = new Model();
        final AtomicInteger reads = new AtomicInteger();
        final Product product = productWithBand(new Band("elevation", ProductData.TYPE_FLOAT32, SIZE, SIZE) {
            @Override
            public float[] readPixels(int x, int y, int w, int h, float[] pixels, ProgressMonitor pm) throws IOException {
                if (reads.incrementAndGet() < BaseElevationTile.MAX_READ_FAILURES) {
                    throw new IOException("network share");
                }
                Arrays.fill(pixels, 100f);
                return pixels;
            }
        });
        final BaseElevationTile tile = new NoGeoidTile(model, product);
        try {
            assertEquals(100f, tile.getSample(0, 0), 0f);
        } finally {
            tile.dispose();
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void aGeoidFailureDoesNotMarkLinesUnreadableAndRecovers() throws Exception {
        final Model model = new Model();
        final AtomicInteger reads = new AtomicInteger();
        final Product product = productWithBand(new Band("elevation", ProductData.TYPE_FLOAT32, SIZE, SIZE) {
            @Override
            public float[] readPixels(int x, int y, int w, int h, float[] pixels, ProgressMonitor pm) {
                reads.incrementAndGet();
                Arrays.fill(pixels, 100f);
                return pixels;
            }
        });
        final boolean[] geoidAvailable = {false};
        final long[] geoidRetryNanos = {Long.MAX_VALUE};
        final BaseElevationTile tile = new BaseElevationTile(model, product) {
            @Override
            protected void addGravitationalModel(final int index, final float[] line) throws IOException {
                if (!geoidAvailable[0]) {
                    throw new IOException("geoid unavailable");
                }
            }

            @Override
            protected long getGeoidRetryNanos() {
                return geoidRetryNanos[0];
            }
        };
        try {
            assumeTrue("needs the gravitational model enabled",
                       Config.instance().preferences().getBoolean("snap.useDEMGravitationalModel", true));
            for (int i = 0; i < 100; i++) {
                assertThrows(IOException.class, () -> tile.getSample(0, 0));
            }
            assertEquals("while the geoid is failing the line must not be read again per sample", 1, reads.get());

            geoidAvailable[0] = true;
            geoidRetryNanos[0] = 0L;
            assertEquals("a geoid failure must not leave the tile as no-data", 100f, tile.getSample(0, 0), 0f);
        } finally {
            tile.dispose();
            model.dispose();
        }
    }

    private static final int BAD_LINE = 7 % SIZE;

    private static Product productWithBand(final Band band) {
        final Product product = new Product("t", "t", SIZE, SIZE);
        product.addBand(band);
        return product;
    }

    private static final class NoGeoidTile extends BaseElevationTile {
        NoGeoidTile(ElevationModel model, Product product) {
            super(model, product);
        }

        @Override
        protected void addGravitationalModel(int index, float[] line) {
        }
    }

    private static final class Model extends BaseElevationModel {
        Model() {
            super(new Descriptor(), Resampling.NEAREST_NEIGHBOUR);
        }

        @Override
        protected void createElevationFile(ElevationFile[][] files, int x, int y, File demInstallDir) {
        }

        @Override public double getIndexX(GeoPos geoPos) { return geoPos.lon * SIZE; }
        @Override public double getIndexY(GeoPos geoPos) { return (1 - geoPos.lat) * SIZE; }
        @Override public GeoPos getGeoPos(PixelPos pixelPos) { return new GeoPos(1 - pixelPos.y / SIZE, pixelPos.x / SIZE); }
    }

    private static final class Descriptor implements ElevationModelDescriptor {
        @Override public String getName() { return "ReadFailure"; }
        @Override public float getNoDataValue() { return NO_DATA; }
        @Override public int getRasterWidth() { return SIZE; }
        @Override public int getRasterHeight() { return SIZE; }
        @Override public int getTileWidthInDegrees() { return 1; }
        @Override public int getTileWidth() { return SIZE; }
        @Override public int getNumXTiles() { return 1; }
        @Override public int getNumYTiles() { return 1; }
        @Override public ElevationModel createDem(Resampling resampling) { return null; }
        @Override public boolean canBeDownloaded() { return false; }
        @Override public File getDemInstallDir() { return new File("."); }
    }
}
