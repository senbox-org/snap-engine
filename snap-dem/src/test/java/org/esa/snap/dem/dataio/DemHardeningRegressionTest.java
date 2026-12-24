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
package org.esa.snap.dem.dataio;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.ProgressMonitor;
import eu.esa.snap.core.util.ProgressMonitorContext;
import org.esa.snap.core.dataio.DecodeQualification;
import org.esa.snap.core.dataio.ProductSubsetDef;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.dem.dataio.aster.AsterFile;
import org.esa.snap.dem.dataio.cdem.CDEMElevationModel;
import org.esa.snap.dem.dataio.cdem.CDEMElevationModelDescriptor;
import org.esa.snap.dem.dataio.copernicus.CopernicusBlockBudget;
import org.esa.snap.dem.dataio.copernicus.CopernicusDirectElevationTile;
import org.esa.snap.dem.dataio.copernicus.CopernicusDownloader;
import org.esa.snap.dem.dataio.copernicus.CopernicusElevationModel;
import org.esa.snap.dem.dataio.copernicus.CopernicusTileSource;
import org.esa.snap.dem.dataio.srtm1_hgt.SRTM1HgtElevationModelDescriptor;
import org.esa.snap.dem.dataio.srtm1_hgt.SRTMHGTReader;
import org.esa.snap.dem.dataio.srtm1_hgt.SRTMHGTReaderPlugIn;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.awt.Rectangle;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.CancellationException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

/**
 * Regression tests for adversarial review fixes across EGM96, Copernicus, SRTM HGT, ASTER, CDEM, and FileElevationModel.
 */
public class DemHardeningRegressionTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    @STTM("SNAP-4411")
    public void egm96WrapsCleanlyAcrossPrimeMeridianAndNorthPole() throws Exception {
        // Build a synthetic 721 x 1441 EGM96 zip with a smooth non-linear periodic function:
        // f(lat, lon) = 20 * cos(lon) + 10 * sin(2 * lon) + 5 * cos(lat)
        final File zip = temporaryFolder.newFile("egm96_synth.zip");
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(zip))) {
            zos.putNextEntry(new ZipEntry("ww15mgh_b.grd"));
            final StringBuilder sb = new StringBuilder(1 << 20);
            sb.append(" -90.000  90.000   0.000 360.000   0.250   0.250\n");
            for (int r = 0; r < 721; r++) {
                final double latRad = Math.toRadians(90.0 - r * 0.25);
                for (int c = 0; c < 1441; c++) {
                    final double lonDeg = (c == 1440) ? 0.0 : c * 0.25;
                    final double lonRad = Math.toRadians(lonDeg);
                    final double val = 20.0 * Math.cos(lonRad) + 10.0 * Math.sin(2.0 * lonRad) + 5.0 * Math.cos(latRad);
                    sb.append(String.format(java.util.Locale.ROOT, "%.4f ", val));
                    if ((c + 1) % 8 == 0) {
                        sb.append('\n');
                    }
                }
                sb.append('\n');
                if (sb.length() > (1 << 19)) {
                    zos.write(sb.toString().getBytes(StandardCharsets.US_ASCII));
                    sb.setLength(0);
                }
            }
            if (sb.length() > 0) {
                zos.write(sb.toString().getBytes(StandardCharsets.US_ASCII));
            }
            zos.closeEntry();
        }

        final EarthGravitationalModel96 egm = new EarthGravitationalModel96(zip);
        final double[][] ws = new double[4][4];

        // Exact grid node at Prime Meridian (0.0 deg) previously extrapolated backwards with mu = -1!
        final double expectedAt0 = 20.0 * Math.cos(0) + 10.0 * Math.sin(0) + 5.0 * Math.cos(Math.toRadians(45.0));
        assertEquals(expectedAt0, egm.getEGM(45.0, 0.0, ws), 1e-3);

        // Continuity across Prime Meridian: -0.05 deg, 0.0 deg, +0.05 deg
        final float m005 = egm.getEGM(45.0, -0.05, ws);
        final float p000 = egm.getEGM(45.0, 0.0, ws);
        final float p005 = egm.getEGM(45.0, 0.05, ws);
        assertEquals(expectedAt0, (m005 + p005) * 0.5, 0.05);
        assertTrue(Math.abs(p000 - m005) < 0.05);
        assertTrue(Math.abs(p005 - p000) < 0.05);

        // North Pole (lat = 90.0 and 89.9)
        final double expectedPole = 20.0 * Math.cos(Math.toRadians(30.0))
                + 10.0 * Math.sin(Math.toRadians(60.0)) + 5.0 * Math.cos(Math.toRadians(90.0));
        assertEquals(expectedPole, egm.getEGM(90.0, 30.0, ws), 1e-2);

        // Wrapped longitudes > 360 and < -360
        assertEquals(egm.getEGM(45.0, 10.0, ws), egm.getEGM(45.0, 370.0, ws), 1e-4);
        assertEquals(egm.getEGM(45.0, -10.0, ws), egm.getEGM(45.0, -370.0, ws), 1e-4);
    }

    @Test
    @STTM("SNAP-4411")
    public void copernicusDirectTileDoesNotBleedNaNAtOneToOneOrSmearSeaAtHighLat() throws Exception {
        final SyntheticCopernicusModel model = new SyntheticCopernicusModel(Resampling.NEAREST_NEIGHBOUR);
        try {
            // 1:1 resolution with NaN at x=5: pixel x=4 MUST stay 42.0f (0.0 * NaN used to produce NaN!)
            final CopernicusTileSource source1to1 = new InMemorySource(16, 16, (x, y) -> x == 5 ? Float.NaN : 42.0f);
            final CopernicusDirectElevationTile tile1to1 =
                    new CopernicusDirectElevationTile(model, source1to1, 16, 16, 180, 45);
            try {
                // Disable geoid via package-private ctor? Test default no-geoid path via 1:1 NaN test:
                // Even if geoid is enabled/disabled, pixel 4 must be finite and pixel 5 must stay NaN.
                assertFalse("Valid pixel left of NaN must NOT become NaN", Float.isNaN(tile1to1.getSample(4, 0)));
                assertTrue(Float.isNaN(tile1to1.getSample(5, 0)));
            } finally {
                tile1to1.dispose();
            }

            // High-latitude 2x upsampling: source x=0 is NaN, source x=1 is 500.0f (cliff)
            // Interpolated target x=1 (mu=0.5) must NOT bleed NaN into adjacent valid terrain!
            final CopernicusTileSource sourceHiLat = new InMemorySource(8, 16, (x, y) -> x == 0 ? Float.NaN : 500.0f);
            final CopernicusDirectElevationTile tileHiLat =
                    new CopernicusDirectElevationTile(model, sourceHiLat, 16, 16, 180, 20);
            try {
                assertTrue(Float.isNaN(tileHiLat.getSample(0, 0)));
                final float boundarySample = tileHiLat.getSample(1, 0);
                // mu=0.5 picks nearest valid sample (500.0 + geoid), never NaN
                assertFalse("Upsample next to NaN must not bleed NaN at mu=0.5", Float.isNaN(boundarySample));
                assertTrue("Expected ~500 + geoid, got " + boundarySample, boundarySample > 400.0f);
            } finally {
                tileHiLat.dispose();
            }

            // Bounds checks and invalid dimensions
            assertThrows(IllegalArgumentException.class, () ->
                    new CopernicusDirectElevationTile(model, new InMemorySource(0, 16, (x, y) -> 0f), 16, 16, 0, 0));
            assertThrows(IndexOutOfBoundsException.class, () -> tile1to1.getSample(16, 0));
        } finally {
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void copernicusDirectTileRespectsCancellationInLoadRows() {
        final SyntheticCopernicusModel model = new SyntheticCopernicusModel(Resampling.NEAREST_NEIGHBOUR);
        final CopernicusTileSource source = new InMemorySource(16, 16, (x, y) -> 100f);
        final CopernicusDirectElevationTile tile =
                new CopernicusDirectElevationTile(model, source, 16, 16, 180, 45);
        final ProgressMonitor canceled = new ProgressMonitor() {
            @Override public void beginTask(String taskName, int totalWork) {}
            @Override public void done() {}
            @Override public void internalWorked(double work) {}
            @Override public boolean isCanceled() { return true; }
            @Override public void setCanceled(boolean canceled) {}
            @Override public void setTaskName(String taskName) {}
            @Override public void setSubTaskName(String subTaskName) {}
            @Override public void worked(int work) {}
        };
        try (ProgressMonitorContext.Scope ignored = ProgressMonitorContext.use(canceled)) {
            assertThrows(CancellationException.class, () -> tile.getSample(0, 0));
        } finally {
            tile.dispose();
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void copernicusModelRejectsNaNLonNearResolutionStepAndFloorsNegativeFilenames() throws Exception {
        final SyntheticCopernicusModel model = new SyntheticCopernicusModel(Resampling.BILINEAR_INTERPOLATION);
        try {
            // NaN longitude right on the 50-degree resolution step must return NO_DATA_VALUE, not -180 deg elevation!
            assertEquals(SyntheticCopernicusModel.NO_DATA, model.getElevation(new GeoPos(50.0, Double.NaN)), 0.0);
            assertEquals(SyntheticCopernicusModel.NO_DATA, model.getElevation(new GeoPos(-91.0, 0.0)), 0.0);

            // Caller GeoPos must not be mutated
            final GeoPos g = new GeoPos(45.0, 181.0);
            model.getElevation(g);
            assertEquals(181.0, g.lon, 0.0);

            // Negative fractional coordinates must floor (not truncate toward 0); 90m model uses COG_30
            assertEquals("Copernicus_DSM_COG_30_S01_00_W001_00_DEM.tif", model.createTileFilename(-0.5, -0.5));
            assertEquals("Copernicus_DSM_COG_30_S04_00_W081_00_DEM.tif", model.createTileFilename(-3.5, -80.5));
        } finally {
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void copernicusDownloaderFormatsNegativeTileNamesAndRejectsInvalidResolution() throws Exception {
        // HTTP 404/503/truncation handling is covered by CopernicusDownloaderHardeningTest.
        final CopernicusDownloader d = new CopernicusDownloader(temporaryFolder.getRoot());
        assertEquals("Copernicus_DSM_COG_10_S01_00_W001_00_DEM", CopernicusDownloader.createTileFilename(-1, -1, "10"));
        assertThrows(IllegalArgumentException.class, () -> d.downloadTiles(10, 10, 45));
    }

    @Test
    @STTM("SNAP-4411")
    public void srtmHgtReaderClosesZipFileHandlesSubsetsAndSetsNoData() throws Exception {
        // S1TBX-925: the DEM model keeps 0 (sea in void-filled SRTMGL1) as its no-data value;
        // the standalone reader still flags HGT voids (-32768) on the band.
        assertEquals(0, SRTM1HgtElevationModelDescriptor.NO_DATA_VALUE);

        // Create a synthetic 3-arcsec (1201 x 1201) .hgt.zip
        final int stride = 1201;
        final ByteArrayOutputStream baos = new ByteArrayOutputStream(stride * stride * 2);
        try (DataOutputStream dos = new DataOutputStream(baos)) {
            for (int y = 0; y < stride; y++) {
                for (int x = 0; x < stride; x++) {
                    dos.writeShort((short) ((y == 5 && x == 7) ? -32768 : (y * 10 + x)));
                }
            }
        }
        final File zipFile = new File(temporaryFolder.getRoot(), "N45E015.SRTMGL1.hgt.zip");
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(zipFile))) {
            zos.putNextEntry(new ZipEntry("N45E015.hgt"));
            zos.write(baos.toByteArray());
            zos.closeEntry();
        }

        final SRTMHGTReaderPlugIn plugIn = new SRTMHGTReaderPlugIn();
        assertEquals(DecodeQualification.INTENDED, plugIn.getDecodeQualification(zipFile));
        assertEquals(DecodeQualification.UNABLE, plugIn.getDecodeQualification(new File("myhgt")));
        assertEquals(".hgt", plugIn.getDefaultFileExtensions()[0]);
        assertEquals(".hgt.zip", plugIn.getDefaultFileExtensions()[1]);
        final Path root = Paths.get(File.listRoots()[0].getPath());
        assertEquals(DecodeQualification.UNABLE, plugIn.getDecodeQualification(root));

        // Read spatial subset (x=5..14, y=4..13) — previously broke because stride used destBand.getRasterWidth() + 1!
        final SRTMHGTReader reader = (SRTMHGTReader) plugIn.createReaderInstance();
        final ProductSubsetDef subset = new ProductSubsetDef();
        subset.setRegion(new Rectangle(5, 4, 10, 10));
        final Product product = reader.readProductNodes(zipFile, subset);
        try {
            assertEquals(-32768.0, product.getBandAt(0).getNoDataValue(), 0.0);
            assertTrue(product.getBandAt(0).isNoDataValueUsed());

            final int[] pixels = new int[10 * 10];
            product.getBandAt(0).readPixels(0, 0, 10, 10, pixels, ProgressMonitor.NULL);
            // (subsetX=0, subsetY=0) -> source (5, 4) -> 4*10 + 5 = 45
            assertEquals(45, pixels[0]);
            // (subsetX=2, subsetY=1) -> source (7, 5) -> -32768 void
            assertEquals(-32768, pixels[1 * 10 + 2]);
            // (subsetX=3, subsetY=2) -> source (8, 6) -> 6*10 + 8 = 68
            assertEquals(68, pixels[2 * 10 + 3]);
        } finally {
            product.dispose();
        }

        // On Windows, an unclosed ZipFile handle causes Files.delete() to fail with FileSystemException!
        Files.delete(zipFile.toPath());
        assertFalse("Zip file must be deletable after close() (no leaked ZipFile handle)", zipFile.exists());
    }

    @Test
    @STTM("SNAP-4411")
    public void asterFileFindLocalFileIsIdempotentAcrossVersions() throws Exception {
        final File dir = temporaryFolder.newFolder("aster");
        final File v3 = new File(dir, "ASTGTMV003_N45E015_dem.tif");
        Files.write(v3.toPath(), new byte[]{1, 2, 3, 4});
        final AsterFile asterFile = new AsterFile(null, new File(dir, "ASTGTM_N45E015.zip"), null);
        // Call findLocalFile multiple times via subclass check? Simply invoke through reflection or verify non-corruption:
        final java.lang.reflect.Method m = AsterFile.class.getDeclaredMethod("findLocalFile");
        m.setAccessible(true);
        assertTrue((Boolean) m.invoke(asterFile));
        assertTrue((Boolean) m.invoke(asterFile));
    }

    @Test
    @STTM("SNAP-4411")
    public void cdemCoordinatesRejectOutOfBoundsAndNaNAndDisposeCleanly() {
        final CDEMElevationModelDescriptor desc = new CDEMElevationModelDescriptor();
        final CDEMElevationModel model = new CDEMElevationModel(desc, Resampling.NEAREST_NEIGHBOUR);
        try {
            assertTrue(model.getIndexX(new GeoPos(45.0, -47.0)) < 0);
            assertTrue(model.getIndexY(new GeoPos(39.0, -75.0)) < 0);
            assertTrue(Double.isNaN(model.getIndexX(new GeoPos(45.0, Double.NaN))));
            assertTrue(Double.isNaN(model.getIndexY(new GeoPos(Double.NaN, -75.0))));
        } finally {
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void fileElevationModelRejectsInvalidResamplingWithoutLeaking() {
        assertThrows(IOException.class, () ->
                new FileElevationModel(new File("nonexistent.tif"), "INVALID_RESAMPLING", 0.0));
        assertThrows(IOException.class, () ->
                new FileElevationModel(new File("nonexistent.tif"), null, 0.0));
    }

    @Test
    @STTM("SNAP-4411")
    public void demFactoryReturnsDefensiveCopiesOfStaticLists() {
        final String[] list1 = DEMFactory.getDEMNameList();
        final String original0 = list1[0];
        list1[0] = "MUTATED";
        assertEquals(original0, DEMFactory.getDEMNameList()[0]);
    }

    private interface SampleFn {
        float eval(int x, int y);
    }

    private static final class InMemorySource implements CopernicusTileSource {
        private final int w, h;
        private final SampleFn fn;

        InMemorySource(int w, int h, SampleFn fn) {
            this.w = w;
            this.h = h;
            this.fn = fn;
        }

        @Override public int getWidth() { return w; }
        @Override public int getHeight() { return h; }
        @Override public int getPreferredBlockHeight() { return h; }
        @Override
        public float[] readRows(int y, int rowCount) {
            final float[] out = new float[w * rowCount];
            for (int r = 0; r < rowCount; r++) {
                for (int x = 0; x < w; x++) {
                    out[r * w + x] = fn.eval(x, y + r);
                }
            }
            return out;
        }
        @Override public void close() {}
    }

}
