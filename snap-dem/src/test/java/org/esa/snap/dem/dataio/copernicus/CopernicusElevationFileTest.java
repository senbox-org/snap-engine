package org.esa.snap.dem.dataio.copernicus;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.dem.ElevationTile;
import org.esa.snap.core.dataop.dem.RemoteDemAccess;
import org.esa.snap.dem.dataio.copernicus.copernicus30m.Copernicus30mFile;
import org.esa.snap.dem.dataio.copernicus.copernicus90m.Copernicus90mFile;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertSame;


public class CopernicusElevationFileTest {


    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();


    @Test
    @STTM("SNAP-4213")
    public void test30mMissingRemoteTileIsCachedAsNoDataTile() throws Exception {
        File localFile = new File(temporaryFolder.getRoot(), "Copernicus_DSM_COG_10_N03_00_W080_00_DEM.tif");
        CountingCopernicus30mFile file = new CountingCopernicus30mFile(localFile);

        ElevationTile firstTile = file.getTile(ProgressMonitor.NULL);
        ElevationTile secondTile = file.getTile(ProgressMonitor.NULL);

        assertNotNull(firstTile);
        assertSame(firstTile, secondTile);
        assertEquals(0.0f, firstTile.getSample(0, 0), 0.0f);
        assertEquals(1, file.downloadCount);
    }

    @Test
    @STTM("SNAP-4213")
    public void test90mKnownMissingRemoteTileIsCachedAsNoDataTileWithoutDownload() throws Exception {
        File localFile = new File(temporaryFolder.getRoot(), "Copernicus_DSM_COG_30_N03_00_W080_00_DEM.tif");
        CountingCopernicus90mFile file = new CountingCopernicus90mFile(localFile);

        ElevationTile firstTile = file.getTile(ProgressMonitor.NULL);
        ElevationTile secondTile = file.getTile(ProgressMonitor.NULL);

        assertNotNull(firstTile);
        assertSame(firstTile, secondTile);
        assertEquals(0.0f, firstTile.getSample(0, 0), 0.0f);
        assertEquals(0, file.downloadCount);
    }

    @Test
    @STTM("SNAP-4213")
    public void test90mKnownMissingTileSkipsRemoteLookup() throws Exception {
        File localFile = new File(temporaryFolder.getRoot(), "Copernicus_DSM_COG_30_N00_00_W160_00_DEM.tif");
        CountingCopernicus90mFile file = new CountingCopernicus90mFile(localFile);

        ElevationTile tile = file.getTile(ProgressMonitor.NULL);

        assertNotNull(tile);
        assertEquals(0.0f, tile.getSample(0, 0), 0.0f);
        assertEquals(0, file.downloadCount);
    }

    @Test
    @STTM("SNAP-4411")
    public void test30mTransientServerErrorIsRetriedThenBacksOffWithoutCachingNoData() throws Exception {
        File localFile = new File(temporaryFolder.getRoot(), "Copernicus_DSM_COG_10_N45_00_E006_00_DEM.tif");
        CountingCopernicus30mFile file = new CountingCopernicus30mFile(localFile);
        file.failure = new RemoteDemAccess.HttpStatusException(503, "HTTP 503");

        assertThrows("a server error must not end up as no-data", IOException.class, () -> file.getTile(ProgressMonitor.NULL));
        assertEquals("503 is retried twice in the same cycle", 3, file.downloadCount);
        assertThrows(IOException.class, () -> file.getTile(ProgressMonitor.NULL));
        assertEquals("no new request during the backoff", 3, file.downloadCount);
    }

    @Test
    @STTM("SNAP-4411")
    public void test30mConnectTimeoutIsNotRetried() throws Exception {
        File localFile = new File(temporaryFolder.getRoot(), "Copernicus_DSM_COG_10_N45_00_E007_00_DEM.tif");
        CountingCopernicus30mFile file = new CountingCopernicus30mFile(localFile);
        file.failure = new IOException("wrapped", new SocketTimeoutException("connect timed out"));

        assertThrows(IOException.class, () -> file.getTile(ProgressMonitor.NULL));
        assertEquals("a timeout already cost a full wait; it must not be repeated under the lock", 1, file.downloadCount);
    }

    /** The readers return zeros, "sea", for the missing part of a file that an older version left truncated. */
    @Test
    @STTM("SNAP-4411")
    public void truncatedCachedFileIsDownloadedAgainNotReadAsZeros() throws Exception {
        final Product product = new Product("dem", "test", 100, 100);
        final float[] heights = new float[100 * 100];
        java.util.Arrays.fill(heights, 500f);
        product.addBand("elevation", ProductData.TYPE_FLOAT32).setData(ProductData.createInstance(heights));
        product.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, 100, 100, 6.0, 46.0, 0.01, 0.01, 0.0, 0.0));
        final File complete = new File(temporaryFolder.getRoot(), "complete.tif");
        ProductIO.writeProduct(product, complete, "GeoTIFF", false);
        final byte[] bytes = Files.readAllBytes(complete.toPath());

        final File local30 = new File(temporaryFolder.getRoot(), "Copernicus_DSM_COG_10_N45_00_E006_00_DEM.tif");
        final File local90 = new File(temporaryFolder.getRoot(), "Copernicus_DSM_COG_30_N45_00_E006_00_DEM.tif");
        for (File local : new File[]{local30, local90}) {
            Files.write(local.toPath(), java.util.Arrays.copyOf(bytes, bytes.length / 2));
        }
        final IOException forbidden = new RemoteDemAccess.HttpStatusException(403, "HTTP 403");
        final CountingCopernicus30mFile file30 = new CountingCopernicus30mFile(local30);
        file30.failure = forbidden;
        assertThrows(IOException.class, () -> file30.getTile(ProgressMonitor.NULL));
        assertEquals(1, file30.downloadCount);
        final CountingCopernicus90mFile file90 = new CountingCopernicus90mFile(local90);
        file90.failure = forbidden;
        assertThrows(IOException.class, () -> file90.getTile(ProgressMonitor.NULL));
        assertEquals(1, file90.downloadCount);
        assertTrue("without a new copy the old one stays", local30.exists() && local90.exists());
    }

    @Test
    @STTM("SNAP-4411")
    public void damagedLocalFileThatTheServerLacksIsNotSea() throws Exception {
        for (String res : new String[]{"10", "30"}) {
            // the 90 m tile is in the index of missing tiles
            final File local = new File(temporaryFolder.getRoot(), "Copernicus_DSM_COG_" + res + "_N03_00_W080_00_DEM.tif");
            Files.write(local.toPath(), new byte[]{'I', 'I', 42, 0, 100, 0, 0, 0});
            final org.esa.snap.core.dataop.dem.ElevationFile file = res.equals("10")
                    ? new CountingCopernicus30mFile(local) : new CountingCopernicus90mFile(local);
            assertThrows(IOException.class, () -> file.getTile(ProgressMonitor.NULL));
            assertTrue(local.exists());
        }
    }

    private static class CountingCopernicus30mFile extends Copernicus30mFile {

        private int downloadCount;
        private IOException failure = new FileNotFoundException("Tile does not exist");

        CountingCopernicus30mFile(File localFile) {
            super(null, localFile, null);
        }

        @Override
        protected boolean downloadTiles(int lat, int lon, int resolution, ProgressMonitor progressMonitor) throws IOException {
            downloadCount++;
            throw failure;
        }

        @Override
        protected ElevationTile createNoDataTile() {
            return new CopernicusNoDataElevationTile(0.0f);
        }
    }

    private static class CountingCopernicus90mFile extends Copernicus90mFile {

        private int downloadCount;
        private IOException failure = new FileNotFoundException("Tile does not exist");

        CountingCopernicus90mFile(File localFile) {
            super(null, localFile, null);
        }

        @Override
        protected boolean downloadTiles(int lat, int lon, int resolution, ProgressMonitor progressMonitor) throws IOException {
            downloadCount++;
            throw failure;
        }

        @Override
        protected ElevationTile createNoDataTile() {
            return new CopernicusNoDataElevationTile(0.0f);
        }
    }
}
