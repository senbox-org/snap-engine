package org.esa.snap.engine_utilities.util;

import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.Assert.*;

public class TestTestUtils {

    @Test
    public void testTestDataRoot() throws Exception {
        assertNotNull(TestUtils.TESTDATA_ROOT);

        Path testDataRootPath = Paths.get(TestUtils.TESTDATA_ROOT);
        if(Files.exists(testDataRootPath)) {
            assertTrue(Files.isDirectory(testDataRootPath));
            assertTrue(Files.isReadable(testDataRootPath));
        } else {
            System.out.println("Warning: Test data root does not exist: " + testDataRootPath);

            Path currentPath = Paths.get("");
            System.out.println("Current path is: " + currentPath.toAbsolutePath());
            File currentRelativePath = new File(currentPath.toAbsolutePath().toString()).getParentFile().getParentFile().getParentFile();
            System.out.println("Trying relative path: " + currentRelativePath.getAbsolutePath());

            printFolders(currentRelativePath.toPath(), 0);
        }
    }

    private void printFolders(final Path path, final int level) {
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(path)) {
            for (Path p : stream) {
                if (Files.isDirectory(p)) {
                    System.out.println("  "+ level +" "+ p.getFileName());
                    if(level < 3) {
                        printFolders(p, level + 1);
                    }
                }
            }
        } catch (IOException e) {
            SystemUtils.LOG.warning(e.getMessage());
        }
    }

    @Test
    public void testCreateTestProduct() throws Exception {
        final Product product = TestUtils.createProduct("test", 100, 100);
        assertNotNull(product);
        assertNotNull(product.getDescription());
        assertNotNull(product.getSceneGeoCoding());
        assertNotNull(product.getStartTime());
        assertNotNull(product.getEndTime());
        assertNotNull(product.getMetadataRoot());
        assertEquals("test", product.getProductType());
        assertEquals(100, product.getSceneRasterWidth());
        assertEquals(100, product.getSceneRasterHeight());

        final Band srcBand1 = TestUtils.createBand(product, "band1", 100, 100);
        assertTrue(product.containsBand("band1"));
        assertNotNull(srcBand1.getUnit());
        assertEquals(100, srcBand1.getRasterWidth());
        assertEquals(100, srcBand1.getRasterHeight());

        final Band srcBand2 = TestUtils.createBand(product, "band2", ProductData.TYPE_INT32, "unit", 100, 100, false);

        TestUtils.verifyProduct(product, true, true, true);

        double val1 = srcBand1.getSampleFloat(10, 10);
        assertEquals(1011.0, val1, 0);

        double val2 = srcBand2.getSampleFloat(10, 10);
        assertEquals(8990.0, val2, 0);
    }

    @Test
    public void testCreateMultiSizeTestProduct() throws Exception {
        final Product product = TestUtils.createProduct("test", 100, 100);
        final Band srcBand1 = TestUtils.createBand(product, "band1", 100, 100);
        final Band srcBand2 = TestUtils.createBand(product, "band2", 150, 150);

        assertTrue(product.containsBand("band1"));
        assertTrue(product.containsBand("band2"));

        assertEquals(100, product.getSceneRasterWidth());
        assertEquals(100, product.getSceneRasterHeight());

        assertEquals(100, srcBand1.getRasterWidth());
        assertEquals(100, srcBand1.getRasterHeight());

        assertEquals(150, srcBand2.getRasterWidth());
        assertEquals(150, srcBand2.getRasterHeight());

        TestUtils.verifyProduct(product, true, true, true);

        double val = srcBand1.getSampleFloat(10, 10);
        assertEquals(1011.0, val, 0);
    }

    @Test
    public void testFloatBands() throws Exception {
        final Product product = TestUtils.createProduct("test", 100, 100);
        final Band srcBand1 = TestUtils.createBand(product, "band1", ProductData.TYPE_FLOAT32, "unit", 100, 100, true);
        final Band srcBand2 = TestUtils.createBand(product, "band2", ProductData.TYPE_FLOAT32, "unit", 100, 100, false);
        assertEquals("unit", srcBand1.getUnit());
        assertTrue(product.containsBand("band1"));
        assertTrue(product.containsBand("band2"));

        TestUtils.verifyProduct(product, true, true, true);

        double val1 = srcBand1.getSampleFloat(10, 10);
        assertEquals(1011.5, val1, 0);

        double val2 = srcBand2.getSampleFloat(10, 10);
        assertEquals(8990.5, val2, 0);
    }

    // ---- P1: the comparison helpers must actually detect differences ----

    @Test
    public void testCompareMetadataDetectsValueMismatch() throws Exception {
        final Product expected = TestUtils.createProduct("test", 100, 100);
        final Product actual = TestUtils.createProduct("test", 100, 100);
        TestUtils.compareMetadata(actual, expected, null);

        AbstractMetadata.getAbstractedMetadata(actual).setAttributeDouble(AbstractMetadata.range_spacing, 12.5);
        AbstractMetadata.getAbstractedMetadata(expected).setAttributeDouble(AbstractMetadata.range_spacing, 10.0);
        try {
            TestUtils.compareMetadata(actual, expected, null);
            fail("a differing range_spacing must fail the comparison");
        } catch (Exception e) {
            assertTrue(e.getMessage(), e.getMessage().contains(AbstractMetadata.range_spacing));
        }
        // exempted attributes are skipped, and the caller's array is not reordered
        final String[] exemptions = {"z_last", AbstractMetadata.range_spacing};
        TestUtils.compareMetadata(actual, expected, exemptions);
        assertEquals("z_last", exemptions[0]);
    }

    @Test
    public void testCompareMetadataDetectsStringMismatch() throws Exception {
        final Product expected = TestUtils.createProduct("test", 10, 10);
        final Product actual = TestUtils.createProduct("test", 10, 10);
        AbstractMetadata.getAbstractedMetadata(actual).setAttributeString(AbstractMetadata.MISSION, "SENTINEL-1A");
        AbstractMetadata.getAbstractedMetadata(expected).setAttributeString(AbstractMetadata.MISSION, "ENVISAT");
        try {
            TestUtils.compareMetadata(actual, expected, null);
            fail("a differing MISSION must fail the comparison");
        } catch (Exception e) {
            assertTrue(e.getMessage(), e.getMessage().contains(AbstractMetadata.MISSION));
        }
    }

    @Test
    public void testAttributeDataEquals() {
        assertTrue(TestUtils.attributeDataEquals(ProductData.createInstance(new double[]{1.0}),
                                                 ProductData.createInstance(new float[]{1.0f})));
        assertTrue(TestUtils.attributeDataEquals(ProductData.createInstance(new int[]{7}),
                                                 ProductData.createInstance(new short[]{7})));
        assertFalse(TestUtils.attributeDataEquals(ProductData.createInstance(new double[]{1.0}),
                                                  ProductData.createInstance(new double[]{1.1})));
        assertFalse(TestUtils.attributeDataEquals(ProductData.createInstance(new double[]{Double.NaN}),
                                                  ProductData.createInstance(new double[]{1.0})));
        assertTrue(TestUtils.attributeDataEquals(ProductData.createInstance(new double[]{Double.NaN}),
                                                 ProductData.createInstance(new double[]{Double.NaN})));
        assertTrue(TestUtils.attributeDataEquals(ProductData.createInstance("abc "),
                                                 ProductData.createInstance("ABC")));
    }

    @Test
    public void testValuesEqualIsNaNAware() {
        assertFalse(TestUtils.valuesEqual(1.0, Double.NaN, 1e-4));
        assertFalse(TestUtils.valuesEqual(Double.NaN, 1.0, 1e-4));
        assertTrue(TestUtils.valuesEqual(Double.NaN, Double.NaN, 1e-4));
        assertTrue(TestUtils.valuesEqual(1.0, 1.00005, 1e-4));
        assertFalse(TestUtils.valuesEqual(1.0, 1.001, 1e-4));
        // relative tolerance for large magnitudes (float precision)
        assertTrue(TestUtils.valuesEqual(1.0e7, 1.0e7 + 1, 1e-4));
        assertFalse(TestUtils.valuesEqual(1.0e7, 1.0e7 + 100, 1e-4));
        // infinities (e.g. 10*log10(0) in dB bands) equal only themselves
        assertTrue(TestUtils.valuesEqual(Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, 0));
        assertFalse(TestUtils.valuesEqual(Double.NEGATIVE_INFINITY, 5, 0));
        assertFalse(TestUtils.valuesEqual(5, Double.POSITIVE_INFINITY, 1e-4));
        assertFalse(TestUtils.valuesEqual(Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, 0));
    }

    @Test
    public void testCompareArraysFailsOnInfinity() {
        try {
            TestUtils.compareArrays(new float[]{Float.NEGATIVE_INFINITY}, new float[]{12.5f}, 1e-4f);
            fail("-Inf vs 12.5 used to pass");
        } catch (IOException expected) {
            // ok
        }
    }

    @Test
    public void testAllNoDataUsesTheGeophysicalNoDataValue() throws Exception {
        final Band b = new Band("b", ProductData.TYPE_INT16, 4, 4);
        b.setScalingFactor(0.5);
        b.setNoDataValue(-2);                 // raw -2 = geophysical -1
        b.setNoDataValueUsed(true);
        final short[] raw = new short[16];
        java.util.Arrays.fill(raw, (short) -2);
        b.setData(ProductData.createInstance(raw));
        assertTrue(TestUtils.isAllNoData(b));
        raw[5] = 3;
        assertFalse(TestUtils.isAllNoData(b));
    }

    @Test
    public void testVerifyProductWithoutGeoCodingOrFile() throws Exception {
        final Product p = new Product("mem", "type", 4, 4);
        p.addBand("b", ProductData.TYPE_FLOAT32);
        TestUtils.verifyProduct(p, false, true);   // used to throw a NullPointerException in the warning
    }

    @Test
    public void testCompareArraysFailsOnNaN() throws Exception {
        TestUtils.compareArrays(new float[]{1f, Float.NaN}, new float[]{1f, Float.NaN}, 1e-4f);
        try {
            TestUtils.compareArrays(new float[]{1f, Float.NaN}, new float[]{1f, 2f}, 1e-4f);
            fail("NaN must not match a number");
        } catch (IOException expected) {
            // ok
        }
    }

    @Test
    public void testComparePixelsFailsOnNaN() throws Exception {
        final Product product = TestUtils.createProduct("test", 10, 10);
        final Band band = TestUtils.createBand(product, "band1", ProductData.TYPE_FLOAT32, "unit", 10, 10, true);
        band.setPixelFloat(1, 0, Float.NaN);
        try {
            TestUtils.comparePixels(product, "band1", new float[]{1.5f, 2.5f});
            fail("NaN must not match a number");
        } catch (IOException expected) {
            // ok
        }
    }

    @Test
    public void testVerifyProductDetectsAllNoDataBand() throws Exception {
        final Product product = TestUtils.createProduct("test", 100, 100);
        final Band band = new Band("empty", ProductData.TYPE_FLOAT32, 100, 100);
        band.setData(ProductData.createInstance(new float[100 * 100]));
        band.setNoDataValue(0);
        band.setNoDataValueUsed(true);
        product.addBand(band);
        // an all-zero band without no-data value is valid data (e.g. the log ratio of identical images)
        final Product zeros = TestUtils.createProduct("test", 100, 100);
        final Band zeroBand = new Band("zeros", ProductData.TYPE_FLOAT32, 100, 100);
        zeroBand.setData(ProductData.createInstance(new float[100 * 100]));
        zeros.addBand(zeroBand);
        TestUtils.verifyProduct(zeros, true, true, true);
        assertTrue("the detection itself", TestUtils.isAllNoData(band));
        if (TestUtils.FAIL_ON_ALL_NO_DATA) {
            try {
                TestUtils.verifyProduct(product, true, true, true);
                fail("an all-no-data band must fail verifyBandData with -Dsnap.test.failOnAllNoData=true");
            } catch (Exception e) {
                assertTrue(e.getMessage(), e.getMessage().contains("empty"));
            }
        } else {
            TestUtils.verifyProduct(product, true, true, true);   // a warning only
        }
        // without verifyBandData it passes
        TestUtils.verifyProduct(product, true, true, false);
    }

    @Test
    public void testCompareProductsDetectsDifferenceOutsideOldWindow() throws Exception {
        // a 60x60 product: the old fixed (40,40,50,50) window did not even fit
        final Product expected = TestUtils.createProduct("test", 60, 60);
        TestUtils.createBand(expected, "b1", ProductData.TYPE_FLOAT32, "unit", 60, 60, true);
        TestUtils.createBand(expected, "b2", ProductData.TYPE_FLOAT32, "unit", 60, 60, true);
        final Product actual = TestUtils.createProduct("test", 60, 60);
        TestUtils.createBand(actual, "b1", ProductData.TYPE_FLOAT32, "unit", 60, 60, true);
        final Band b2 = TestUtils.createBand(actual, "b2", ProductData.TYPE_FLOAT32, "unit", 60, 60, true);
        TestUtils.compareProducts(actual, expected);

        b2.setPixelFloat(2, 3, -1f); // top-left corner of band 2
        try {
            TestUtils.compareProducts(actual, expected);
            fail("a pixel difference in the corner of band 2 must be detected");
        } catch (Exception e) {
            assertTrue(e.getMessage(), e.getMessage().contains("b2"));
        }
    }

    @Test
    public void testAttributeEqualsFailsOnMissingAttribute() throws Exception {
        final MetadataElement elem = new MetadataElement("e");
        try {
            TestUtils.attributeEquals(elem, "missing", 0.0);
            fail("a missing attribute must not compare equal to 0");
        } catch (Exception expected) {
            // ok
        }
        try {
            TestUtils.attributeEquals(elem, "missing", "");
            fail("a missing attribute must not compare equal to an empty string");
        } catch (Exception expected) {
            // ok
        }
    }
}
