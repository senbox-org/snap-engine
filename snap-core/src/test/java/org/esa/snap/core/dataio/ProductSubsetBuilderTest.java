/*
 * Copyright (C) 2010 Brockmann Consult GmbH (info@brockmann-consult.de)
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

package org.esa.snap.core.dataio;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.ColorPaletteDef;
import org.esa.snap.core.datamodel.GcpDescriptor;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.ImageInfo;
import org.esa.snap.core.datamodel.IndexCoding;
import org.esa.snap.core.datamodel.PinDescriptor;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Placemark;
import org.esa.snap.core.datamodel.PlacemarkDescriptor;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGeoCoding;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.datamodel.VectorDataNode;
import org.esa.snap.core.subset.PixelSubsetRegion;
import org.junit.Before;
import org.junit.Test;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LinearRing;

import java.awt.Color;
import java.io.IOException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Tests for class {@link ProductSubsetBuilder}.
 *
 * @author Ralf Quast
 * @version $Revision$ $Date$
 */
public class ProductSubsetBuilderTest {

    private Product product;
    private static final String INDEX_CODED_BAND_NAME = "indexCodedBand";
    private static final String COLORED_BAND_NAME = "coloredBand";
    private static final String INDEX_CODING_NAME = "indexCoding";
    private static final int PRODUCT_WIDTH = 11;
    private static final int PRODUCT_HEIGHT = 11;

    @Before
    public void setUp() throws Exception {

        product = new Product("p", "t", PRODUCT_WIDTH, PRODUCT_HEIGHT);
        TiePointGrid lat = new TiePointGrid("t1", 3, 3, 0, 0, 5, 5,
                                            new float[]{
                                                    2.0f, 2.0f, 2.0f,
                                                    1.0f, 1.0f, 1.0f,
                                                    0.0f, 0.0f, 0.0f
                                            });
        product.addTiePointGrid(lat);
        TiePointGrid lon = new TiePointGrid("t2", 3, 3, 0, 0, 5, 5,
                                            new float[]{
                                                    0.0f, 1.0f, 2.0f,
                                                    0.0f, 1.0f, 2.0f,
                                                    0.0f, 1.0f, 2.0f
                                            });
        product.addTiePointGrid(lon);
        product.setSceneGeoCoding(new TiePointGeoCoding(lat, lon));
        attachIndexCodedBand();
        attachColoredBand();
    }

    @Test
    public void testStxHandling() throws IOException {
        final Product product2 = ProductSubsetBuilder.createProductSubset(product, null, "subset", "");
        assertEquals(false, product2.getBand(INDEX_CODED_BAND_NAME).isStxSet());

        product.getBand(INDEX_CODED_BAND_NAME).getStx(true, ProgressMonitor.NULL);
        final Product product3 = ProductSubsetBuilder.createProductSubset(product, null, "subset", "");
        assertEquals(true, product3.getBand(INDEX_CODED_BAND_NAME).isStxSet());
    }

    @Test
    public void testPreserveImageInfo() throws IOException {
        final Product product2 = ProductSubsetBuilder.createProductSubset(product, null, "subset", "");
        final Band band = product2.getBand(INDEX_CODED_BAND_NAME);
        final Band band2 = product2.getBand(COLORED_BAND_NAME);
        assertNotNull(band);
        assertNotNull(band2);

        final ImageInfo imageInfo = band.getImageInfo();
        final ImageInfo imageInfo2 = band2.getImageInfo();
        assertNotNull(imageInfo);
        assertNotNull(imageInfo2);

        testPalette(imageInfo.getColorPaletteDef(), new Color[]{Color.red, Color.green});
        testPalette(imageInfo2.getColorPaletteDef(), new Color[]{Color.blue, Color.black});
    }

    @Test
    public void testPreserveImageInfoAndSubset() throws IOException {
        final ProductSubsetDef subsetDef = new ProductSubsetDef();
        subsetDef.setSubsetRegion(new PixelSubsetRegion(2, 2, 5, 5, 0));
        final Product product2 = ProductSubsetBuilder.createProductSubset(product, subsetDef, "subset", "");
        final Band band = product2.getBand(INDEX_CODED_BAND_NAME);
        final Band band2 = product2.getBand(COLORED_BAND_NAME);
        assertNotNull(band);
        assertNotNull(band2);

        final ImageInfo imageInfo = band.getImageInfo();
        final ImageInfo imageInfo2 = band2.getImageInfo();
        assertNotNull(imageInfo);
        assertNotNull(imageInfo2);

        testPalette(imageInfo.getColorPaletteDef(), new Color[]{Color.red, Color.green});
        testPalette(imageInfo2.getColorPaletteDef(), new Color[]{Color.blue, Color.black});
    }

    @Test
    @STTM("SNAP-4232")
    public void testVectorMasksArePreserved() throws IOException {
        VectorDataNode vectorDataNode = new VectorDataNode("detector_footprint-B04-09",
                                                            Placemark.createGeometryFeatureType());
        product.getVectorDataGroup().add(vectorDataNode);
        product.addMask("detector_footprint-B04-09", vectorDataNode, "test mask", Color.RED, 0.5);

        Product subset = ProductSubsetBuilder.createProductSubset(product, null, "subset", "");

        assertNotNull(subset.getMaskGroup().get("detector_footprint-B04-09"));
    }

    private void testPalette(ColorPaletteDef palette, Color[] colors) {
        assertEquals(colors.length, palette.getPoints().length);
        for (int i = 0; i < colors.length; i++) {
            assertEquals(colors[i], palette.getPointAt(i).getColor());
        }
    }

    @Test
    public void testSampleCodingPreservedInSubset() throws IOException {
        final ProductSubsetDef subsetDef = new ProductSubsetDef();
        subsetDef.setNodeNames(new String[]{INDEX_CODED_BAND_NAME});
        final Product subset = ProductSubsetBuilder.createProductSubset(product, subsetDef, "subset", "");
        assertTrue(subset.getBandGroup().contains(INDEX_CODED_BAND_NAME));
        assertFalse(subset.getBandGroup().contains(COLORED_BAND_NAME));
        assertTrue(subset.getIndexCodingGroup().contains(INDEX_CODING_NAME));
    }
    
    @Test
    public void testSampleCodingRemovedInSubset() throws IOException {
        final ProductSubsetDef subsetDef = new ProductSubsetDef();
        subsetDef.setNodeNames(new String[]{COLORED_BAND_NAME});
        final Product subset = ProductSubsetBuilder.createProductSubset(product, subsetDef, "subset", "");
        assertFalse(subset.getBandGroup().contains(INDEX_CODED_BAND_NAME));
        assertTrue(subset.getBandGroup().contains(COLORED_BAND_NAME));
        assertFalse(subset.getIndexCodingGroup().contains(INDEX_CODING_NAME));
    }

    @Test
    public void testCopyPlacemarkGroupsOnlyForRegionSubset() throws IOException {
        final PlacemarkDescriptor pinDescriptor = PinDescriptor.getInstance();
        final PlacemarkDescriptor gcpDescriptor = GcpDescriptor.getInstance();
        GeoCoding geoCoding = product.getSceneGeoCoding();
        final Placemark pin1 = Placemark.createPointPlacemark(pinDescriptor, "P1", "", "", new PixelPos(1.5, 1.5), null, geoCoding);
        final Placemark pin2 = Placemark.createPointPlacemark(pinDescriptor, "P2", "", "", new PixelPos(3.5, 3.5), null, geoCoding);
        final Placemark pin3 = Placemark.createPointPlacemark(pinDescriptor, "P3", "", "", new PixelPos(9.5, 9.5), null, geoCoding);
        final Placemark gcp1 = Placemark.createPointPlacemark(gcpDescriptor, "G1", "", "", new PixelPos(3, 3), null, geoCoding);
        final Placemark gcp2 = Placemark.createPointPlacemark(gcpDescriptor, "G2", "", "", new PixelPos(4.5, 4.5), null, geoCoding);
        final Placemark gcp3 = Placemark.createPointPlacemark(gcpDescriptor, "G3", "", "", new PixelPos(10.5, 10.5), null, geoCoding);

        product.getPinGroup().add(pin1);
        product.getPinGroup().add(pin2);
        product.getPinGroup().add(pin3);
        product.getGcpGroup().add(gcp1);
        product.getGcpGroup().add(gcp2);
        product.getGcpGroup().add(gcp3);

        assertEquals(3, product.getPinGroup().getNodeCount());
        assertEquals(3, product.getGcpGroup().getNodeCount());

        final ProductSubsetDef subsetDef = new ProductSubsetDef();
        subsetDef.setSubsetRegion(new PixelSubsetRegion(2, 2, 5, 5, 0));
        final Product product2 = ProductSubsetBuilder.createProductSubset(product, subsetDef, "subset", "");

        assertEquals("P2", product2.getPinGroup().get(0).getName());
        assertEquals("G2", product2.getGcpGroup().get(1).getName());
    }

    @Test
    public void testCopyPlacemarkGroupsOnlyForNullSubset() throws IOException {
        final PlacemarkDescriptor pinDescriptor = PinDescriptor.getInstance();
        final PlacemarkDescriptor gcpDescriptor = GcpDescriptor.getInstance();
        GeoCoding geoCoding = product.getSceneGeoCoding();
        final Placemark pin1 = Placemark.createPointPlacemark(pinDescriptor, "P1", "", "", new PixelPos(1.5, 1.5), null, geoCoding);
        final Placemark pin2 = Placemark.createPointPlacemark(pinDescriptor, "P2", "", "", new PixelPos(3.5, 3.5), null, geoCoding);
        final Placemark pin3 = Placemark.createPointPlacemark(pinDescriptor, "P3", "", "", new PixelPos(9.5, 9.5), null, geoCoding);
        final Placemark gcp1 = Placemark.createPointPlacemark(gcpDescriptor, "G1", "", "", new PixelPos(2.5, 2.5), null, geoCoding);
        final Placemark gcp2 = Placemark.createPointPlacemark(gcpDescriptor, "G2", "", "", new PixelPos(4.5, 4.5), null, geoCoding);
        final Placemark gcp3 = Placemark.createPointPlacemark(gcpDescriptor, "G3", "", "", new PixelPos(10.5, 10.5), null, geoCoding);

        product.getPinGroup().add(pin1);
        product.getPinGroup().add(pin2);
        product.getPinGroup().add(pin3);
        product.getGcpGroup().add(gcp1);
        product.getGcpGroup().add(gcp2);
        product.getGcpGroup().add(gcp3);

        assertEquals(3, product.getPinGroup().getNodeCount());
        assertEquals(3, product.getGcpGroup().getNodeCount());

        final ProductSubsetDef subsetDef = null;
        final Product product2 = ProductSubsetBuilder.createProductSubset(product, subsetDef, "subset", "");

        assertEquals(3, product2.getPinGroup().getNodeCount());
        assertEquals(3, product2.getGcpGroup().getNodeCount());

        assertEquals("P1", product2.getPinGroup().get(0).getName());
        assertEquals("P2", product2.getPinGroup().get(1).getName());
        assertEquals("P3", product2.getPinGroup().get(2).getName());
        assertEquals("G1", product2.getGcpGroup().get(0).getName());
        assertEquals("G2", product2.getGcpGroup().get(1).getName());
        assertEquals("G3", product2.getGcpGroup().get(2).getName());
    }

    @Test
    @STTM("SNAP-3683,SNAP-3684")
    public void testBandPropertiesArePreserved() throws IOException {
        final Band band = new Band("test_me", ProductData.TYPE_INT32, 2, 2);
        band.setSpectralBandIndex(2);
        band.setSpectralWavelength(3.f);
        band.setAngularValue(4.f);
        band.setAngularBandIndex(5);
        band.setSpectralBandwidth(6.f);
        band.setValidPixelExpression("schwafel");
        band.setNoDataValueUsed(true);
        band.setNoDataValue(7.f);
        band.setSolarFlux(8.f);
        product.addBand(band);

        final ProductSubsetDef subsetDef = null;
        final Product subset = ProductSubsetBuilder.createProductSubset(product, subsetDef, "subset", "");

        final Band subsetBand = subset.getBand("test_me");
        assertNotNull(subsetBand);
        assertEquals(2, subsetBand.getSpectralBandIndex());
        assertEquals(3.f, subsetBand.getSpectralWavelength(), 1e-8);
        assertEquals(4.f, subsetBand.getAngularValue(), 1e-8);
        assertEquals(5, subsetBand.getAngularBandIndex());
        assertEquals(6.f, subsetBand.getSpectralBandwidth(), 1e-8);
        assertEquals("schwafel", subsetBand.getValidPixelExpression());
        assertTrue(subsetBand.isNoDataValueUsed());
        assertTrue(subsetBand.isNoDataValueSet());
        assertEquals(7.f, subsetBand.getNoDataValue(), 1e-8);
        assertEquals(8.f, subsetBand.getSolarFlux(), 1e-8);

    }

    @Test
    @STTM("SNAP-369,SNAP-1608")
    public void testBandValuesArePreservedOnPolygonSubset() throws IOException {
        final Band band = new Band("test_me2", ProductData.TYPE_INT32, 10, 10);
        band.setData(new ProductData.Int(100));
        band.setNoDataValueUsed(true);
        band.setNoDataValue(-1.f);
        product.addBand(band);
        final ProductSubsetDef subsetDef = new ProductSubsetDef();
        final Coordinate[] productPolygonCoordinates = new Coordinate[]{
                new Coordinate(1.9, 1.9),
                new Coordinate(1.9, 7),
                new Coordinate(7.1, 2),
                new Coordinate(1.9, 1.9),
        };
        final GeometryFactory geometryFactory = new GeometryFactory();
        final org.locationtech.jts.geom.Polygon subsetPolygon = geometryFactory.createPolygon(geometryFactory.createLinearRing(productPolygonCoordinates), new LinearRing[0]);
        subsetDef.setSubsetPolygon(subsetPolygon);
        subsetDef.setSubsetRegion(new PixelSubsetRegion(0, 0, 10, 10, 0));
        final Product subsetByPolygon = ProductSubsetBuilder.createProductSubset(product, subsetDef, "subsetByPolygon", "");
        final Band subsetBand = subsetByPolygon.getBand("test_me2");
        assertNotNull(subsetBand);
        subsetBand.readRasterDataFully();
        assertEquals(-1, subsetBand.getPixelInt(1, 1)); // outside polygon
        assertEquals(0, subsetBand.getPixelInt(2, 2)); // edge of polygon
        assertEquals(0, subsetBand.getPixelInt(3, 3)); // inside polygon
    }

    @Test
    public void testSubsetOffsetOfNestedSubsetIsAbsolute() throws IOException {
        // subset_offset_x/y locate a subset in the original product (used e.g. to look up calibration and noise LUTs);
        // a subset of a subset must accumulate the offsets, not report the last region's offset only
        addAbstractedSubsetOffsets(product);

        final ProductSubsetDef first = new ProductSubsetDef();
        first.setRegion(2, 3, 8, 7);
        final Product subset1 = ProductSubsetBuilder.createProductSubset(product, first, "subset1", "");
        assertEquals(2, getOffset(subset1, "subset_offset_x"));
        assertEquals(3, getOffset(subset1, "subset_offset_y"));

        final ProductSubsetDef second = new ProductSubsetDef();
        second.setRegion(1, 2, 5, 4);
        final Product subset2 = ProductSubsetBuilder.createProductSubset(subset1, second, "subset2", "");
        assertEquals(3, getOffset(subset2, "subset_offset_x"));
        assertEquals(5, getOffset(subset2, "subset_offset_y"));
    }

    private static void addAbstractedSubsetOffsets(final Product product) {
        final org.esa.snap.core.datamodel.MetadataElement absRoot =
                new org.esa.snap.core.datamodel.MetadataElement("Abstracted_Metadata");
        for (String name : new String[]{"subset_offset_x", "subset_offset_y", "num_output_lines", "num_samples_per_line"}) {
            final org.esa.snap.core.datamodel.MetadataAttribute attribute = new org.esa.snap.core.datamodel.MetadataAttribute(
                    name, ProductData.createInstance(ProductData.TYPE_UINT32, 1), false);
            absRoot.addAttribute(attribute);
        }
        product.getMetadataRoot().addElement(absRoot);
    }

    private static long getOffset(final Product product, final String name) {
        return product.getMetadataRoot().getElement("Abstracted_Metadata").getAttribute(name).getData().getElemUInt();
    }

    private void attachIndexCodedBand() {
        final Band band = createDataBand(0, 1, INDEX_CODED_BAND_NAME);
        final IndexCoding indexCoding = new IndexCoding(INDEX_CODING_NAME);
        indexCoding.addIndex("i0", 0, "i0");
        indexCoding.addIndex("i1", 1, "i1");
        band.setSampleCoding(indexCoding);
        ColorPaletteDef.Point[] points = new ColorPaletteDef.Point[2];
        points[0] = new ColorPaletteDef.Point(0, Color.RED);
        points[1] = new ColorPaletteDef.Point(1, Color.GREEN);
        ColorPaletteDef colors = new ColorPaletteDef(points);
        band.setImageInfo(new ImageInfo(colors));
        product.getIndexCodingGroup().add(indexCoding);
        product.addBand(band);
    }

    private void attachColoredBand() {
        final Band band = createDataBand(0, 255, COLORED_BAND_NAME);
        ColorPaletteDef.Point[] points = new ColorPaletteDef.Point[2];
        points[0] = new ColorPaletteDef.Point(128, Color.BLUE);
        points[1] = new ColorPaletteDef.Point(255, Color.BLACK);
        ColorPaletteDef colors = new ColorPaletteDef(points);
        band.setImageInfo(new ImageInfo(colors));
        product.addBand(band);
    }

    private Band createDataBand(int min, int max, String bandName) {
        final Band band = new Band(bandName, ProductData.TYPE_INT8, PRODUCT_WIDTH, PRODUCT_HEIGHT);
        final byte[] array = new byte[PRODUCT_WIDTH * PRODUCT_HEIGHT];
        fillArray(array, max, min);
        band.setData(new ProductData.Byte(array));
        return band;
    }

    private void fillArray(byte[] array, int max, int min) {
        for (int i = 0; i < array.length; i++) {
            array[i] = (byte) (Math.random() > 0.5 ? max : min);
        }
    }

}
