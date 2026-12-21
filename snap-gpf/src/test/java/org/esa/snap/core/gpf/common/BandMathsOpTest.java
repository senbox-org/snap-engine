/*
 * Copyright (C) 2014 Brockmann Consult GmbH (info@brockmann-consult.de)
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
package org.esa.snap.core.gpf.common;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.binding.PropertyContainer;
import com.bc.ceres.binding.PropertySet;
import com.bc.ceres.binding.dom.DefaultDomConverter;
import com.bc.ceres.binding.dom.DefaultDomElement;
import com.bc.ceres.binding.dom.DomElement;
import com.bc.ceres.core.ProgressMonitor;
import org.apache.commons.lang3.StringEscapeUtils;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.barithm.BandMathsVector;
import org.esa.snap.core.dataop.barithm.BandMathsVectorManager;
import org.esa.snap.core.gpf.GPF;
import org.esa.snap.core.gpf.GPFFacadeTest;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.annotations.ParameterDescriptorFactory;
import org.esa.snap.core.gpf.graph.*;
import org.esa.snap.core.util.StringUtils;
import org.esa.snap.core.util.io.FileUtils;
import org.geotools.referencing.CRS;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.junit.Ignore;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.opengis.referencing.FactoryException;
import org.opengis.referencing.crs.CoordinateReferenceSystem;
import org.opengis.referencing.operation.TransformException;

import java.awt.Rectangle;
import java.awt.geom.AffineTransform;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.text.ParseException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.List;

import static org.junit.Assert.*;
import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.*;

public class BandMathsOpTest {

    @Test
    public void testSimplestCase() throws Exception {
        Map<String, Object> parameters = new HashMap<>();
        BandMathsOp.BandDescriptor[] bandDescriptors = new BandMathsOp.BandDescriptor[1];
        bandDescriptors[0] = createBandDescription("aBandName", "1.0", ProductData.TYPESTRING_FLOAT32, "bigUnits");
        parameters.put("targetBands", bandDescriptors);
        Product sourceProduct = createTestProduct(4, 4, 0.1);
        Product targetProduct = GPF.createProduct("BandMaths", parameters, sourceProduct);

        assertNotNull(targetProduct);
        Band band = targetProduct.getBand("aBandName");
        assertNotNull(band);
        assertEquals("aDescription", band.getDescription());
        assertEquals("bigUnits", band.getUnit());
        assertEquals(ProductData.TYPE_FLOAT32, band.getDataType());

        float[] floatValues = new float[16];
        band.readPixels(0, 0, 4, 4, floatValues, ProgressMonitor.NULL);
        float[] expectedValues = new float[16];
        Arrays.fill(expectedValues, 1.0f);
        assertArrayEquals(expectedValues, floatValues, 1.0e-4f);

        assertNotNull(targetProduct.getStartTime());
        assertEquals(sourceProduct.getStartTime(), targetProduct.getStartTime());
        assertNotNull(targetProduct.getEndTime());
        assertEquals(sourceProduct.getEndTime(), targetProduct.getEndTime());
    }

    @Test
    public void testGeoCodingIsCopied() throws Exception {
        Map<String, Object> parameters = new HashMap<>();
        BandMathsOp.BandDescriptor[] bandDescriptors = new BandMathsOp.BandDescriptor[1];
        bandDescriptors[0] = createBandDescription("aBandName", "1.0", ProductData.TYPESTRING_UINT8, "simpleUnits");
        parameters.put("targetBands", bandDescriptors);
        Product sourceProduct = createTestProduct(4, 4, 0.1);
        CoordinateReferenceSystem decode = CRS.decode("EPSG:32632");
        Rectangle imageBounds = new Rectangle(4, 4);
        AffineTransform imageToMap = new AffineTransform();
        final GeoCoding geoCoding = new CrsGeoCoding(decode, imageBounds, imageToMap);

        sourceProduct.setSceneGeoCoding(geoCoding);
        Product targetProduct = GPF.createProduct("BandMaths", parameters, sourceProduct);

        assertNotNull(targetProduct);
        assertNotNull(targetProduct.getSceneGeoCoding());
        assertTrue(targetProduct.isUsingSingleGeoCoding());
    }

    @Test
    public void testGeoCodingIsCopiedWithRasterInExpresssion() throws Exception {
        Product sourceProduct = createTestProduct(4, 4, 0.1);
        CoordinateReferenceSystem decode = CRS.decode("EPSG:32632");
        Rectangle imageBounds = new Rectangle(4, 4);
        AffineTransform imageToMap = new AffineTransform();
        final GeoCoding geoCoding = new CrsGeoCoding(decode, imageBounds, imageToMap);
        sourceProduct.setSceneGeoCoding(geoCoding);

        Map<String, Object> parameters = new HashMap<>();
        BandMathsOp.BandDescriptor[] bandDescriptors = new BandMathsOp.BandDescriptor[1];
        bandDescriptors[0] = createBandDescription("aBandName", "band1 * 2.0", ProductData.TYPESTRING_UINT8, "simpleUnits");
        parameters.put("targetBands", bandDescriptors);

        Product targetProduct = GPF.createProduct("BandMaths", parameters, sourceProduct);

        assertNotNull(targetProduct);
        assertNotNull(targetProduct.getSceneGeoCoding());
        assertNotNull(targetProduct.getBand("aBandName").getGeoCoding());
    }

    @Test
    public void testTwoExpressionWithMultiSize() throws Exception {
        Product sourceProduct1 = createTestProduct(4, 4, 0.1);
        AffineTransform imageToMap = new AffineTransform();
        final GeoCoding geoCoding = new CrsGeoCoding(CRS.decode("EPSG:32632"), new Rectangle(4, 4), imageToMap);
        sourceProduct1.setSceneGeoCoding(geoCoding);

        Product sourceProduct2 = createTestProduct(12, 12, 0.1);
        AffineTransform imageToMap2 = new AffineTransform();
        final GeoCoding geoCoding2 = new CrsGeoCoding(CRS.decode("EPSG:32632"), new Rectangle(12, 12), imageToMap2);
        sourceProduct2.setSceneGeoCoding(geoCoding2);

        Map<String, Object> parameters = new HashMap<>();
        BandMathsOp.BandDescriptor[] bandDescriptors = new BandMathsOp.BandDescriptor[2];
        bandDescriptors[0] = createBandDescription("aBandName1", "$sourceProduct.1.band1 + $sourceProduct.1.band2", ProductData.TYPESTRING_UINT16,
                                                   "simpleUnits");
        bandDescriptors[1] = createBandDescription("aBandName2", "$sourceProduct.2.band1 + $sourceProduct.2.band2", ProductData.TYPESTRING_UINT16,
                                                   "simpleUnits");
        parameters.put("targetBands", bandDescriptors);

        Product targetProduct = GPF.createProduct("BandMaths", parameters, sourceProduct1, sourceProduct2);

        assertNotNull(targetProduct);
        assertNotNull(targetProduct.getSceneGeoCoding());
        assertFalse(targetProduct.isUsingSingleGeoCoding());

        final GeoCoding targetGC1 = targetProduct.getBand("aBandName1").getGeoCoding();
        final GeoCoding targetGC2 = targetProduct.getBand("aBandName2").getGeoCoding();
        assertNotSame(targetGC1, targetGC2);
    }

    @Test
    public void testReferencingTwoProducts() throws Exception {
        Product sourceProduct1 = createTestProduct(4, 4, 0.1);
        final GeoCoding geoCoding = new CrsGeoCoding(CRS.decode("EPSG:32632"), new Rectangle(4, 4), new AffineTransform());
        sourceProduct1.setSceneGeoCoding(geoCoding);

        Product sourceProduct2 = createTestProduct(4, 4, 0.1);
        final GeoCoding geoCoding2 = new CrsGeoCoding(CRS.decode("EPSG:32632"), new Rectangle(4, 4), new AffineTransform());
        sourceProduct2.setSceneGeoCoding(geoCoding2);

        Map<String, Object> parameters = new HashMap<>();
        BandMathsOp.BandDescriptor[] bandDescriptors = new BandMathsOp.BandDescriptor[2];
        bandDescriptors[0] = createBandDescription("aBandName1WithDot", "$sourceProduct.1.band1 + $sourceProduct.1.band2",
                                                   ProductData.TYPESTRING_FLOAT32, "unit");
        bandDescriptors[1] = createBandDescription("aBandName2WithDot", "$sourceProduct.1.band1 + $sourceProduct.2.band3",
                                                   ProductData.TYPESTRING_FLOAT32, "unit");
        parameters.put("targetBands", bandDescriptors);

        Product targetProduct = GPF.createProduct("BandMaths", parameters, sourceProduct1, sourceProduct2);

        assertNotNull(targetProduct);
        assertNotNull(targetProduct.getSceneGeoCoding());

        assertEquals(3.5, targetProduct.getBand("aBandName1WithDot").getSampleFloat(0, 0), 1.0e-6);
        assertEquals(4.0, targetProduct.getBand("aBandName2WithDot").getSampleFloat(0, 0), 1.0e-6);

    }

    @Test
    public void testOneExpressionWithMultiSize() throws Exception {
        Product sourceProduct = createTestProduct(4, 4, 0.1);
        Band band4 = new Band("band4", ProductData.TYPE_INT16, 10, 10);
        sourceProduct.addBand(band4);
        short[] shortValues = new short[10 * 10];
        Arrays.fill(shortValues, (short) 12);
        band4.setData(ProductData.createInstance(shortValues));

        CoordinateReferenceSystem decode = CRS.decode("EPSG:32632");
        Rectangle imageBounds = new Rectangle(4, 4);
        AffineTransform imageToMap = new AffineTransform();
        final GeoCoding geoCoding = new CrsGeoCoding(decode, imageBounds, imageToMap);

        sourceProduct.setSceneGeoCoding(geoCoding);

        Map<String, Object> parameters = new HashMap<>();
        BandMathsOp.BandDescriptor[] bandDescriptors = new BandMathsOp.BandDescriptor[1];
        bandDescriptors[0] = createBandDescription("aBandName", "band1 * band4", ProductData.TYPESTRING_UINT8, "simpleUnits");
        parameters.put("targetBands", bandDescriptors);
        try {
            GPF.createProduct("BandMaths", parameters, sourceProduct);
            fail("Should fail, because bands have different size");
        } catch (OperatorException e) {
            //expected
        }

    }

    @Test
    public void testSimplestCaseWithFactoryMethod() throws Exception {
        Product sourceProduct = createTestProduct(4, 4, 0.1);

        BandMathsOp bandMathsOp = createBooleanExpressionBand(sourceProduct, "band1 > 0");
        assertNotNull(bandMathsOp);

        Product targetProduct = bandMathsOp.getTargetProduct();
        assertNotNull(targetProduct);

        Band band = targetProduct.getBandAt(0);
        assertNotNull(band);
        assertEquals(ProductData.TYPE_INT8, band.getDataType());

        int[] intValues = new int[16];
        band.readPixels(0, 0, 4, 4, intValues, ProgressMonitor.NULL);
        int[] expectedValues = new int[16];
        Arrays.fill(expectedValues, 1);
        assertArrayEquals(expectedValues, intValues);
    }

    @Test
    public void testScaledInputBand() throws Exception {
        Map<String, Object> parameters = new HashMap<>();
        BandMathsOp.BandDescriptor[] bandDescriptors = new BandMathsOp.BandDescriptor[2];
        bandDescriptors[0] = createBandDescription("aBandName", "band3", ProductData.TYPESTRING_FLOAT32, "milliUnits");
        bandDescriptors[1] = createBandDescription("bBandName", "band3.raw & 64", ProductData.TYPESTRING_INT32, "noUnits");
        parameters.put("targetBands", bandDescriptors);
        Product sourceProduct = createTestProduct(4, 4, 0.1);
        Product targetProduct = GPF.createProduct("BandMaths", parameters, sourceProduct);

        assertNotNull(targetProduct);
        Band band = targetProduct.getBand("aBandName");
        assertNotNull(band);
        assertEquals("aDescription", band.getDescription());
        assertEquals("milliUnits", band.getUnit());
        assertEquals(ProductData.TYPE_FLOAT32, band.getDataType());

        float[] floatValues = new float[16];
        band.readPixels(0, 0, 4, 4, floatValues, ProgressMonitor.NULL);
        float[] expectedValues = new float[16];
        Arrays.fill(expectedValues, 3.0f);
        assertArrayEquals(expectedValues, floatValues, 1.0e-4f);

        Band bband = targetProduct.getBand("bBandName");
        int[] intValues = new int[16];
        bband.readPixels(0, 0, 4, 4, intValues, ProgressMonitor.NULL);
        int[] expectedIntValues = new int[16];
        Arrays.fill(expectedValues, (3 & 64));
        assertArrayEquals(expectedIntValues, intValues);
    }

    @Test
    public void testScaledOutputBand() throws Exception {
        Map<String, Object> parameters = new HashMap<>();
        BandMathsOp.BandDescriptor[] bandDescriptors = new BandMathsOp.BandDescriptor[1];
        bandDescriptors[0] = createBandDescription("aBandName", "band1", ProductData.TYPESTRING_FLOAT32, "milliUnits", 0.1, 5.0);
        parameters.put("targetBands", bandDescriptors);
        Product sourceProduct = createTestProduct(4, 4, 0.1);
        Product targetProduct = GPF.createProduct("BandMaths", parameters, sourceProduct);

        assertNotNull(targetProduct);
        Band band = targetProduct.getBand("aBandName");
        assertNotNull(band);
        assertEquals("aDescription", band.getDescription());
        assertEquals("milliUnits", band.getUnit());
        assertEquals(ProductData.TYPE_FLOAT32, band.getDataType());
        assertEquals(0.1, band.getScalingFactor(), 1E-6);
        assertEquals(5.0, band.getScalingOffset(), 1E-6);

        float[] floatValues = new float[16];
        band.readPixels(0, 0, 4, 4, floatValues, ProgressMonitor.NULL);
        float[] expectedValues = new float[16];
        Arrays.fill(expectedValues, 1.0F);
        assertArrayEquals(expectedValues, floatValues, 1.0e-4f);
    }

    @Test
    public void testTwoSourceBandsOneTargetBand() throws Exception {
        Product sourceProduct = createTestProduct(4, 4, 0.1);
        Map<String, Object> parameters = new HashMap<>();
        BandMathsOp.BandDescriptor[] bandDescriptors = new BandMathsOp.BandDescriptor[1];
        bandDescriptors[0] = createBandDescription("aBandName", "band1 + band2", ProductData.TYPESTRING_FLOAT32, "");
        parameters.put("targetBands", bandDescriptors);

        Product targetProduct = GPF.createProduct("BandMaths", parameters, sourceProduct);
        Band band = targetProduct.getBand("aBandName");

        float[] actualValues = new float[16];
        band.readPixels(0, 0, 4, 4, actualValues, ProgressMonitor.NULL);
        float[] expectedValues = new float[16];
        Arrays.fill(expectedValues, 3.5f);
        assertArrayEquals(expectedValues, actualValues, 1.0e-4f);
    }

    @Test
    public void testTwoSourceBandsTwoTargetBands() throws Exception {
        Product sourceProduct = createTestProduct(4, 4, 0.1);
        Map<String, Object> parameters = new HashMap<>();
        BandMathsOp.BandDescriptor[] bandDescriptors = new BandMathsOp.BandDescriptor[2];
        bandDescriptors[0] = createBandDescription("b1", "band1 + band2 < 3.0", ProductData.TYPESTRING_INT8, "milliUnit");
        bandDescriptors[1] = createBandDescription("b2", "band1 + band2 + 2.5", ProductData.TYPESTRING_INT32, "maxiUnit");
        parameters.put("targetBands", bandDescriptors);

        Product targetProduct = GPF.createProduct("BandMaths", parameters, sourceProduct);
        Band b1 = targetProduct.getBand("b1");

        assertEquals("milliUnit", b1.getUnit());
        b1.readRasterDataFully(ProgressMonitor.NULL);
        assertTrue(b1.getRasterData().getElems() instanceof byte[]);
        byte[] actualBooleanValues = (byte[]) b1.getRasterData().getElems();
        byte[] expectedBooleanValues = new byte[16];
        Arrays.fill(expectedBooleanValues, (byte) 0);
        assertArrayEquals(expectedBooleanValues, actualBooleanValues);

        Band b2 = targetProduct.getBand("b2");

        assertEquals("maxiUnit", b2.getUnit());
        b2.readRasterDataFully(ProgressMonitor.NULL);
        assertTrue(b2.getRasterData().getElems() instanceof int[]);
        int[] actualIntValues = (int[]) b2.getRasterData().getElems();
        int[] expectedIntValues = new int[16];
        Arrays.fill(expectedIntValues, 6);
        assertArrayEquals(expectedIntValues, actualIntValues);
    }

    @Test
    public void testTwoSourceProductsOneTargetBand() throws Exception {
        Product sourceProduct1 = createTestProduct(4, 4, 0.1);
        Product sourceProduct2 = createTestProduct(4, 4, 0.1);
        Map<String, Object> parameters = new HashMap<>();
        BandMathsOp.BandDescriptor[] bandDescriptors = new BandMathsOp.BandDescriptor[1];
        bandDescriptors[0] = createBandDescription("aBandName", "$sourceProduct.1.band1 + $sourceProduct.2.band2",
                                                   ProductData.TYPESTRING_FLOAT32, "milliUnit");
        parameters.put("targetBands", bandDescriptors);

        Product targetProduct = GPF.createProduct("BandMaths", parameters,
                                                  sourceProduct1, sourceProduct2);
        Band band = targetProduct.getBand("aBandName");

        float[] actualValues = new float[16];
        band.readPixels(0, 0, 4, 4, actualValues, ProgressMonitor.NULL);
        float[] expectedValues = new float[16];
        Arrays.fill(expectedValues, 3.5f);
        assertArrayEquals(expectedValues, actualValues, 1.0e-4f);
    }

    @Test
    public void testTwoSourceProductsWithNames() throws Exception {
        HashMap<String, Product> productMap = new HashMap<>();
        productMap.put("numberOne", createTestProduct(4, 4, 0.1));
        productMap.put("numberTwo", createTestProduct(4, 4, 0.1));
        Map<String, Object> parameters = new HashMap<>();
        BandMathsOp.BandDescriptor[] bandDescriptors = new BandMathsOp.BandDescriptor[1];
        bandDescriptors[0] = createBandDescription("aBandName", "$numberOne.band1 + $numberTwo.band2",
                                                   ProductData.TYPESTRING_FLOAT32, "milliUnit");
        parameters.put("targetBands", bandDescriptors);

        Product targetProduct = GPF.createProduct("BandMaths", parameters, productMap);
        Band band = targetProduct.getBand("aBandName");

        float[] actualValues = new float[16];
        band.readPixels(0, 0, 4, 4, actualValues, ProgressMonitor.NULL);
        float[] expectedValues = new float[16];
        Arrays.fill(expectedValues, 3.5f);
        assertArrayEquals(expectedValues, actualValues, 1.0e-4f);
    }

    @Test
    public void testDivisionByZero() throws Exception {
        Map<String, Object> parameters = new HashMap<>();
        BandMathsOp.BandDescriptor[] bandDescriptors = new BandMathsOp.BandDescriptor[1];
        bandDescriptors[0] = createBandDescription("aBandName", "band1/0.0", ProductData.TYPESTRING_FLOAT32, "bigUnits");
        parameters.put("targetBands", bandDescriptors);
        Product sourceProduct = createTestProduct(4, 4, 0.1);
        Product targetProduct = GPF.createProduct("BandMaths", parameters, sourceProduct);

        assertNotNull(targetProduct);
        Band band = targetProduct.getBand("aBandName");
        assertNotNull(band);
        assertEquals("aDescription", band.getDescription());
        assertEquals("bigUnits", band.getUnit());
        assertEquals(ProductData.TYPE_FLOAT32, band.getDataType());

        float[] floatValues = new float[16];
        band.readPixels(0, 0, 4, 4, floatValues, ProgressMonitor.NULL);
        float[] expectedValues = new float[16];
        Arrays.fill(expectedValues, Float.NaN);
        assertArrayEquals(expectedValues, floatValues, 1.0e-4f);
    }

    @Test
    @Ignore // @todo 1 related to LazyLoadingGeocoding - check why it fails
    public void testLatLon() throws Exception {
        Map<String, Object> parameters = new HashMap<>();
        BandMathsOp.BandDescriptor[] bandDescriptors = new BandMathsOp.BandDescriptor[2];
        bandDescriptors[0] = createBandDescription("latBand", "LAT", ProductData.TYPESTRING_FLOAT32, "°");
        bandDescriptors[1] = createBandDescription("lonBand", "LON", ProductData.TYPESTRING_FLOAT32, "°");
        parameters.put("targetBands", bandDescriptors);
        int width = 2400;
        int height = 4200;
        Product sourceProduct = createTestProduct(width, height, 0.01);
        Product targetProduct = GPF.createProduct("BandMaths", parameters, sourceProduct);

        Band latBand = targetProduct.getBand("latBand");
        assertEquals(0.0, latBand.readPixels(0, 0, 1, 1, new float[1], ProgressMonitor.NULL)[0], 1.0e-4);
        assertEquals(0.0, latBand.readPixels(width - 1, 0, 1, 1, new float[1], ProgressMonitor.NULL)[0], 1.0e-4);
        assertEquals(-3.0, latBand.readPixels(0, 300, 1, 1, new float[1], ProgressMonitor.NULL)[0], 1.0e-4);
        assertEquals(-41.99, latBand.readPixels(width - 1, height - 1, 1, 1, new float[1], ProgressMonitor.NULL)[0], 1.0e-4);
        assertEquals(-41.99, latBand.readPixels(0, height - 1, 1, 1, new float[1], ProgressMonitor.NULL)[0], 1.0e-4);

        Band lonBand = targetProduct.getBand("lonBand");
        assertEquals(0.0, lonBand.readPixels(0, 0, 1, 1, new float[1], ProgressMonitor.NULL)[0], 1.0e-4);
        assertEquals(1.73, lonBand.readPixels(173, 0, 1, 1, new float[1], ProgressMonitor.NULL)[0], 1.0e-4);
        assertEquals(23.99, lonBand.readPixels(width - 1, 0, 1, 1, new float[1], ProgressMonitor.NULL)[0], 1.0e-4);
        assertEquals(23.99, lonBand.readPixels(width - 1, height - 1, 1, 1, new float[1], ProgressMonitor.NULL)[0], 1.0e-4);
        assertEquals(0.0, lonBand.readPixels(0, height - 1, 1, 1, new float[1], ProgressMonitor.NULL)[0], 1.0e-4);
    }

    @Test
    public void testGraph() throws Exception {
        HashMap<String, Object> parameterMap = new HashMap<>();
        Class<BandMathsOp> opType = BandMathsOp.class;

        Graph graph = GraphIO.read(new InputStreamReader(getClass().getResourceAsStream("BandMathsOpTest.xml")));
        Node bandMathsNode = graph.getNode("bandMathsNode");
        DomElement configurationDomElement = bandMathsNode.getConfiguration();
        ParameterDescriptorFactory parameterDescriptorFactory = new ParameterDescriptorFactory();

        PropertySet parameterSet = PropertyContainer.createMapBacked(parameterMap, opType, parameterDescriptorFactory);
        assertNotNull(parameterSet.getProperty("targetBands"));
        assertNull(parameterSet.getProperty("targetBands").getValue());
        assertNotNull(parameterSet.getProperty("variables"));
        assertNull(parameterSet.getProperty("variables").getValue());

        DefaultDomConverter domConverter = new DefaultDomConverter(opType, parameterDescriptorFactory);
        domConverter.convertDomToValue(configurationDomElement, parameterSet);
        assertNotNull(parameterSet.getProperty("targetBands"));
        assertNotNull(parameterSet.getProperty("targetBands").getValue());
        assertNotNull(parameterSet.getProperty("variables"));
        assertNotNull(parameterSet.getProperty("variables").getValue());

        Object targetBandsObj = parameterSet.getProperty("targetBands").getValue();
        assertTrue(targetBandsObj instanceof BandMathsOp.BandDescriptor[]);
        BandMathsOp.BandDescriptor[] targetBands = (BandMathsOp.BandDescriptor[]) targetBandsObj;
        assertEquals(2, targetBands.length);
        assertEquals("reflec_13", targetBands[0].name);
        assertEquals("reflec_14", targetBands[1].name);

        Object variablesObj = parameterSet.getProperty("variables").getValue();
        assertTrue(variablesObj instanceof BandMathsOp.Variable[]);
        BandMathsOp.Variable[] variables = (BandMathsOp.Variable[]) variablesObj;
        assertEquals(3, variables.length);
        assertEquals("SOLAR_FLUX_13", variables[0].name);
        assertEquals("float32", variables[0].type);
        assertEquals("SOLAR_FLUX_14", variables[1].name);
        assertEquals("float32", variables[1].type);
        assertEquals("PI", variables[2].name);
        assertEquals("float64", variables[2].type);

        InputStreamReader inputStreamReader = new InputStreamReader(getClass().getResourceAsStream("BandMathsOpParameters.xml"));
        String expectedXML = FileUtils.readText(inputStreamReader).trim();
        DefaultDomElement parameters = new DefaultDomElement("parameters");
        domConverter.convertValueToDom(parameterSet, parameters);
        assertEquals(expectedXML, StringEscapeUtils.unescapeXml(parameters.toXml().trim()));
    }

    @Test
    @STTM("SNAP-4028")
    public void testEmptyExpressionGraph() throws Exception {
        HashMap<String, Object> parameterMap = new HashMap<>();
        Class<BandMathsOp> opType = BandMathsOp.class;

        String filePath = GPFFacadeTest.class.getResource("test-product.dim").toURI().getPath();
        String graphOpXml = "<graph id=\"g\">\n" +
                "    <version>1.0</version>\n" +
                "    <node id=\"readNode\">\n" +
                "        <operator>Read</operator>\n" +
                "\t\t<parameters class=\"com.bc.ceres.binding.dom.XppDomElement\">\n" +
                "            <file>" + filePath + "</file>\n" +
                "        </parameters>\n" +
                "    </node>\n" +
                "    <node id=\"bandMathsNode\">\n" +
                "        <operator>BandMaths</operator>\n" +
                "        <sources>\n" +
                "            <sourceProducts>readNode</sourceProducts>\n" +
                "        </sources>\n" +
                "\t\t<parameters class=\"com.bc.ceres.binding.dom.XppDomElement\">\n" +
                "\t\t  <targetBands>\n" +
                "\t\t\t<targetBand>\n" +
                "\t\t\t  <name>emptyBand</name>\n" +
                "\t\t\t  <type>float32</type>\n" +
                "\t\t\t  <expression/>\n" +
                "\t\t\t  <description/>\n" +
                "\t\t\t  <unit/>\n" +
                "\t\t\t  <noDataValue>0.0</noDataValue>\n" +
                "\t\t\t</targetBand>\n" +
                "\t\t  </targetBands>\n" +
                "\t\t  <variables/>\n" +
                "\t\t</parameters>\n" +
                "    </node>\n" +
                "</graph>";

        Graph graph = GraphIO.read( new StringReader(graphOpXml));

        Node bandMathsNode = graph.getNode("bandMathsNode");
        DomElement configurationDomElement = bandMathsNode.getConfiguration();
        ParameterDescriptorFactory parameterDescriptorFactory = new ParameterDescriptorFactory();

        PropertySet parameterSet = PropertyContainer.createMapBacked(parameterMap, opType, parameterDescriptorFactory);

        DefaultDomConverter domConverter = new DefaultDomConverter(opType, parameterDescriptorFactory);
        domConverter.convertDomToValue(configurationDomElement, parameterSet);
        assertNotNull(parameterSet.getProperty("targetBands"));
        assertNotNull(parameterSet.getProperty("targetBands").getValue());
        assertNotNull(parameterSet.getProperty("variables"));
        assertNotNull(parameterSet.getProperty("variables").getValue());

        Object targetBandsObj = parameterSet.getProperty("targetBands").getValue();
        assertTrue(targetBandsObj instanceof BandMathsOp.BandDescriptor[]);
        BandMathsOp.BandDescriptor[] targetBands = (BandMathsOp.BandDescriptor[]) targetBandsObj;
        assertEquals(1, targetBands.length);
        assertEquals("emptyBand", targetBands[0].name);
        assertTrue(StringUtils.isNullOrEmpty(targetBands[0].expression));

        Object variablesObj = parameterSet.getProperty("variables").getValue();
        assertTrue(variablesObj instanceof BandMathsOp.Variable[]);
        BandMathsOp.Variable[] variables = (BandMathsOp.Variable[]) variablesObj;
        assertEquals(0, variables.length);

        Exception exception = assertThrows(GraphException.class, ()->new GraphProcessor().executeGraph(graph, ProgressMonitor.NULL));
        assertEquals("[NodeId: bandMathsNode] Could not parse expression: 'null'. Empty expression.", exception.getMessage());
    }

    @Test
    @STTM("SNAP-4335")
    public void vectorExpressionCreatesAndComputesSeparateBands() throws Exception {
        Product source = createTestProduct(4, 4, 0.1);
        BandMathsOp.BandDescriptor vector = createBandDescription("result", "[band1, band2] * 2", ProductData.TYPESTRING_FLOAT32, "units");
        BandMathsOp.BandDescriptor scalar = createBandDescription("scalar", "band1 + 3", ProductData.TYPESTRING_FLOAT32, "units");
        Product target = GPF.createProduct("BandMaths", Map.of("targetBands", new BandMathsOp.BandDescriptor[]{vector, scalar}), source);

        assertArrayEquals(new String[]{"result_1", "result_2", "scalar"}, target.getBandNames());

        for (int i = 0; i < 2; i++) {
            float[] expected = new float[16];
            source.getBandAt(i).readPixels(0, 0, 4, 4, expected, ProgressMonitor.NULL);

            for (int j = 0; j < expected.length; j++) {
                expected[j] *= 2;
            }

            float[] actual = new float[16];
            target.getBand("result_" + (i + 1)).readPixels(0, 0, 4, 4, actual, ProgressMonitor.NULL);
            assertArrayEquals(expected, actual, 1.0e-5f);
        }
        assertEquals("[band1, band2] * 2", vector.expression);
    }

    @Test
    @STTM("SNAP-4335")
    public void vectorTargetNameCollisionIsRejected() throws Exception {
        Product source = createTestProduct(4, 4, 0.1);
        BandMathsOp.BandDescriptor vector = createBandDescription("result", "[band1, band2]", ProductData.TYPESTRING_FLOAT32, "units");
        BandMathsOp.BandDescriptor scalar = createBandDescription("result_2", "1", ProductData.TYPESTRING_FLOAT32, "units");

        OperatorException error = assertThrows(OperatorException.class, () -> GPF.createProduct("BandMaths", Map.of("targetBands", new BandMathsOp.BandDescriptor[]{vector, scalar}), source));
        assertTrue(error.getMessage().contains("result_2"));
    }

    @Test
    @STTM("SNAP-4335")
    public void savedVectorsAreExpandedBeforeComputingTiles() throws Exception {
        BandMathsVectorManager manager = mock(BandMathsVectorManager.class);
        when(manager.getAll()).thenReturn(List.of(new BandMathsVector("test_vector", List.of("band1", "band2"))));

        try (MockedStatic<BandMathsVectorManager> provider = mockStatic(BandMathsVectorManager.class)) {
            provider.when(BandMathsVectorManager::getInstance).thenReturn(manager);
            Product source = createTestProduct(4, 4, 0.1);
            BandMathsOp.BandDescriptor vector = createBandDescription("result", "test_vector + 2", ProductData.TYPESTRING_FLOAT32, "units");
            Product target = GPF.createProduct("BandMaths", Map.of("targetBands", new BandMathsOp.BandDescriptor[]{vector}), source);

            assertNotNull(target.getBand("result_1"));
            assertNotNull(target.getBand("result_2"));

            float[] values = new float[16];
            target.getBand("result_1").readPixels(0, 0, 4, 4, values, ProgressMonitor.NULL);

            for (float value : values) {
                assertEquals(3.0f, value, 0.00001f);
            }
        }
    }

    @Test
    @STTM("SNAP-4335")
    public void vectorComponentsCanReferenceDifferentSourceProducts() throws Exception {
        Product first = createTestProduct(4, 4, 0.1);
        Product second = createTestProduct(4, 4, 0.1);
        BandMathsOp.BandDescriptor vector = createBandDescription("result", "[$sourceProduct.1.band1, $sourceProduct.2.band2] * 2", ProductData.TYPESTRING_FLOAT32, "units");
        Product target = GPF.createProduct("BandMaths", Map.of("targetBands", new BandMathsOp.BandDescriptor[]{vector}), first, second);
        float[] expected = new float[16];
        float[] actual = new float[16];
        second.getBand("band2").readPixels(0, 0, 4, 4, expected, ProgressMonitor.NULL);

        for (int i = 0; i < expected.length; i++) {
            expected[i] *= 2;
        }
        target.getBand("result_2").readPixels(0, 0, 4, 4, actual, ProgressMonitor.NULL);

        assertArrayEquals(expected, actual, 0.00001f);
    }

    @Test
    @STTM("SNAP-4335")
    public void oneComponentVectorStillUsesNumberedName() throws Exception {
        Product source = createTestProduct(4, 4, 0.1);
        BandMathsOp.BandDescriptor vector = createBandDescription("result", "[band1]", ProductData.TYPESTRING_FLOAT32, "units");
        Product target = GPF.createProduct("BandMaths", Map.of("targetBands", new BandMathsOp.BandDescriptor[]{vector}), source);

        assertArrayEquals(new String[]{"result_1"}, target.getBandNames());
    }

    @Test
    @STTM("SNAP-4335")
    public void vectorComponentsCanUseOperatorVariables() throws Exception {
        Product source = createTestProduct(4, 4, 0.1);
        BandMathsOp.BandDescriptor vector = createBandDescription("result", "[band1, band2] * scale", ProductData.TYPESTRING_FLOAT32, "units");
        BandMathsOp.Variable scale = new BandMathsOp.Variable();
        scale.name = "scale";
        scale.type = ProductData.TYPESTRING_FLOAT32;
        scale.value = "3";

        Product target = GPF.createProduct("BandMaths", Map.of("targetBands", new BandMathsOp.BandDescriptor[]{vector}, "variables", new BandMathsOp.Variable[]{scale}), source);
        float[] values = new float[16];
        target.getBand("result_1").readPixels(0, 0, 4, 4, values, ProgressMonitor.NULL);

        for (float value : values) {
            assertEquals(3.0f, value, 0.00001f);
        }
    }

    @Test
    @STTM("SNAP-4335")
    public void vectorComponentsCanHaveDifferentRasterSizes() throws Exception {
        Product source = createTestProduct(4, 4, 0.1);
        Band small = new Band("small", ProductData.TYPE_FLOAT32, 2, 2);
        small.setData(ProductData.createInstance(new float[]{1, 2, 3, 4}));
        source.addBand(small);
        BandMathsOp.BandDescriptor vector = createBandDescription("result", "[band1, small]", ProductData.TYPESTRING_FLOAT32, "units");
        Product target = GPF.createProduct("BandMaths", Map.of("targetBands", new BandMathsOp.BandDescriptor[]{vector}), source);

        assertEquals(4, target.getBand("result_1").getRasterWidth());
        assertEquals(2, target.getBand("result_2").getRasterWidth());

        float[] values = new float[4];
        target.getBand("result_2").readPixels(0, 0, 2, 2, values, ProgressMonitor.NULL);
        assertArrayEquals(new float[]{1, 2, 3, 4}, values, 0.00001f);
    }


    private static BandMathsOp.BandDescriptor createBandDescription(String bandName, String expression, String type, String unit) {
        return createBandDescription(bandName, expression, type, unit, null, null);
    }

    private static BandMathsOp.BandDescriptor createBandDescription(String bandName, String expression, String type, String unit,
                                                                    Double scalingFactor, Double scalingOffset) {
        BandMathsOp.BandDescriptor bandDescriptor = new BandMathsOp.BandDescriptor();
        bandDescriptor.name = bandName;
        bandDescriptor.description = "aDescription";
        bandDescriptor.expression = expression;
        bandDescriptor.type = type;
        bandDescriptor.unit = unit;
        bandDescriptor.scalingFactor = scalingFactor;
        bandDescriptor.scalingOffset = scalingOffset;
        return bandDescriptor;
    }


    private static Product createTestProduct(int w, int h, double pixelSize) throws ParseException, FactoryException, TransformException {
        Product testProduct = new Product("p", "t", w, h);
        Band band1 = testProduct.addBand("band1", ProductData.TYPE_INT32);
        int[] intValues = new int[w * h];
        Arrays.fill(intValues, 1);
        band1.setData(ProductData.createInstance(intValues));

        Band band2 = testProduct.addBand("band2", ProductData.TYPE_FLOAT32);
        float[] floatValues = new float[w * h];
        Arrays.fill(floatValues, 2.5f);
        band2.setData(ProductData.createInstance(floatValues));

        Band band3 = testProduct.addBand("band3", ProductData.TYPE_INT16);
        band3.setScalingFactor(0.5);
        short[] shortValues = new short[w * h];
        Arrays.fill(shortValues, (short) 6);
        band3.setData(ProductData.createInstance(shortValues));

        testProduct.setStartTime(ProductData.UTC.parse("01-APR-2011 11:22:33"));
        testProduct.setEndTime(ProductData.UTC.parse("02-APR-2011 11:22:33"));

        testProduct.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84,
                                                       w, h,
                                                       0, 0,
                                                       pixelSize, pixelSize,
                                                       0.5, 0.5));
        return testProduct;
    }

    private static BandMathsOp createBooleanExpressionBand(Product sourceProduct, String expression) {
        BandMathsOp.BandDescriptor bandDescriptor = new BandMathsOp.BandDescriptor();
        bandDescriptor.name = "band1";
        bandDescriptor.expression = expression;
        bandDescriptor.type = ProductData.TYPESTRING_INT8;

        BandMathsOp bandMathsOp = new BandMathsOp();
        bandMathsOp.setSourceProduct(sourceProduct);
        bandMathsOp.setTargetBandDescriptors(bandDescriptor);
        return bandMathsOp;
    }


}
