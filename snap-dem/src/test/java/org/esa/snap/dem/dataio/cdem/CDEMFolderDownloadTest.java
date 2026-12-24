package org.esa.snap.dem.dataio.cdem;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class CDEMFolderDownloadTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private static final class StubModel extends CDEMElevationModel {
        List<String> listing = Arrays.asList("a.zip", "b.zip");
        final Set<String> failing = new HashSet<>();
        final List<String> downloaded = new ArrayList<>();

        IOException listingFailure = null;
        int listings = 0;
        long retryNanos = Long.MAX_VALUE;

        StubModel() {
            super(new CDEMElevationModelDescriptor(), Resampling.NEAREST_NEIGHBOUR);
        }

        StubModel(final File installDir) {
            super(new CDEMElevationModelDescriptor() {
                @Override
                public File getDemInstallDir() {
                    return installDir;
                }
            }, Resampling.NEAREST_NEIGHBOUR);
        }

        @Override
        long getFolderRetryNanos() {
            return retryNanos;
        }

        @Override
        List<String> listRemoteFiles(final String folder) throws IOException {
            listings++;
            if (listingFailure != null) {
                throw listingFailure;
            }
            return listing;
        }

        @Override
        boolean downloadRemoteFile(final String folder, final File localFile) throws IOException {
            downloaded.add(localFile.getName());
            if (failing.contains(localFile.getName())) {
                return false;
            }
            Files.createDirectories(localFile.getParentFile().toPath());
            writeZip(localFile);
            return true;
        }
    }

    private static void writeZip(final File file) throws IOException {
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(file.toPath()))) {
            out.putNextEntry(new ZipEntry("x.tif"));
            out.closeEntry();
        }
    }

    /** the model's folder of TORONTO */
    private static final String FOLDER = "030";
    private static final GeoPos TORONTO = new GeoPos(43.6532, -79.3832);

    @Test
    @STTM("SNAP-4411")
    public void truncatedSheetIsDownloadedAgain() throws Exception {
        final File folder = temporaryFolder.newFolder("022");
        writeZip(new File(folder, "a.zip"));
        writeZip(new File(folder, "b.zip"));
        final byte[] bytes = Files.readAllBytes(new File(folder, "b.zip").toPath());
        Files.write(new File(folder, "b.zip").toPath(), Arrays.copyOf(bytes, bytes.length / 2));
        final StubModel model = new StubModel();
        try {
            model.download("022", folder);
            assertEquals(Collections.singletonList("b.zip"), model.downloaded);
        } finally {
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void unreachableServerIsAnErrorTriedAgainAtMostThreeTimes() throws Exception {
        final StubModel model = new StubModel(temporaryFolder.newFolder("dem"));
        model.listingFailure = new CDEMElevationModel.ListingException("offline", null);
        try {
            for (int i = 0; i < 10; i++) {
                final Exception e = assertThrows(IOException.class, () -> model.getElevation(TORONTO));
                assertTrue(e.getMessage(), e.getMessage().contains("offline"));
            }
            assertEquals("not again before the time is over", 1, model.listings);
            model.retryNanos = 0;
            for (int i = 0; i < 10; i++) {
                assertThrows(IOException.class, () -> model.getElevation(TORONTO));
            }
            assertEquals(CDEMElevationModel.MAX_FOLDER_ATTEMPTS, model.listings);
        } finally {
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void folderIsUsedOnceTheServerAnswersAgain() throws Exception {
        final StubModel model = new StubModel(temporaryFolder.newFolder("dem"));
        model.retryNanos = 0;
        model.listingFailure = new CDEMElevationModel.ListingException("offline", null);
        try {
            assertThrows(IOException.class, () -> model.getElevation(TORONTO));
            model.listingFailure = null;
            model.listing = Collections.emptyList();
            assertEquals("the server has nothing here", -32768.0, model.getElevation(TORONTO), 0.0);
        } finally {
            model.dispose();
        }
    }

    /** a sheet of 0.1 x 0.1 degrees around TORONTO, no-data (no geoid needed) but for its heights */
    private static void writeSheet(final File zip, final File tmp) throws Exception {
        final Product product = new Product("sheet", "t", 10, 10);
        final short[] heights = new short[100];
        Arrays.fill(heights, (short) 100);
        product.addBand("elevation", ProductData.TYPE_INT16).setData(ProductData.createInstance(heights));
        product.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, 10, 10, -79.43, 43.70, 0.01, 0.01, 0.0, 0.0));
        final File tif = new File(tmp, "sheet.tif");
        ProductIO.writeProduct(product, tif, "GeoTIFF", false);
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip.toPath()))) {
            out.putNextEntry(new ZipEntry(zip.getName().replace(".zip", ".tif")));
            out.write(Files.readAllBytes(tif.toPath()));
            out.closeEntry();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void localSheetsAreUsedOfflineAndMissingOnesAreErrors() throws Exception {
        final File install = temporaryFolder.newFolder("dem");
        final File folder = new File(install, FOLDER);
        assertTrue(folder.mkdirs());
        writeSheet(new File(folder, "cdem_dem_a.zip"), temporaryFolder.newFolder());
        final GeoPos elsewhere = new GeoPos(43.0, -79.0);

        StubModel model = new StubModel(install);
        model.listingFailure = new CDEMElevationModel.ListingException("offline", null);
        try {
            assertEquals("plus the geoid", 100, model.getElevation(TORONTO), 60);
            assertEquals(-32768.0, model.getElevation(elsewhere), 0.0);
        } finally {
            model.dispose();
        }

        model = new StubModel(install);
        model.listing = Arrays.asList("cdem_dem_a.zip", "cdem_dem_b.zip");
        model.failing.add("cdem_dem_b.zip");
        try {
            assertEquals("a sheet that is there is used", 100, model.getElevation(TORONTO), 60);
            final StubModel incomplete = model;
            assertThrows("may be in the missing sheet", IOException.class, () -> incomplete.getElevation(elsewhere));
        } finally {
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void damagedSheetDoesNotCostThePositionsOfTheOthers() throws Exception {
        final File install = temporaryFolder.newFolder("dem");
        final File folder = new File(install, FOLDER);
        assertTrue(folder.mkdirs());
        Files.write(new File(folder, "cdem_dem_1.zip").toPath(), new byte[]{1, 2, 3});   // comes first
        writeSheet(new File(folder, "cdem_dem_2.zip"), temporaryFolder.newFolder());
        final StubModel model = new StubModel(install);
        model.listingFailure = new CDEMElevationModel.ListingException("offline", null);
        try {
            assertEquals(100, model.getElevation(TORONTO), 60);
            final IOException e = assertThrows(IOException.class, () -> model.getElevation(new GeoPos(43.0, -79.0)));
            assertTrue(e.getMessage(), e.getMessage().contains("cdem_dem_1"));
        } finally {
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void sheetWithoutGeocodingIsAnErrorNotOutside() throws Exception {
        final File install = temporaryFolder.newFolder("dem");
        final File folder = new File(install, FOLDER);
        assertTrue(folder.mkdirs());
        final org.esa.snap.core.datamodel.Product product = new org.esa.snap.core.datamodel.Product("p", "t", 10, 10);
        product.addBand("elevation", org.esa.snap.core.datamodel.ProductData.TYPE_FLOAT32)
                .setData(org.esa.snap.core.datamodel.ProductData.createInstance(new float[100]));
        final File tif = new File(temporaryFolder.newFolder(), "cdem_dem_1.tif");
        org.esa.snap.core.dataio.ProductIO.writeProduct(product, tif, "GeoTIFF", false);
        try (java.util.zip.ZipOutputStream out = new java.util.zip.ZipOutputStream(
                Files.newOutputStream(new File(folder, "cdem_dem_1.zip").toPath()))) {
            out.putNextEntry(new java.util.zip.ZipEntry("cdem_dem_1.tif"));
            Files.copy(tif.toPath(), out);
        }
        final StubModel model = new StubModel(install);
        model.listingFailure = new CDEMElevationModel.ListingException("offline", null);
        try {
            final IOException e = assertThrows(IOException.class, () -> model.getElevation(TORONTO));
            assertTrue(e.getMessage(), e.getMessage().contains("geocoding"));
        } finally {
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void completeFolderIsMarkedAndFilesOnDiskAreNotDownloadedAgain() throws Exception {
        final File folder = temporaryFolder.newFolder("021");
        writeZip(new File(folder, "a.zip"));
        final StubModel model = new StubModel();
        try {
            model.download("021", folder);
            assertEquals(Collections.singletonList("b.zip"), model.downloaded);
            assertTrue(CDEMElevationModel.isFolderComplete(folder));
        } finally {
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void partlyFailedDownloadIsNotMarkedAndIsResumedWithOnlyTheMissingFiles() throws Exception {
        final File folder = new File(temporaryFolder.getRoot(), "031");
        final StubModel model = new StubModel();
        try {
            model.failing.add("b.zip");
            assertThrows(IOException.class, () -> model.download("031", folder));
            assertFalse("a folder with a missing sheet must not be marked complete",
                        CDEMElevationModel.isFolderComplete(folder));

            model.failing.clear();
            model.downloaded.clear();
            model.download("031", folder);
            assertEquals(Collections.singletonList("b.zip"), model.downloaded);
            assertTrue(CDEMElevationModel.isFolderComplete(folder));
        } finally {
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void unreadableListingLeavesFolderUnmarked() throws Exception {
        final File folder = temporaryFolder.newFolder("041");
        final StubModel model = new StubModel();
        try {
            model.listing = Collections.emptyList();
            model.download("041", folder);
            assertTrue(model.downloaded.isEmpty());
            assertFalse(CDEMElevationModel.isFolderComplete(folder));
        } finally {
            model.dispose();
        }
    }
}
