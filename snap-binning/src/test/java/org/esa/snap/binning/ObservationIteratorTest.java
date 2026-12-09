/*
 * Copyright (C) 2013 Brockmann Consult GmbH (info@brockmann-consult.de)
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

package org.esa.snap.binning;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.binning.support.BinningContextImpl;
import org.esa.snap.binning.support.SEAGrid;
import org.esa.snap.binning.support.VariableContextImpl;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.Product;
import com.bc.ceres.test.LongTestRunner;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.opengis.referencing.FactoryException;
import org.opengis.referencing.operation.TransformException;

import javax.media.jai.PlanarImage;
import java.awt.Point;
import java.awt.image.BufferedImage;
import java.awt.image.ColorModel;
import java.awt.image.DataBuffer;
import java.awt.image.Raster;
import java.awt.image.WritableRaster;
import java.util.NoSuchElementException;

import static java.lang.Double.NaN;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;


/**
 * @author Marco Peters
 */
@RunWith(LongTestRunner.class)
public class ObservationIteratorTest {

    @Test
    public void testIteration() throws Exception {

        int width = 18;
        int height = 36;
        PlanarImage[] sourceImages = createSourceImages(width, height);
        CrsGeoCoding gc = new CrsGeoCoding(DefaultGeographicCRS.WGS84, width, height, -180, 90, 10.0, 10.0);
        Product product = new Product("name", "desc", width, height);
        product.setSceneGeoCoding(gc);

        BinningContext binningContext = createBinningContext();
        ObservationIterator iterator = ObservationIterator.create(sourceImages, null, product, new float[]{0.5f}, sourceImages[0].getBounds(), binningContext);

        assertTrue(iterator.hasNext());
        Observation observation = iterator.next();
        assertNotNull(observation);
        assertEquals(1, observation.size());
    }

    @Test
    public void testValuesOfIteratedSamples() throws Exception {

        int width = 12;
        int height = 10;
        PlanarImage[] sourceImages = createSourceImages(width, height);
        CrsGeoCoding gc = new CrsGeoCoding(DefaultGeographicCRS.WGS84, width, height, -180, 90, 10.0, 10.0);
        Product product = new Product("name", "desc", width, height);
        product.setSceneGeoCoding(gc);

        BinningContext binningContext = createBinningContext();
        ObservationIterator iterator = ObservationIterator.create(sourceImages, null, product, new float[]{0.5f}, sourceImages[0].getBounds(), binningContext);

        assertTrue(iterator.hasNext());
        Observation observation = iterator.next();
        assertNotNull(observation);
        assertEquals(1, observation.get(0), 1.0e-6);
        observation = iterate(iterator, 16);
        assertEquals(17, observation.get(0), 1.0e-6);
        observation = iterate(iterator, 45);
        assertEquals(62, observation.get(0), 1.0e-6);
        observation = iterate(iterator, 57);
        assertEquals(119, observation.get(0), 1.0e-6);
        observation = iterator.next();
        assertEquals(120, observation.get(0), 1.0e-6);
        assertFalse(iterator.hasNext());

        try {
            iterator.next();
            fail("NoSuchElementException expected");
        } catch (NoSuchElementException expected) {

        }
    }

    @Test
    public void testIterationWithMask() throws Exception {

        int width = 12;
        int height = 10;
        int size = width * height;
        PlanarImage[] sourceImages = createSourceImages(width, height);

        WritableRaster maskTile = Raster.createBandedRaster(DataBuffer.TYPE_BYTE, width, height, 1, new Point(0, 0));
        int[] maskData = new int[size];
        for (int i = 0; i < maskData.length; i++) {
            maskData[i] = i % 2;
        }
        maskTile.setPixels(0, 0, width, height, maskData);
        CrsGeoCoding gc = new CrsGeoCoding(DefaultGeographicCRS.WGS84, width, height, -180, 90, 10.0, 10.0);
        Product product = new Product("name", "desc", width, height);
        product.setSceneGeoCoding(gc);
        ColorModel cm = PlanarImage.getDefaultColorModel(maskTile.getDataBuffer().getDataType(), 1);
        BufferedImage bufferedImage = new BufferedImage(cm, maskTile, false, null);
        PlanarImage maskImage = PlanarImage.wrapRenderedImage(bufferedImage);

        BinningContext binningContext = createBinningContext();
        ObservationIterator iterator = ObservationIterator.create(sourceImages, maskImage, product, new float[]{0.5f},
                                                                  sourceImages[0].getBounds(),
                                                                  binningContext);

        assertTrue(iterator.hasNext());
        Observation observation = iterator.next();
        assertNotNull(observation);
        assertEquals(2, observation.get(0), 1.0e-6);
        observation = iterate(iterator, 16);
        assertEquals(34, observation.get(0), 1.0e-6);

        observation = iterate(iterator, 43);
        assertEquals(120, observation.get(0), 1.0e-6);

        assertFalse(iterator.hasNext());

        try {
            iterator.next();
            fail("NoSuchElementException expected");
        } catch (NoSuchElementException expected) {
        }
    }

    @Test
    @STTM("SNAP-4401")
    public void testSuperSampling() throws Exception {

        int width = 2;
        int height = 3;
        PlanarImage[] sourceImages = createSourceImages(width, height);
        CrsGeoCoding gc = new CrsGeoCoding(DefaultGeographicCRS.WGS84, width, height, -180, 90, 10.0, 10.0);
        Product product = new Product("name", "desc", width, height);
        product.setSceneGeoCoding(gc);

        BinningContext binningContext = createBinningContext();
        ObservationIterator iterator = ObservationIterator.create(sourceImages, null, product, new float[]{0.25f, 0.75f},
                                                                  sourceImages[0].getBounds(),
                                                                  binningContext);

        Observation observation = iterate(iterator, 16);
        assertEquals(5, observation.get(0), 1.0e-6);
        observation = iterator.next();
        assertEquals(6, observation.get(0), 1.0e-6);
        observation = iterator.next();
        assertEquals(6, observation.get(0), 1.0e-6);
        observation = iterator.next();
        assertEquals(6, observation.get(0), 1.0e-6);
        observation = iterator.next();
        assertEquals(6, observation.get(0), 1.0e-6);

        try {
            iterate(iterator, 3);
            fail("NoSuchElementException expected");
        } catch (NoSuchElementException expected) {
        }
    }

    @Test
    @STTM("SNAP-4401")
    public void testAcceptGeoPos() throws FactoryException, TransformException {
        final int width = 16;
        final int height = 34;
        final PlanarImage[] sourceImages = createSourceImages(width, height);
        final CrsGeoCoding gc = new CrsGeoCoding(DefaultGeographicCRS.WGS84, width, height, -180, 90, 10.0, 10.0);
        final Product product = new Product("name", "dont_care", width, height);
        product.setSceneGeoCoding(gc);
        final BinningContext binningContext = createBinningContext();
        final ObservationIterator iterator = ObservationIterator.create(sourceImages, null, product, new float[]{0.5f}, sourceImages[0].getBounds(), binningContext);

        assertFalse(iterator.acceptGeoPos(new GeoPos(NaN, NaN)));
        assertTrue(iterator.acceptGeoPos(new GeoPos(-23.8, 55.1)));
    }

    private static BinningContext createBinningContext() {
        VariableContextImpl variableContext = new VariableContextImpl();
        PlanetaryGrid planetaryGrid = new SEAGrid(6);
        BinManager binManager = new BinManager(variableContext);
        return new BinningContextImpl(planetaryGrid, binManager, CompositingType.BINNING, 1, -1, null, null);
    }

    private static PlanarImage[] createSourceImages(int width, int height) {
        WritableRaster sourceTile = Raster.createBandedRaster(DataBuffer.TYPE_INT, width, height, 1, new Point(0, 0));
        int[] sourceData = new int[width * height];
        for (int i = 0; i < sourceData.length; i++) {
            sourceData[i] = i + 1;
        }
        sourceTile.setPixels(0, 0, width, height, sourceData);
        ColorModel cm = PlanarImage.getDefaultColorModel(sourceTile.getDataBuffer().getDataType(), 1);
        BufferedImage bufferedImage = new BufferedImage(cm, sourceTile, false, null);
        return new PlanarImage[]{PlanarImage.wrapRenderedImage(bufferedImage)};
    }

    private static Observation iterate(ObservationIterator iterator, int steps) {
        Observation last = null;
        for (int i = 0; i < steps; i++) {
            last = iterator.next();
        }
        return last;
    }

}
