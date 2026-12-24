/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. http://www.skywatch.com
 *
 * This program is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the Free
 * Software Foundation; either version 3 of the License, or (at your option)
 * any later version.
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for
 * more details.
 *
 * You should have received a copy of the GNU General Public License along
 * with this program; if not, see http://www.gnu.org/licenses/
 */
package org.esa.snap.core.dataop.dem;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.core.util.io.FileUnpacker;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

public class BaseElevationModelBoundsAndNaNTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    @STTM("SNAP-4411")
    public void getElevationRejectsOutOfBoundsLatAndNaNWithoutMutatingGeoPos() throws Exception {
        final BoundedModel model = new BoundedModel(Resampling.NEAREST_NEIGHBOUR, 10, 60.0, -60.0);
        try {
            // South of -60 deg must return NO_DATA_VALUE, not clamp to row RASTER_HEIGHT - 1
            assertEquals(-32768.0, model.getElevation(new GeoPos(-65.0, 10.0)), 0.0);
            assertEquals(-32768.0, model.getElevation(new GeoPos(65.0, 10.0)), 0.0);
            assertEquals(-32768.0, model.getElevation(new GeoPos(45.0, Double.NaN)), 0.0);
            assertEquals(-32768.0, model.getElevation(new GeoPos(Double.NaN, 10.0)), 0.0);

            // Longitude wrapping must not mutate the caller's GeoPos
            final GeoPos eastWrapped = new GeoPos(10.0, 190.0);
            final double e1 = model.getElevation(eastWrapped);
            assertEquals(190.0, eastWrapped.lon, 0.0);
            assertEquals(model.getElevation(new GeoPos(10.0, -170.0)), e1, 0.0);

            final GeoPos westWrapped = new GeoPos(10.0, -190.0);
            final double e2 = model.getElevation(westWrapped);
            assertEquals(-190.0, westWrapped.lon, 0.0);
            assertEquals(model.getElevation(new GeoPos(10.0, 170.0)), e2, 0.0);
        } finally {
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void getSampleDoesNotOverflowAtCopernicus90mUlpBoundaries() throws Exception {
        // 1200 px/tile (same as Copernicus 90m): Math.nextDown(k * 1200.0) * (1.0 / 1200.0) rounds UP to k in IEEE 754
        final BoundedModel model = new BoundedModel(Resampling.NEAREST_NEIGHBOUR, 1200, 90.0, -90.0);
        try {
            final double boundaryX = Math.nextDown(360.0 * 1200.0);
            final double boundaryY = Math.nextDown(180.0 * 1200.0);
            final double sample = model.getSample(boundaryX, boundaryY);
            assertFalse("Boundary pixel must be valid, not NaN or AIOOBE", Double.isNaN(sample));
            assertEquals(model.getSample(360 * 1200 - 1, 180 * 1200 - 1), sample, 0.0);

            // Out-of-bounds returns NaN cleanly rather than throwing AIOOBE
            assertTrue(Double.isNaN(model.getSample(-1.0, 0.0)));
            assertTrue(Double.isNaN(model.getSample(360.0 * 1200.0, 0.0)));
            assertTrue(Double.isNaN(model.getSample(0.0, 180.0 * 1200.0)));
            assertTrue(Double.isNaN(model.getSample(Double.NaN, 0.0)));
        } finally {
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void getSamplesReturnsFalseWhenTileContainsNaN() throws Exception {
        final BoundedModel model = new BoundedModel(Resampling.BILINEAR_INTERPOLATION, 10, 60.0, -60.0);
        model.nanAtPixel = true;
        try {
            final double[][] samples = new double[2][2];
            final boolean allValid = model.getSamples(new int[]{0, 1}, new int[]{0, 1}, samples);
            assertFalse("getSamples must return false when any tile sample is NaN", allValid);
            assertTrue(Double.isNaN(samples[0][0]));
        } finally {
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void elevationFileDisposeHandlesNullTileAndPreventsReload() throws Exception {
        final File dummy = new File(temporaryFolder.getRoot(), "dummy.tif");
        final ElevationFile file = new ElevationFile(dummy, null) {
            @Override
            protected boolean findLocalFile() {
                return true;
            }

            @Override
            protected void getLocalFile() {
                tile = new ElevationTile() {
                    @Override public void dispose() {}
                    @Override public float getSample(int pixelX, int pixelY) { return 42f; }
                    @Override public void clearCache() {}
                };
            }

            @Override
            protected Boolean getRemoteFile() {
                return Boolean.FALSE;
            }
        };
        file.dispose();
        assertNull("Disposed ElevationFile must not reload", file.getTile());
    }

    @Test
    @STTM("SNAP-4411")
    public void fileUnpackerRejectsZipSlipAndRethrowsIOException() throws Exception {
        final File targetDir = temporaryFolder.newFolder("unpack-target");
        final File evilZip = temporaryFolder.newFile("evil.zip");
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(evilZip))) {
            zos.putNextEntry(new ZipEntry("../escaped.txt"));
            zos.write("pwned".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        assertThrows(IOException.class, () -> FileUnpacker.unpackZip(evilZip, targetDir, null));
        assertFalse(new File(targetDir.getParentFile(), "escaped.txt").exists());
    }

    private static final class BoundedModel extends BaseElevationModel {
        private final double maxLat;
        private final double minLat;
        volatile boolean nanAtPixel;

        BoundedModel(Resampling resampling, int tilePixels, double maxLat, double minLat) {
            super(new TestDescriptor(tilePixels, (int) (maxLat - minLat)), resampling);
            this.maxLat = maxLat;
            this.minLat = minLat;
        }

        @Override
        protected void createElevationFile(ElevationFile[][] elevationFiles, int x, int y, File demInstallDir) {
            final int tx = x, ty = y;
            elevationFiles[x][y] = new ElevationFile(new File(demInstallDir, "t_" + x + "_" + y + ".tif"), null) {
                @Override
                protected boolean findLocalFile() {
                    return true;
                }

                @Override
                protected void getLocalFile() {
                    tile = new ElevationTile() {
                        @Override public void dispose() {}
                        @Override public void clearCache() {}
                        @Override
                        public float getSample(int pixelX, int pixelY) {
                            if (nanAtPixel && tx == 0 && ty == 0 && pixelX == 0 && pixelY == 0) {
                                return Float.NaN;
                            }
                            return 100f + tx + ty * 0.01f;
                        }
                    };
                }

                @Override
                protected Boolean getRemoteFile() {
                    return Boolean.FALSE;
                }
            };
        }

        @Override
        public double getIndexX(GeoPos geoPos) {
            return (geoPos.lon + 180.0) * DEGREE_RES_BY_NUM_PIXELS_PER_TILE_X_inv;
        }

        @Override
        public double getIndexY(GeoPos geoPos) {
            return (maxLat - geoPos.lat) * DEGREE_RES_BY_NUM_PIXELS_PER_TILE_Y_inv;
        }

        @Override
        public GeoPos getGeoPos(PixelPos pixelPos) {
            return new GeoPos(maxLat - pixelPos.y * DEGREE_RES_BY_NUM_PIXELS_PER_TILE_Y,
                              pixelPos.x * DEGREE_RES_BY_NUM_PIXELS_PER_TILE_X - 180.0);
        }
    }

    private static final class TestDescriptor implements ElevationModelDescriptor {
        private final int tilePixels;
        private final int numYTiles;

        TestDescriptor(int tilePixels, int numYTiles) {
            this.tilePixels = tilePixels;
            this.numYTiles = numYTiles;
        }

        @Override public String getName() { return "BoundedTest"; }
        @Override public float getNoDataValue() { return -32768f; }
        @Override public int getRasterWidth() { return 360 * tilePixels; }
        @Override public int getRasterHeight() { return numYTiles * tilePixels; }
        @Override public int getTileWidthInDegrees() { return 1; }
        @Override public int getTileWidth() { return tilePixels; }
        @Override public int getNumXTiles() { return 360; }
        @Override public int getNumYTiles() { return numYTiles; }
        @Override public ElevationModel createDem(Resampling resampling) { return null; }
        @Override public boolean canBeDownloaded() { return false; }
        @Override public File getDemInstallDir() { return new File(System.getProperty("java.io.tmpdir")); }
    }
}
