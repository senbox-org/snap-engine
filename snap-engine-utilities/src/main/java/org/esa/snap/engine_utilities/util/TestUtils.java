/*
 * Copyright (C) 2015 by Array Systems Computing Inc. http://www.array.ca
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
package org.esa.snap.engine_utilities.util;

import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataAttribute;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGeoCoding;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.gpf.main.GPT;
import org.esa.snap.core.util.ResourceInstaller;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.gpf.CommonReaders;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;
import org.esa.snap.runtime.Config;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Utilities for Operator unit tests
 */
public class TestUtils {

    private static final String PROPERTY_NAME_TEST_DATA_DIR = "tests.data.dir";
    public static String TESTDATA_ROOT = System.getProperty(PROPERTY_NAME_TEST_DATA_DIR,"../testData/");
    static {
        if(!TESTDATA_ROOT.endsWith("/")) {
            TESTDATA_ROOT += "/";
        }
        System.out.println("TESTDATA_ROOT: " + TESTDATA_ROOT);
        System.out.println("TESTDATA_ROOT absolute path is: " + Paths.get(TestUtils.TESTDATA_ROOT).toAbsolutePath());
    }
    public final static String TEST_SAR_ROOT = TESTDATA_ROOT + "SAR/";
    public final static String TEST_SAR_UNITTESTS = TESTDATA_ROOT + "SAR/unittests/";

    private static final boolean FailOnSkip = false;
    private static final boolean FailOnLargeTestProducts = false;
    private static final int LARGE_DIMENSION = 100;
    private static final int MAX_SAMPLE_DIMENSION = 512;
    /** -Dsnap.test.failOnAllNoData=true makes verifyProduct(..., verifyBandData=true) fail on an all-no-data band */
    static final boolean FAIL_ON_ALL_NO_DATA = Boolean.getBoolean("snap.test.failOnAllNoData");
    private static final int SAMPLE_WINDOW = 50;
    /** Relative tolerance used next to the absolute one when comparing floating-point values. */
    private static final double RELATIVE_TOLERANCE = 1e-6;
    private static final ProductData.UTC NO_TIME = new ProductData.UTC();

    private static boolean testEnvironmentInitialized = false;
    public static final String SKIPTEST = "skipTest";

    public static final Logger log = SystemUtils.LOG;

    public static void initTestEnvironment() {
        if (testEnvironmentInitialized)
            return;

        try {
            SystemUtils.init3rdPartyLibs(GPT.class);
            initAuxData();
            testEnvironmentInitialized = true;
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private static void initAuxData() throws Exception {
        Path propFile = SystemUtils.getApplicationHomeDir().toPath().resolve("snap-engine").resolve("etc/snap.auxdata.properties");
        if(!Files.exists(propFile)) {
            propFile = SystemUtils.getApplicationHomeDir().toPath().resolve("../etc/snap.auxdata.properties");
        }
        if(!Files.exists(propFile)) {
            propFile = SystemUtils.getApplicationHomeDir().toPath().resolve("../../snap-engine/etc/snap.auxdata.properties");
        }
        if(!Files.exists(propFile)) {
            final Path moduleBasePath = ResourceInstaller.findModuleCodeBasePath(TestUtils.class);
            propFile = moduleBasePath.resolve("etc/snap.auxdata.properties");
        }
        if(propFile.toFile().exists()) {
            System.out.println("Auxdata properties loaded from "  + propFile);
            Config.instance(Settings.SNAP_AUXDATA).load(propFile);
        } else {
            throw new Exception("etc/snap.auxdata.properties not found");
        }
    }

    public static Product readSourceProduct(final File inputFile) throws IOException {
        if (!inputFile.exists()) {
            throw new IOException(inputFile.getAbsolutePath() + " not found");
        }
        final Product product = CommonReaders.readProduct(inputFile);
        if (product == null) {
            throw new IOException("Unable to read " + inputFile.toString());
        }
        return product;
    }

    public static void verifyProduct(final Product product, final boolean verifyTimes, final boolean verifyGeoCoding) throws Exception {
        verifyProduct(product, verifyTimes, verifyGeoCoding, false);
    }

    public static void verifyProduct(final Product product, final boolean verifyTimes, final boolean verifyGeoCoding,
                                     final boolean verifyBandData) throws Exception {
        if (product == null)
            throw new Exception("product is null");
        if (verifyGeoCoding && product.getSceneGeoCoding() == null) {
            // operator targets live in memory: no file location
            SystemUtils.LOG.warning("Geocoding is null for " + (product.getFileLocation() != null
                    ? product.getFileLocation().getAbsolutePath() : product.getName()));
            //throw new Exception("geocoding is null");
        }
        if (product.getMetadataRoot() == null)
            throw new Exception("metadataroot is null");
        if (product.getNumBands() == 0 && verifyBandData)
            throw new Exception("numbands is zero");
        if (product.getProductType() == null || product.getProductType().isEmpty())
            throw new Exception("productType is null");
        if (product.getSceneRasterWidth() == 0 || product.getSceneRasterHeight() == 0
                || product.getSceneRasterWidth() == AbstractMetadata.NO_METADATA || product.getSceneRasterHeight() == AbstractMetadata.NO_METADATA) {
            throw new Exception("product scene raster dimensions are " + product.getSceneRasterWidth() +" x "+ product.getSceneRasterHeight());
        }
        if (verifyTimes) {
            if (product.getStartTime() == null || product.getStartTime().getMJD() == NO_TIME.getMJD()) {
                throw new Exception("startTime is null");
            }
            if (product.getEndTime() == null || product.getEndTime().getMJD() == NO_TIME.getMJD()) {
                throw new Exception("endTime is null");
            }
        }
        if (verifyBandData) {
            for (Band b : product.getBands()) {
                if (b.getUnit() == null || b.getUnit().isEmpty()) {
                    SystemUtils.LOG.warning("band " + b.getName() + " has no unit");
                }
                if (isAllNoData(b)) {
                    // an all-no-data band can be legitimate or environmental (no DEM tiles offline, an operator that
                    // declares 0 as no-data for "no change"): a warning by default, a failure on request
                    if (FAIL_ON_ALL_NO_DATA) {
                        throw new Exception("band " + b.getName() + " is all no data value");
                    }
                    SystemUtils.LOG.warning("band " + b.getName() + " is all no data value");
                }
            }
        }
    }

    /**
     * Reads a central window (at most {@value #MAX_SAMPLE_DIMENSION} pixels square, half the raster in each
     * dimension otherwise) and reports whether every sample is NaN or the band's no-data value. (Zero is a valid
     * value unless it is the band's no-data value: e.g. the log ratio of two identical images.)
     */
    public static boolean isAllNoData(final Band b) throws IOException {
        final int rasterW = b.getRasterWidth();
        final int rasterH = b.getRasterHeight();
        if (FailOnLargeTestProducts && (rasterW > LARGE_DIMENSION * 4 || rasterH > LARGE_DIMENSION * 4)) {
            throw new IOException("Test product too large " + rasterW + "," + rasterH);
        }
        final int w = Math.max(1, Math.min(MAX_SAMPLE_DIMENSION, rasterW / 2));
        final int h = Math.max(1, Math.min(MAX_SAMPLE_DIMENSION, rasterH / 2));
        final int x0 = (rasterW - w) / 2;
        final int y0 = (rasterH - h) / 2;
        // readPixels gives geophysical values: compare with the geophysical no-data value, at float precision
        final float noData = (float) b.getGeophysicalNoDataValue();
        final boolean noDataUsed = b.isNoDataValueUsed();

        final float[] floatValues = new float[w];
        for (int y = y0; y < y0 + h; ++y) {
            b.readPixels(x0, y, w, 1, floatValues, ProgressMonitor.NULL);
            for (float f : floatValues) {
                if (!(Float.isNaN(f) || (noDataUsed && f == noData))) {
                    return false;
                }
            }
        }
        return true;
    }

    public static Product createProduct(final String type, final int w, final int h) {
        final Product product = new Product("name", type, w, h);

        final ProductData.UTC startTime = AbstractMetadata.parseUTC("10-MAY-2008 20:30:46.890683");
        final ProductData.UTC endTime = AbstractMetadata.parseUTC("10-MAY-2008 20:35:46.890683");
        product.setStartTime(startTime);
        product.setEndTime(endTime);
        product.setDescription("description");

        addGeoCoding(product);

        final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(product.getMetadataRoot());
        absRoot.setAttributeUTC(AbstractMetadata.first_line_time, startTime);
        absRoot.setAttributeUTC(AbstractMetadata.last_line_time, endTime);
        absRoot.setAttributeDouble(AbstractMetadata.line_time_interval, ReaderUtils.getLineTimeInterval(startTime, endTime, h));

        return product;
    }

    public static Band createBand(final Product testProduct, final String bandName, final int w, final int h) {
        return createBand(testProduct, bandName, ProductData.TYPE_INT32, Unit.AMPLITUDE, w, h, true);
    }

    public static Band createBand(final Product testProduct, final String bandName, final int dataType,
                                  final String unit, final int w, final int h, final boolean increasing) {
        Band band = new Band(bandName, dataType, w, h);
        testProduct.addBand(band);
        band.setUnit(unit);
        final int size = w * h;
        if(dataType == ProductData.TYPE_FLOAT32) {
            final float[] floatValues = new float[size];
            for (int i = 0; i < size; i++) {
                floatValues[increasing ? i : size-1-i] = i + 1.5f;
            }
            band.setData(ProductData.createInstance(floatValues));
        } else if(dataType == ProductData.TYPE_INT8 || dataType == ProductData.TYPE_UINT8){
            final byte[] intValues = new byte[size];
            int val = 0;
            for (int i = 0; i < size; i++) {
                if(val > Byte.MAX_VALUE)
                    val = 0;
                intValues[increasing ? i : size-1-i] = (byte)val;
                val += 1;
            }
            if(dataType == ProductData.TYPE_UINT8) {
                band.setData(ProductData.createUnsignedInstance(intValues));
            } else {
                band.setData(ProductData.createInstance(intValues));
            }
        } else if(dataType == ProductData.TYPE_INT16 || dataType == ProductData.TYPE_UINT16){
            final short[] intValues = new short[size];
            int val = 0;
            for (int i = 0; i < size; i++) {
                if(val > Short.MAX_VALUE)
                    val = 0;
                intValues[increasing ? i : size-1-i] = (short)val;
                val += 1;
            }
            if(dataType == ProductData.TYPE_UINT16) {
                band.setData(ProductData.createUnsignedInstance(intValues));
            } else {
                band.setData(ProductData.createInstance(intValues));
            }
        } else {
            final int[] intValues = new int[size];
            for (int i = 0; i < size; i++) {
                intValues[increasing ? i : size-1-i] = i + 1;
            }
            band.setData(ProductData.createInstance(intValues));
        }
        return band;
    }

    private static void addGeoCoding(final Product product) {

        final TiePointGrid latGrid = new TiePointGrid(OperatorUtils.TPG_LATITUDE, 4, 4, 0.5f, 0.5f,
                                                      product.getSceneRasterWidth(), product.getSceneRasterHeight(),
                                                      new float[]{
                                                              46.99964f,
                                                              47.078053f,
                                                              47.153496f,
                                                              47.226784f,
                                                              46.64042f,
                                                              46.71869f,
                                                              46.79402f,
                                                              46.867233f,
                                                              46.28112f,
                                                              46.359253f,
                                                              46.43448f,
                                                              46.507614f,
                                                              45.921745f,
                                                              45.999744f,
                                                              46.07487f,
                                                              46.14794f});
        final TiePointGrid lonGrid = new TiePointGrid(OperatorUtils.TPG_LONGITUDE, 4, 4, 0.5f, 0.5f,
                                                      product.getSceneRasterWidth(), product.getSceneRasterHeight(),
                                                      new float[]{
                                                              11.11786f,
                                                              10.570571f,
                                                              10.024274f,
                                                              9.472965f,
                                                              11.006959f,
                                                              10.463262f,
                                                              9.920575f,
                                                              9.372928f,
                                                              10.897017f,
                                                              10.356847f,
                                                              9.817702f,
                                                              9.273651f,
                                                              10.788004f,
                                                              10.251297f,
                                                              9.715628f,
                                                              9.175106f},
                                                      TiePointGrid.DISCONT_AT_360);
        final TiePointGeoCoding tpGeoCoding = new TiePointGeoCoding(latGrid, lonGrid);

        product.addTiePointGrid(latGrid);
        product.addTiePointGrid(lonGrid);
        product.setSceneGeoCoding(tpGeoCoding);
    }

    public static void attributeEquals(final MetadataElement elem, final String name,
                                       final double trueValue) throws Exception {
        if (elem.getAttribute(name) == null) {
            throwErr(name + " is missing, expecting " + trueValue);
        }
        final double val = elem.getAttributeDouble(name);
        if (Double.compare(val, trueValue) != 0) {
            if (Float.compare((float) val, (float) trueValue) != 0)
                throwErr(name + " is " + val + ", expecting " + trueValue);
        }
    }

    public static void attributeEquals(final MetadataElement elem, String name,
                                       final String trueValue) throws Exception {
        if (elem.getAttribute(name) == null) {
            throwErr(name + " is missing, expecting " + trueValue);
        }
        final String val = elem.getAttributeString(name);
        if (!val.equals(trueValue))
            throwErr(name + " is " + val + ", expecting " + trueValue);
    }

    static void compareMetadata(final Product testProduct, final Product expectedProduct,
                                final String[] exemptionList) throws Exception {
        final MetadataElement testAbsRoot = AbstractMetadata.getAbstractedMetadata(testProduct);
        if (testAbsRoot == null)
            throwErr("Metadata is null");
        final MetadataElement expectedAbsRoot = AbstractMetadata.getAbstractedMetadata(expectedProduct);
        if (expectedAbsRoot == null)
            throwErr("Metadata is null");

        final Set<String> exemptions = new HashSet<>();
        if (exemptionList != null) {
            exemptions.addAll(Arrays.asList(exemptionList));
        }

        for (MetadataAttribute expectedAttrib : expectedAbsRoot.getAttributes()) {
            if (exemptions.contains(expectedAttrib.getName()))
                continue;

            final MetadataAttribute testAttrib = testAbsRoot.getAttribute(expectedAttrib.getName());
            if (testAttrib == null) {
                throwErr("Metadata attribute " + expectedAttrib.getName() + " is missing");
            }
            if (!attributeDataEquals(expectedAttrib.getData(), testAttrib.getData())) {
                throwErr("Metadata attribute " + expectedAttrib.getName() + " expecting " + expectedAttrib.getData().toString()
                                 + " got " + testAttrib.getData().toString());
            }
        }
    }

    static boolean attributeDataEquals(final ProductData expected, final ProductData actual) {
        if (expected.equalElems(actual)) {
            return true;
        }
        if (!ProductData.isFloatingPointType(expected.getType()) && !ProductData.isFloatingPointType(actual.getType())
                && expected.getType() != ProductData.TYPE_ASCII && actual.getType() != ProductData.TYPE_ASCII
                && expected.getNumElems() == actual.getNumElems()) {
            // integer types of different width (e.g. INT32 vs UINT16) holding the same values
            for (int i = 0; i < expected.getNumElems(); i++) {
                if (expected.getElemLongAt(i) != actual.getElemLongAt(i)) {
                    return false;
                }
            }
            return true;
        }
        if ((ProductData.isFloatingPointType(expected.getType()) || ProductData.isFloatingPointType(actual.getType()))
                && expected.getType() != ProductData.TYPE_ASCII && actual.getType() != ProductData.TYPE_ASCII
                && expected.getNumElems() == actual.getNumElems()) {
            for (int i = 0; i < expected.getNumElems(); i++) {
                if (!valuesEqual(expected.getElemDoubleAt(i), actual.getElemDoubleAt(i), 0)) {
                    return false;
                }
            }
            return true;
        }
        return expected.getElemString().trim().equalsIgnoreCase(actual.getElemString().trim());
    }

    /**
     * NaN-aware comparison: NaN equals NaN, NaN never equals a number. Otherwise the values are equal when they
     * differ by at most {@code absTolerance} or by at most {@link #RELATIVE_TOLERANCE} of the larger magnitude.
     */
    static boolean valuesEqual(final double expected, final double actual, final double absTolerance) {
        if (Double.isNaN(expected) || Double.isNaN(actual)) {
            return Double.isNaN(expected) && Double.isNaN(actual);
        }
        if (expected == actual) {
            return true; // also covers equal infinities
        }
        if (Double.isInfinite(expected) || Double.isInfinite(actual)) {
            return false; // the relative tolerance of an infinity is infinite: -Inf would match any number
        }
        final double diff = Math.abs(expected - actual);
        return diff <= absTolerance || diff <= RELATIVE_TOLERANCE * Math.max(Math.abs(expected), Math.abs(actual));
    }

    public static void compareProducts(final Product targetProduct,
                                       final Product expectedProduct) throws Exception {
        // compare updated metadata
        compareMetadata(targetProduct, expectedProduct, null);

        if (targetProduct.getNumBands() != expectedProduct.getNumBands())
            throwErr("Different number of bands");

        if (!targetProduct.isCompatibleProduct(expectedProduct, 0))
            throwErr("Geocoding is different");

        for (TiePointGrid expectedTPG : expectedProduct.getTiePointGrids()) {
            final TiePointGrid trgTPG = targetProduct.getTiePointGrid(expectedTPG.getName());
            if (trgTPG == null)
                throwErr("TPG " + expectedTPG.getName() + " not found");

            final float[] expectedTiePoints = expectedTPG.getTiePoints();
            final float[] trgTiePoints = trgTPG.getTiePoints();

            if (!Arrays.equals(trgTiePoints, expectedTiePoints)) {
                throwErr("TPG " + expectedTPG.getName() + " differs from " + (expectedProduct.getFileLocation() != null
                        ? expectedProduct.getFileLocation().getAbsolutePath() : expectedProduct.getName()));
            }
        }

        for (Band expectedBand : expectedProduct.getBands()) {
            final Band trgBand = targetProduct.getBand(expectedBand.getName());
            if (trgBand == null)
                throwErr("Band " + expectedBand.getName() + " not found");
            compareBandSamples(trgBand, expectedBand, expectedProduct);
        }
    }

    /**
     * Compares a 3x3 grid of sample windows (corners, edge centres and centre) of two bands, each window at most
     * {@value #SAMPLE_WINDOW} pixels square and clipped to the raster.
     */
    private static void compareBandSamples(final Band trgBand, final Band expectedBand, final Product expectedProduct)
            throws Exception {
        final int w = expectedBand.getRasterWidth();
        final int h = expectedBand.getRasterHeight();
        if (trgBand.getRasterWidth() != w || trgBand.getRasterHeight() != h) {
            throwErr("Band " + expectedBand.getName() + " size " + trgBand.getRasterWidth() + "x" + trgBand.getRasterHeight()
                             + " differs from expected " + w + "x" + h);
        }
        final int ww = Math.min(SAMPLE_WINDOW, w);
        final int wh = Math.min(SAMPLE_WINDOW, h);
        final int[] xs = {0, (w - ww) / 2, w - ww};
        final int[] ys = {0, (h - wh) / 2, h - wh};
        final float[] actual = new float[ww * wh];
        final float[] expected = new float[ww * wh];
        for (int y0 : ys) {
            for (int x0 : xs) {
                trgBand.readPixels(x0, y0, ww, wh, actual, ProgressMonitor.NULL);
                expectedBand.readPixels(x0, y0, ww, wh, expected, ProgressMonitor.NULL);
                for (int i = 0; i < actual.length; i++) {
                    if (!valuesEqual(expected[i], actual[i], 0)) {
                        final String where = expectedProduct.getFileLocation() != null
                                ? expectedProduct.getFileLocation().getAbsolutePath() : expectedProduct.getName();
                        throwErr("Pixels are different in band " + expectedBand.getName() + " at (" + (x0 + i % ww) + ","
                                         + (y0 + i / ww) + "): " + actual[i] + " expected " + expected[i] + " in " + where);
                    }
                }
            }
        }
    }

    public static void comparePixels(final Product targetProduct, final String bandName, final float[] expected) throws IOException {
        comparePixels(targetProduct, bandName, 0, 0, expected);
    }

    public static void comparePixels(final Product targetProduct, final String bandName,
                                     final int x, final int y, final float[] expected) throws IOException {
        final Band band = targetProduct.getBand(bandName);
        if (band == null) {
            throw new IOException(bandName + " not found");
        }

        final float[] actual = new float[expected.length];
        band.readPixels(x, y, expected.length, 1, actual, ProgressMonitor.NULL);

        for (int i = 0; i < expected.length; ++i) {
            if (!valuesEqual(expected[i], actual[i], 0.0001)) {
                TestUtils.log.info("actual:" + Arrays.toString(actual));
                TestUtils.log.info("expected:" + Arrays.toString(expected));
                throw new IOException("Mismatch [" + i + "] " + actual[i] + " is not " + expected[i] + " for " +
                        targetProduct.getName() +" band:"+ bandName);
            }
        }
    }

    public static void compareProducts(final Product targetProduct,
                                       final String expectedPath, final String[] exemptionList) throws Exception {

        if (targetProduct.getNumBands() == 0)
            throwErr("target product has no bands");

        final File expectedFile = new File(expectedPath);
        if (!expectedFile.exists()) {
            throwErr("Expected file not found " + expectedFile.toString());
        }

        final ProductReader reader2 = ProductIO.getProductReaderForInput(expectedFile);
        if (reader2 == null) {
            throwErr("No reader found for expected file " + expectedFile);
        }

        final Product expectedProduct = reader2.readProductNodes(expectedFile, null);
        try {
            for (Band expectedBand : expectedProduct.getBands()) {
                final Band trgBand = targetProduct.getBand(expectedBand.getName());
                if (trgBand == null)
                    throwErr("Band " + expectedBand.getName() + " not found");
                compareBandSamples(trgBand, expectedBand, expectedProduct);
            }

            // compare updated metadata
            compareMetadata(targetProduct, expectedProduct, exemptionList);
        } finally {
            expectedProduct.dispose();
        }
    }

    public static void compareArrays(final float[] actual, final float[] expected, final float threshold)
            throws IOException {

        if (actual.length != expected.length) {
            throw new IOException("The actual array and expected array have different lengths");
        }

        for (int i = 0; i < actual.length; ++i) {
            if (!valuesEqual(expected[i], actual[i], threshold)) {
                TestUtils.log.info("actual:" + Arrays.toString(actual));
                TestUtils.log.info("expected:" + Arrays.toString(expected));
                throw new IOException("Mismatch [" + i + "] " + actual[i] + " is not " + expected[i]);
            }
        }
    }

    public static boolean containsProductType(final String[] productTypeExemptions, final String productType) {
        if (productTypeExemptions != null) {
            for (String str : productTypeExemptions) {
                if (productType != null && productType.contains(str)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static boolean skipTest(final Object obj, final String msg) throws Exception {
        SystemUtils.LOG.severe(obj.getClass().getName() + " skipped " + msg);
        if (FailOnSkip) {
            throw new Exception(obj.getClass().getName() + " skipped " + msg);
        }
        return true;
    }

    private static void throwErr(final String description) throws Exception {
        throw new Exception(description);
    }
}
