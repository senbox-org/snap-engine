package org.esa.snap.dem.dataio.copernicus;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.dataop.dem.ElevationFile;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.dem.dataio.GeoidModel;
import org.esa.snap.dem.dataio.copernicus.copernicus90m.Copernicus90mElevationModelDescriptor;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * The read-failure handler deletes the cached tile file, so it must fire only when the tile's own data cannot be
 * read, never for an unrelated failure of the block load such as the geoid not loading.
 */
public class CopernicusReadFailureHandlerTest {

    private static final int SIZE = 4;

    @Test
    @STTM("SNAP-4411")
    public void unreadableTileDataIsReportedOnceAndNotReadPerSample() {
        final FailingSource source = new FailingSource();
        final CopernicusDirectElevationTile tile =
                new CopernicusDirectElevationTile(null, source, SIZE, SIZE, 0, 0, SIZE, false);
        final List<Exception> reported = new ArrayList<>();
        tile.setReadFailureHandler(e -> {
            assertFalse("the handler must run without the tile lock", Thread.holdsLock(tile));
            reported.add(e);
        });

        for (int i = 0; i < 100; i++) {
            assertThrows(IOException.class, () -> tile.getSample(0, 0));
        }
        assertEquals(CopernicusDirectElevationTile.READ_ATTEMPTS, source.reads);
        assertEquals("a run may stop at the first error: it must be reported then", 1, reported.size());
        assertTrue(reported.get(0) instanceof CopernicusDirectElevationTile.UnreadableTileDataException);
    }

    @Test
    @STTM("SNAP-4411")
    public void passingReadErrorIsNeitherReportedNorSeen() throws Exception {
        final int[] reads = {0};
        final CopernicusTileSource source = new CopernicusTileSource() {
            @Override public int getWidth() { return SIZE; }
            @Override public int getHeight() { return SIZE; }
            @Override public float[] readRows(int y, int rowCount) throws IOException {
                if (++reads[0] == 1) {
                    throw new IOException("network share");
                }
                final float[] rows = new float[SIZE * rowCount];
                java.util.Arrays.fill(rows, 7f);
                return rows;
            }
            @Override public void close() { }
        };
        final CopernicusDirectElevationTile tile =
                new CopernicusDirectElevationTile(null, source, SIZE, SIZE, 0, 0, SIZE, false);
        final List<Exception> reported = new ArrayList<>();
        tile.setReadFailureHandler(reported::add);
        assertEquals(7f, tile.getSample(0, 0), 0f);
        assertTrue(reported.isEmpty());
    }

    @Test
    @STTM("SNAP-4411")
    public void geoidFailureIsNotTakenForAnUnreadableFile() {
        final GeoidFailingModel model = new GeoidFailingModel();
        try {
            final CopernicusDirectElevationTile tile =
                    new CopernicusDirectElevationTile(model, new GoodSource(), SIZE, SIZE, 0, 0, SIZE, true);
            final List<Exception> reported = new ArrayList<>();
            tile.setReadFailureHandler(reported::add);

            for (int i = 0; i < 2 * CopernicusDirectElevationTile.READ_ATTEMPTS; i++) {
                final Exception e = assertThrows(Exception.class, () -> tile.getSample(0, 0));
                assertEquals("geoid unavailable", e.getMessage());
            }
            assertTrue("a geoid failure must not discard the cached DEM file", reported.isEmpty());
        } finally {
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void readFailureCausedByDisposalDuringTheReadIsNotReported() {
        final CopernicusDirectElevationTile[] holder = new CopernicusDirectElevationTile[1];
        final CopernicusTileSource closing = new CopernicusTileSource() {
            @Override public int getWidth() { return SIZE; }
            @Override public int getHeight() { return SIZE; }
            @Override public float[] readRows(int y, int rowCount) throws IOException {
                holder[0].dispose(); // evicted while reading: the source is closed under the read
                throw new IOException("stream closed");
            }
            @Override public void close() { }
        };
        final CopernicusDirectElevationTile tile =
                new CopernicusDirectElevationTile(null, closing, SIZE, SIZE, 0, 0, SIZE, false);
        holder[0] = tile;
        final List<Exception> reported = new ArrayList<>();
        tile.setReadFailureHandler(reported::add);

        for (int i = 0; i < 2 * CopernicusDirectElevationTile.READ_ATTEMPTS; i++) {
            assertThrows(Exception.class, () -> tile.getSample(0, 0));
        }
        assertTrue("a read broken by disposal must not discard the file", reported.isEmpty());
    }

    @Test
    @STTM("SNAP-4411")
    public void programmingErrorInTheReaderIsNotTakenForAnUnreadableFile() {
        final CopernicusTileSource buggy = new CopernicusTileSource() {
            @Override public int getWidth() { return SIZE; }
            @Override public int getHeight() { return SIZE; }
            @Override public float[] readRows(int y, int rowCount) {
                throw new NullPointerException("bug");
            }
            @Override public void close() { }
        };
        final CopernicusDirectElevationTile tile =
                new CopernicusDirectElevationTile(null, buggy, SIZE, SIZE, 0, 0, SIZE, false);
        final List<Exception> reported = new ArrayList<>();
        tile.setReadFailureHandler(reported::add);
        for (int i = 0; i < 2 * CopernicusDirectElevationTile.READ_ATTEMPTS; i++) {
            assertThrows(NullPointerException.class, () -> tile.getSample(0, 0));
        }
        assertTrue(reported.isEmpty());
    }

    @Test
    @STTM("SNAP-4411")
    public void failureOfADisposedTileIsNotReported() {
        final FailingSource source = new FailingSource();
        final CopernicusDirectElevationTile tile =
                new CopernicusDirectElevationTile(null, source, SIZE, SIZE, 0, 0, SIZE, false);
        final List<Exception> reported = new ArrayList<>();
        tile.setReadFailureHandler(reported::add);
        tile.dispose();

        assertThrows(Exception.class, () -> tile.getSample(0, 0));
        assertTrue(reported.isEmpty());
    }

    private static final class FailingSource implements CopernicusTileSource {
        private int reads;
        @Override public int getWidth() { return SIZE; }
        @Override public int getHeight() { return SIZE; }
        @Override public float[] readRows(int y, int rowCount) throws IOException {
            reads++;
            throw new IOException("damaged block");
        }
        @Override public void close() { }
    }

    private static final class GoodSource implements CopernicusTileSource {
        @Override public int getWidth() { return SIZE; }
        @Override public int getHeight() { return SIZE; }
        @Override public float[] readRows(int y, int rowCount) {
            return new float[SIZE * rowCount];
        }
        @Override public void close() { }
    }

    private static final class GeoidFailingModel extends CopernicusElevationModel {
        GeoidFailingModel() {
            super(new Copernicus90mElevationModelDescriptor(), Resampling.NEAREST_NEIGHBOUR);
        }

        @Override
        public GeoidModel getGeoidModel() throws IOException {
            throw new IOException("geoid unavailable");
        }

        @Override
        protected ElevationFile createElevationFile(CopernicusElevationModel model, File localFile, ProductReader reader) {
            return null;
        }

        @Override
        protected int getResolution() {
            return 90;
        }
    }
}
