/*
 * Copyright (C) 2016 by Array Systems Computing Inc. http://www.array.ca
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

import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Point;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductNodeGroup;
import org.esa.snap.core.datamodel.VectorDataNode;
import org.esa.snap.core.util.StringUtils;
import org.esa.snap.core.util.SystemUtils;
import org.geotools.feature.FeatureCollection;
import org.geotools.feature.FeatureIterator;
import org.geotools.feature.NameImpl;
import org.geotools.feature.simple.SimpleFeatureTypeBuilder;
import org.geotools.feature.type.AttributeDescriptorImpl;
import org.geotools.feature.type.AttributeTypeImpl;
import org.geotools.geometry.jts.ReferencedEnvelope;
import org.opengis.feature.simple.SimpleFeature;
import org.opengis.feature.simple.SimpleFeatureType;
import org.opengis.feature.type.AttributeDescriptor;
import org.opengis.geometry.BoundingBox;
import org.opengis.referencing.crs.CoordinateReferenceSystem;

import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/**
 * Created by luis on 03/05/2016.
 */
public class VectorUtils {

    public static AttributeDescriptorImpl createAttribute(final String name, final Class<?> binding) {
        final NameImpl newAttrName = new NameImpl(name);
        final AttributeTypeImpl newAttrType = new AttributeTypeImpl(newAttrName, binding, false, false, null, null, null);
        return new AttributeDescriptorImpl(newAttrType, newAttrName, 0, 1, true, " ");
    }

    public static SimpleFeatureType createFeatureType(final GeoCoding geoCoding, final String vectorNodeName,
                                               final List<AttributeDescriptor> attributeDescriptors) {

        final SimpleFeatureTypeBuilder ftb = new SimpleFeatureTypeBuilder();
        ftb.setName(vectorNodeName);
        ftb.add("geometry", Point.class, geoCoding.getImageCRS());
        ftb.setDefaultGeometry("geometry");
        ftb.addAll(attributeDescriptors);

        return ftb.buildFeatureType();
    }

    public static boolean hasFeatures(final VectorDataNode node) {

        final FeatureCollection<SimpleFeatureType, SimpleFeature> featureCollection = node.getFeatureCollection();
        return featureCollection != null && !featureCollection.isEmpty();
    }

    public static String[] getAttributesList(final Product[] products) {

        final ArrayList<String> attributeNames = new ArrayList<>();

        if (products != null && products.length > 0) {

            final ProductNodeGroup<VectorDataNode> vectorGroup = products[0].getVectorDataGroup();
            final int numNodes = vectorGroup.getNodeCount();
            for (int i = 0; i < numNodes; i++) {
                final VectorDataNode vectorDataNode = vectorGroup.get(i);
                if (hasFeatures(vectorDataNode)) {
                    final SimpleFeature simpleFeature = firstFeature(vectorDataNode);
                    final java.util.List<AttributeDescriptor> attributeDescriptors = simpleFeature.getFeatureType().getAttributeDescriptors();
                    for (AttributeDescriptor ad : attributeDescriptors) {
                        if (!attributeNames.contains(ad.getLocalName())) {
                            attributeNames.add(ad.getLocalName());
                        }
                    }
                }
            }
        }
        return attributeNames.toArray(new String[attributeNames.size()]);
    }

    public static VectorDataNode[] getPolygonsForOneRectangle(final Rectangle rectangle,
                                                              final GeoCoding geoCoding,
                                                              final VectorDataNode[] polygonVectorDataNodes) {

        final ArrayList<VectorDataNode> list = new ArrayList<>();
        final Envelope recEnv = new ReferencedEnvelope(rectangle, geoCoding.getImageCRS());

        for (VectorDataNode node : polygonVectorDataNodes) {
            try {
                final ReferencedEnvelope nodeEnv = node.getEnvelope().transform(geoCoding.getImageCRS(), true);
                if (recEnv.intersects(nodeEnv)) {
                    list.add(node);
                }
            } catch (Exception e) {
                // log error but continue
                SystemUtils.LOG.severe("Unable to transform vector coordinates: " + e.getMessage());
            }
        }

        VectorDataNode[] array = new VectorDataNode[list.size()];
        array = list.toArray(array);

        return array;
    }

    public static VectorDataNode[] getPolygonsForOneRectangle(final Rectangle rectangle,
                                                               final CoordinateReferenceSystem crs,
                                                               final VectorDataNode[] polygonVectorDataNodes) {

        final ArrayList<VectorDataNode> list = new ArrayList<>();
        final ReferencedEnvelope recEnv = new ReferencedEnvelope(rectangle, crs);

        for (VectorDataNode node : polygonVectorDataNodes) {
            final ReferencedEnvelope nodeEnv = node.getEnvelope();
            if (nodeEnv == null) {
                continue;
            }
            try {
                // the node's envelope in the rectangle's CRS (this used to intersect the rectangle with itself)
                final BoundingBox nodeBounds = nodeEnv.toBounds(recEnv.getCoordinateReferenceSystem());
                if (((Envelope) recEnv).intersects(new ReferencedEnvelope(nodeBounds))) {
                    list.add(node);
                }
            } catch (Exception e) {
                SystemUtils.LOG.warning("getPolygonsForOneRectangle: cannot transform " + node.getName() + ": " + e.getMessage());
            }
        }

        return list.toArray(new VectorDataNode[list.size()]);
    }

    /**
     * @return the first feature of the node (the feature iterator is closed)
     * @throws IllegalArgumentException if the node holds no feature
     */
    static SimpleFeature firstFeature(final VectorDataNode node) {
        final FeatureCollection<SimpleFeatureType, SimpleFeature> featureCollection = node.getFeatureCollection();
        if (featureCollection != null) {
            try (FeatureIterator<SimpleFeature> it = featureCollection.features()) {
                if (it.hasNext()) {
                    return it.next();
                }
            }
        }
        throw new IllegalArgumentException("Vector data " + node.getName() + " has no features");
    }

    public static Double getAttribDoubleValue(final VectorDataNode node, final String attribName) {
        final SimpleFeature simpleFeature = firstFeature(node);
        String valStr = String.valueOf(simpleFeature.getAttribute(attribName)).trim();
        try {
            return Double.parseDouble(valStr);
        } catch (NumberFormatException ignored) {
        }
        return Double.NaN;
    }

    /**
     * The value of an attribute as a class label. Integer values (also when stored as a floating-point number such as
     * 3.0) are labels of their own; other numbers are binned to multiples of 10 in [0, 200]. Numbers are padded the
     * same way in both cases, so 3, 3.0 and "3" give the same label.
     */
    public static String getAttribStringValue(final VectorDataNode node, final String attribName) {
        final SimpleFeature simpleFeature = firstFeature(node);
        return toClassLabel(String.valueOf(simpleFeature.getAttribute(attribName)).trim());
    }

    static String toClassLabel(final String value) {
        if (StringUtils.isIntegerString(value)) {
            return StringUtils.padNum(Integer.parseInt(value), 5, ' ');
        }
        if (StringUtils.isNumeric(value, Double.class)) {
            final double d = Double.parseDouble(value);
            if (d == Math.rint(d) && Math.abs(d) < Integer.MAX_VALUE) {
                return StringUtils.padNum((int) d, 5, ' ');  // 1.0, 2.0, 3.0 used to all become "00000"
            }
            return StringUtils.padNum((int) quantize(d, 0, 200, 10), 5, ' ');
        }
        return value;
    }

    public static double quantize(double val, double min, double max, double stepSize) {
        double quantizedVal = val;
        if (quantizedVal < min) {
            quantizedVal = min;
        } else if (quantizedVal > max) {
            quantizedVal = max;
        } else {
            quantizedVal = ((double) Math.round(val / stepSize)) * stepSize;
        }
        return quantizedVal;
    }
}
