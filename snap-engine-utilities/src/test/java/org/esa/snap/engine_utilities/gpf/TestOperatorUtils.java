package org.esa.snap.engine_utilities.gpf;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.Test;

import java.awt.*;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class TestOperatorUtils {

    @Test
    public void testCreateProductName() {
        String productName = "originalName";
        String suffix = "_suffix";

        String newName = OperatorUtils.createProductName(productName, suffix);
        assertEquals(productName+suffix, newName);

        String newName2 = OperatorUtils.createProductName(productName, suffix);
        assertEquals(newName, newName2);
    }

    // createProductName returns original name if suffix is present
    @Test
    public void test_createProductName_returns_original_name() {
        String productName = "product_suffix";
        String suffix = "_suffix";
        String result = OperatorUtils.createProductName(productName, suffix);
        assertEquals("product_suffix", result);
    }

    // getIncidenceAngle retrieves the correct tie point grid
    @Test
    public void test_getIncidenceAngle_retrieves_correct_tie_point_grid() {
        Product mockProduct = mock(Product.class);
        TiePointGrid mockTPG = mock(TiePointGrid.class);
        when(mockProduct.getTiePointGrid(OperatorUtils.TPG_INCIDENT_ANGLE)).thenReturn(mockTPG);
        TiePointGrid result = OperatorUtils.getIncidenceAngle(mockProduct);
        assertEquals(mockTPG, result);
    }

    @Test
    public void testGetLatTPGs() {
        final Product product = TestUtils.createProduct("type", 10, 10);

        TiePointGrid latTPG = OperatorUtils.getLatitude(product);
        assertNotNull(latTPG);
        assertEquals(OperatorUtils.TPG_LATITUDE, latTPG.getName());
    }

    @Test
    public void testGetLonTPGs() {
        final Product product = TestUtils.createProduct("type", 10, 10);

        TiePointGrid lonTPG = OperatorUtils.getLongitude(product);
        assertNotNull(lonTPG);
        assertEquals(OperatorUtils.TPG_LONGITUDE, lonTPG.getName());
    }

    // getPolarizationFromBandName throws exception for multiple polarizations
    @Test(expected = OperatorException.class)
    public void test_getPolarizationFromBandName_throws_exception_for_multiple_polarizations() {
        String bandName = "x_HH_times_VV_conj";
        OperatorUtils.getPolarizationFromBandName(bandName);
    }

    // getBandPolarization handles null metadata element
    @Test
    public void test_getBandPolarization_handles_null_metadata_element() {
        String bandName = "band_HH";
        MetadataElement absRoot = null;
        String result = OperatorUtils.getBandPolarization(bandName, absRoot);
        assertEquals("hh", result);
    }

    // getSourceBands handles null or empty sourceBandNames
    @Test
    public void test_getSourceBands_handles_null_or_empty_sourceBandNames() {
        Product mockProduct = mock(Product.class);
        Band[] bands = new Band[0];
        when(mockProduct.getBands()).thenReturn(bands);
        Band[] result = OperatorUtils.getSourceBands(mockProduct, null, false);
        assertArrayEquals(bands, result);
    }

    // addSelectedBands handles mismatched real and imaginary bands
    @Test
    @STTM("SRM-147")
    public void test_addSelectedBands_handles_mismatched_real_and_imaginary_bands() {
        final Product sourceProduct = TestUtils.createProduct("SLC", 10, 10);
        TestUtils.createBand(sourceProduct, "i_VV", ProductData.TYPE_FLOAT32, Unit.REAL, 10, 10, true);
        TestUtils.createBand(sourceProduct, "Amplitude_VV", ProductData.TYPE_FLOAT32, Unit.AMPLITUDE, 10, 10, true);
        final Product targetProduct = new Product("target", "type", 10, 10);
        try {
            OperatorUtils.addSelectedBands(sourceProduct, new String[]{"i_VV", "Amplitude_VV"}, targetProduct,
                                           new HashMap<>(), true, false);
            fail("a real band without its imaginary partner must be rejected");
        } catch (OperatorException e) {
            assertEquals("Real and imaginary bands should be selected in pairs", e.getMessage());
        }

        // a proper pair becomes one intensity band
        final Product pairProduct = TestUtils.createProduct("SLC", 10, 10);
        TestUtils.createBand(pairProduct, "i_VV", ProductData.TYPE_FLOAT32, Unit.REAL, 10, 10, true);
        TestUtils.createBand(pairProduct, "q_VV", ProductData.TYPE_FLOAT32, Unit.IMAGINARY, 10, 10, true);
        final Product pairTarget = new Product("target", "type", 10, 10);
        final Map<String, String[]> map = new HashMap<>();
        OperatorUtils.addSelectedBands(pairProduct, null, pairTarget, map, true, false);
        assertArrayEquals(new String[]{"Intensity_VV"}, pairTarget.getBandNames());
        assertArrayEquals(new String[]{"i_VV", "q_VV"}, map.get("Intensity_VV"));
    }

    // computeImageGeoBoundary throws exception for missing geocoding
    @Test(expected = OperatorException.class)
    public void test_computeImageGeoBoundary_throws_exception_for_missing_geocoding() {
        Product sourceProduct = mock(Product.class);
        when(sourceProduct.getSceneGeoCoding()).thenReturn(null);

        OperatorUtils.computeImageGeoBoundary(sourceProduct);
    }

    @Test
    @STTM("SNAP-4033")
    public void testGetTargetDimensions() {
        Dimension dim;
        dim = OperatorUtils.getTargetDimensions(
                100, 100,
                100, 100,
                100, 100);
        assertEquals(100, dim.width);
        assertEquals(100, dim.height);

        dim = OperatorUtils.getTargetDimensions(
                100, 100,
                200, 200,
                100, 100);
        assertEquals(200, dim.width);
        assertEquals(200, dim.height);

        dim = OperatorUtils.getTargetDimensions(
                200, 200,
                100, 100,
                100, 100);
        assertEquals(50, dim.width);
        assertEquals(50, dim.height);

        dim = OperatorUtils.getTargetDimensions(
                25740, 49934,
                3217, 6241,
                25740, 49934);
        assertEquals(3217, dim.width);
        assertEquals(6241, dim.height);
    }

    @Test
    public void testGetPolarisationsSkipsRatioBands() {
        final Product product = TestUtils.createProduct("GRD", 4, 4);
        TestUtils.createBand(product, "Sigma0_VH", 4, 4);
        TestUtils.createBand(product, "Sigma0_VV", 4, 4);
        TestUtils.createBand(product, "Sigma0_VH_div_Sigma0_VV", 4, 4);   // used to abort with "multiple polarizations"
        final java.util.Set<String> pols = new java.util.HashSet<>(java.util.Arrays.asList(OperatorUtils.getPolarisations(product)));
        assertEquals(new java.util.HashSet<>(java.util.Arrays.asList("vh", "vv")), pols);
    }

    @Test
    public void testCompactPolTokens() {
        assertEquals("rh", OperatorUtils.getPolarizationFromBandName("i_RH"));
        assertEquals("rv", OperatorUtils.getPolarizationFromBandName("Sigma0_RV_db"));
        assertNull(OperatorUtils.getPolarizationFromBandName("band_rvi"));         // radar vegetation index, not RV
        assertEquals("vv", OperatorUtils.getPolarizationFromBandName("Sigma0_VV_rvi"));
    }

    private static Product geographicProduct(final String name, final double westLon) throws Exception {
        final Product product = new Product(name, "t", 10, 10);
        product.setSceneGeoCoding(new org.esa.snap.core.datamodel.CrsGeoCoding(
                org.geotools.referencing.crs.DefaultGeographicCRS.WGS84, 10, 10, westLon, 10.0, 0.1, 0.1));
        return product;
    }

    @Test
    public void testMultiProductBoundaryAcrossTheAntimeridian() throws Exception {
        final OperatorUtils.SceneProperties scn = new OperatorUtils.SceneProperties();
        OperatorUtils.computeImageGeoBoundary(new Product[]{geographicProduct("east", 178.9), geographicProduct("west", -179.9)}, scn);
        assertTrue("about 2 degrees wide, not 358: " + scn.lonMin + ".." + scn.lonMax, scn.lonMax - scn.lonMin < 3);
        assertEquals(178.9, scn.lonMin, 0.11);
        assertEquals(180.9, scn.lonMax, 0.11);

        // the ordinary case is unchanged
        final OperatorUtils.SceneProperties scn2 = new OperatorUtils.SceneProperties();
        OperatorUtils.computeImageGeoBoundary(new Product[]{geographicProduct("a", 10), geographicProduct("b", 12)}, scn2);
        assertEquals(10.0, scn2.lonMin, 0.11);
        assertEquals(12.9, scn2.lonMax, 0.11);   // last pixel at 12.9 (+ half a pixel, depending on the geocoding)
    }

    @Test(expected = OperatorException.class)
    public void testMultiProductBoundaryNeedsGeoCoding() {
        OperatorUtils.computeImageGeoBoundary(new Product[]{new Product("p", "t", 2, 2)}, new OperatorUtils.SceneProperties());
    }

    @Test
    public void testGetSourceBandsSkipsMissingNames() {
        final Product product = TestUtils.createProduct("GRD", 4, 4);
        TestUtils.createBand(product, "Amplitude_VV", 4, 4);
        final Band[] bands = OperatorUtils.getSourceBands(product, new String[]{"Amplitude_VV", "Amplitude_XX"}, false);
        assertEquals(1, bands.length);   // decision D2: a warning, not an exception
    }

    @Test
    public void testAddSelectedBandsImaginaryFirstAndMismatch() {
        final Product src = TestUtils.createProduct("SLC", 10, 10);
        TestUtils.createBand(src, "q_VV", ProductData.TYPE_INT16, Unit.IMAGINARY, 10, 10, true);
        TestUtils.createBand(src, "i_VV", ProductData.TYPE_INT16, Unit.REAL, 10, 10, true);
        final Product trg = new Product("t", "t", 10, 10);
        final Map<String, String[]> map = new HashMap<>();
        OperatorUtils.addSelectedBands(src, null, trg, map, true, false);   // used to throw for q before i
        assertArrayEquals(new String[]{"i_VV", "q_VV"}, map.get("Intensity_VV"));
        // int16 I^2 + Q^2 overflows INT32
        assertEquals(ProductData.TYPE_FLOAT32, trg.getBand("Intensity_VV").getDataType());

        final Product mixed = TestUtils.createProduct("SLC", 10, 10);
        TestUtils.createBand(mixed, "i_VV", ProductData.TYPE_FLOAT32, Unit.REAL, 10, 10, true);
        TestUtils.createBand(mixed, "q_VH", ProductData.TYPE_FLOAT32, Unit.IMAGINARY, 10, 10, true);
        try {
            OperatorUtils.addSelectedBands(mixed, null, new Product("t", "t", 10, 10), new HashMap<>(), true, false);
            fail("i_VV with q_VH is not a pair");
        } catch (OperatorException expected) {
            // ok
        }
    }

    @Test
    public void testGetAllTileRectanglesWithMargins() {
        final Product p = new Product("p", "t", 100, 80);
        // smaller than a tile: the whole image, margins included (as on master: the polarimetric span min/max of
        // small images and subsets depends on it)
        final Rectangle[] all = OperatorUtils.getAllTileRectangles(p, new Dimension(500, 500), 10);
        assertEquals(1, all.length);
        assertEquals(new Rectangle(0, 0, 100, 80), all[0]);
        assertArrayEquals(new Rectangle[]{new Rectangle(0, 0, 100, 80)},
                          OperatorUtils.getAllTileRectangles(p, new Dimension(256, 256), 25));
        // margins covering the whole image: one whole-image tile, not an empty or negative one
        assertArrayEquals(new Rectangle[]{new Rectangle(0, 0, 100, 80)},
                          OperatorUtils.getAllTileRectangles(p, new Dimension(10, 10), 50));
        // otherwise the margin is left out
        final Rectangle[] tiles = OperatorUtils.getAllTileRectangles(p, new Dimension(40, 40), 10);
        assertEquals(new Rectangle(10, 10, 40, 40), tiles[0]);
        for (Rectangle r : OperatorUtils.getAllTileRectangles(p, new Dimension(30, 30), 5)) {
            assertNotNull(r);
        }
    }

    @Test
    public void testCatchOperatorExceptionKeepsErrors() {
        try {
            OperatorUtils.catchOperatorException("op", new OutOfMemoryError("oom"));
            fail();
        } catch (OutOfMemoryError expected) {
            // ok: was wrapped in an OperatorException
        }
        try {
            OperatorUtils.catchOperatorException("op", new IllegalStateException("x"));
            fail();
        } catch (OperatorException e) {
            assertEquals("x", e.getMessage());
        }
    }

    @Test
    public void testAddGeoCodingOnASmallScene() {
        final Product p = new Product("p", "t", 5, 5);
        final OperatorUtils.SceneProperties scn = new OperatorUtils.SceneProperties();
        scn.latMin = 10; scn.latMax = 11; scn.lonMin = 20; scn.lonMax = 21;
        scn.sceneWidth = 5; scn.sceneHeight = 5;
        OperatorUtils.addGeoCoding(p, scn);   // subsampling used to be 0
        assertNotNull(p.getSceneGeoCoding());
        assertEquals(20.0, p.getSceneGeoCoding().getGeoPos(new org.esa.snap.core.datamodel.PixelPos(0.5, 0.5), null).lon, 1e-4);

        // one pixel wide: no NaN tie points (0/0 spacing)
        final Product line = new Product("line", "t", 1, 5);
        scn.sceneWidth = 1;
        OperatorUtils.addGeoCoding(line, scn);
        final org.esa.snap.core.datamodel.GeoPos pos =
                line.getSceneGeoCoding().getGeoPos(new org.esa.snap.core.datamodel.PixelPos(0.5, 0.5), null);
        assertEquals(20.0, pos.lon, 1e-4);
        assertEquals(11.0, pos.lat, 1e-4);
    }

    @Test
    @STTM("SNAP-4407")
    public void testCornerLongitudesUseTheConventionOfTheBoundary() throws Exception {
        final Product east = geographicProduct("east", 178.9);
        final Product west = geographicProduct("west", -179.9);
        final Product crossing = geographicProduct("crossing", 179.5);
        final OperatorUtils.SceneProperties scn = new OperatorUtils.SceneProperties();
        OperatorUtils.computeImageGeoBoundary(new Product[]{east, west, crossing}, scn);
        // MosaicOp projects the corners into the scene: outside the boundary the product is silently left out
        for (Product p : new Product[]{east, west, crossing}) {
            for (double lon : scn.srcCornerLongitudeMap.get(p)) {
                assertTrue(p.getName() + ' ' + lon, lon >= scn.lonMin && lon <= scn.lonMax);
            }
        }

        final Product plain = geographicProduct("plain", -10);
        final OperatorUtils.SceneProperties scn2 = new OperatorUtils.SceneProperties();
        OperatorUtils.computeImageGeoBoundary(new Product[]{plain}, scn2);
        assertEquals("unchanged away from the antimeridian", -10, scn2.srcCornerLongitudeMap.get(plain)[0], 0.11);
    }

    /** @return {lonMin, lonMax} of 1 degree high products given as west, width pairs */
    private static double[] boundary(final double... westWidth) throws Exception {
        final Product[] products = new Product[westWidth.length / 2];
        for (int i = 0; i < products.length; i++) {
            products[i] = new Product("p" + i, "t", 200, 10);
            products[i].setSceneGeoCoding(new org.esa.snap.core.datamodel.CrsGeoCoding(
                    org.geotools.referencing.crs.DefaultGeographicCRS.WGS84, 200, 10, westWidth[2 * i], 10.0,
                    westWidth[2 * i + 1] / 200, 0.1));
        }
        final OperatorUtils.SceneProperties scn = new OperatorUtils.SceneProperties();
        OperatorUtils.computeImageGeoBoundary(products, scn);
        for (Product p : products) {
            for (double lon : scn.srcCornerLongitudeMap.get(p)) {
                assertTrue(p.getName() + ' ' + lon, lon >= scn.lonMin - 1e-9 && lon <= scn.lonMax + 1e-9);
            }
        }
        return new double[]{scn.lonMin, scn.lonMax};
    }

    @Test
    @STTM("SNAP-4407")
    public void testWideExtentIsNotACrossingOfTheAntimeridian() throws Exception {
        final double tol = 2;   // the corners are those of the last pixel centres
        assertArrayEquals("global", new double[]{-180, 180}, boundary(-180, 360), 2 * tol);
        assertArrayEquals("global and regional", new double[]{-180, 180}, boundary(-180, 360, 10, 20), 2 * tol);
        assertArrayEquals("one wide product", new double[]{-95, 95}, boundary(-95, 190), tol);
        assertArrayEquals("scattered", new double[]{-80, 121}, boundary(-80, 1, 0, 1, 120, 1), tol);
        final double[] halves = boundary(-180, 180, 0, 180);
        assertEquals("two hemispheres", 360, halves[1] - halves[0], 2 * tol);
    }

    @Test
    @STTM("SNAP-4407")
    public void testExtentAcrossTheAntimeridian() throws Exception {
        final double tol = 2;
        assertArrayEquals("both sides", new double[]{178, 182}, boundary(178, 1, -179, 1), tol);
        assertArrayEquals("shorter over the antimeridian", new double[]{100, 261}, boundary(-100, 1, 100, 1), tol);
        assertArrayEquals("one wide product crossing", new double[]{10, 200}, boundary(10, 190), tol);
        // a product crossing the antimeridian and one crossing Greenwich: neither may be torn apart
        final double[] both = boundary(179, 2, -5, 10);
        assertEquals(186, both[1] - both[0], tol);
        final double[] all = boundary(-180, 360, 179.5, 1);
        assertEquals("global and crossing", 360, all[1] - all[0], 2 * tol);
    }

    @Test
    @STTM("SNAP-4407")
    public void testWideProductWithWrappedLongitudes() {
        // 10 .. 200 degrees, given as 10 .. 180, -180 .. -160: its corners alone look like 170 degrees the other way
        final Product product = new Product("wide", "t", 191, 11);
        final float[] lats = new float[20 * 2];
        final float[] lons = new float[20 * 2];
        for (int i = 0; i < 40; i++) {
            final int lon = 10 + (i % 20) * 10;
            lons[i] = lon > 180 ? lon - 360 : lon;
            lats[i] = i < 20 ? 10 : 0;
        }
        final org.esa.snap.core.datamodel.TiePointGrid lat =
                new org.esa.snap.core.datamodel.TiePointGrid("latitude", 20, 2, 0, 0, 10, 10, lats);
        final org.esa.snap.core.datamodel.TiePointGrid lon =
                new org.esa.snap.core.datamodel.TiePointGrid("longitude", 20, 2, 0, 0, 10, 10, lons,
                        org.esa.snap.core.datamodel.TiePointGrid.DISCONT_AT_180);
        product.addTiePointGrid(lat);
        product.addTiePointGrid(lon);
        product.setSceneGeoCoding(new org.esa.snap.core.datamodel.TiePointGeoCoding(lat, lon));
        final OperatorUtils.SceneProperties scn = new OperatorUtils.SceneProperties();
        OperatorUtils.computeImageGeoBoundary(new Product[]{product}, scn);
        assertEquals(10, scn.lonMin, 1);
        assertEquals(200, scn.lonMax, 1);
    }

    @Test
    @STTM("SNAP-4407")
    public void testScenePropertiesCanBeUsedAgain() throws Exception {
        // the mosaic dialog keeps one object while the user changes the selection
        final OperatorUtils.SceneProperties scn = new OperatorUtils.SceneProperties();
        OperatorUtils.computeImageGeoBoundary(new Product[]{geographicProduct("earlier", 10)}, scn);
        OperatorUtils.computeImageGeoBoundary(new Product[]{geographicProduct("east", 178.9), geographicProduct("west", -179.9)}, scn);
        assertEquals(178.9, scn.lonMin, 0.11);
        assertEquals(180.9, scn.lonMax, 0.11);
        assertEquals(2, scn.srcCornerLongitudeMap.size());
        assertEquals(2, scn.srcCornerLatitudeMap.size());
    }
}
