package org.esa.snap.engine_utilities.util;

import org.esa.snap.core.datamodel.VectorDataNode;
import org.geotools.feature.DefaultFeatureCollection;
import org.geotools.feature.simple.SimpleFeatureBuilder;
import org.geotools.feature.simple.SimpleFeatureTypeBuilder;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.junit.Test;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Point;
import org.opengis.feature.simple.SimpleFeatureType;

import static org.junit.Assert.*;

public class VectorUtilsTest {

    @Test
    public void testClassLabels() {
        // class codes stored as doubles used to collapse into one label "00000"
        assertNotEquals(VectorUtils.toClassLabel("1.0"), VectorUtils.toClassLabel("2.0"));
        assertNotEquals(VectorUtils.toClassLabel("2.0"), VectorUtils.toClassLabel("3.0"));
        // 3, 3.0 give the same label
        assertEquals(VectorUtils.toClassLabel("3"), VectorUtils.toClassLabel("3.0"));
        // values above 200 that are integers stay distinct
        assertNotEquals(VectorUtils.toClassLabel("250"), VectorUtils.toClassLabel("300.0"));
        // fractional values are still binned to 10s, and the bin label equals the integer label
        assertEquals(VectorUtils.toClassLabel("10"), VectorUtils.toClassLabel("12.3"));
        assertEquals("forest", VectorUtils.toClassLabel("forest"));
    }

    private static VectorDataNode node(final String name, final Object labelValue) {
        final SimpleFeatureTypeBuilder tb = new SimpleFeatureTypeBuilder();
        tb.setName(name);
        tb.setCRS(DefaultGeographicCRS.WGS84);
        tb.add("geometry", Point.class);
        tb.add("label", labelValue == null ? String.class : labelValue.getClass());
        final SimpleFeatureType type = tb.buildFeatureType();
        final DefaultFeatureCollection collection = new DefaultFeatureCollection(name, type);
        if (labelValue != null) {
            final SimpleFeatureBuilder fb = new SimpleFeatureBuilder(type);
            fb.add(new GeometryFactory().createPoint(new Coordinate(1, 2)));
            fb.add(labelValue);
            collection.add(fb.buildFeature("f1"));
        }
        return new VectorDataNode(name, collection);
    }

    @Test
    public void testAttributeValues() {
        assertEquals(VectorUtils.toClassLabel("2"), VectorUtils.getAttribStringValue(node("a", 2.0), "label"));
        assertEquals(2.0, VectorUtils.getAttribDoubleValue(node("b", 2.0), "label"), 0);
        assertTrue(Double.isNaN(VectorUtils.getAttribDoubleValue(node("c", "x"), "label")));
        try {
            VectorUtils.getAttribStringValue(node("empty", null), "label");
            fail("an empty vector must be reported");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("empty"));
        }
    }
}
