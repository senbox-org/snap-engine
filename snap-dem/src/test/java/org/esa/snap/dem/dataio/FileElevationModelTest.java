/*
 * Copyright (C) 2026 by Array Systems Computing Inc. http://www.array.ca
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
package org.esa.snap.dem.dataio;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.dataop.resamp.ResamplingFactory;
import org.esa.snap.core.image.ImageManager;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.junit.Test;

import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Regression test for https://forum.step.esa.int/t/external-dem-is-sampled-half-a-pixel-off/46042
 * <p>
 * FileElevationModel.getElevation() obtains a pixel position via GeoCoding.getPixelPos(), which
 * already follows SNAP's pixel-center convention (integer coordinate == pixel corner,
 * +0.5 == pixel center). It must therefore be indexed with Resampling.computeIndex(), the same way
 * every other reader of a getPixelPos() result does (e.g. CDEMElevationModel). Calling
 * computeCornerBasedIndex() instead adds an extra, unwanted 0.5 pixel shift to the south-east.
 */
public class FileElevationModelTest {

    private static final double PIXEL_SIZE_DEG = 1.0;
    private static final double EASTING = 10.0;
    private static final double NORTHING = 50.0;
    private static final int RASTER_SIZE = 5;

    @Test
    @STTM("SNAP-4264")
    public void getElevationSamplesThePixelAtTheExactGeoPosition() throws Exception {
        final File demFile = File.createTempFile("FileElevationModelTest", ".tif");
        demFile.deleteOnExit();
        try {
            writeSyntheticDem(demFile);

            final FileElevationModel dem = new FileElevationModel(demFile,
                    ResamplingFactory.NEAREST_NEIGHBOUR_NAME, 0.0);
            // isolate the pixel-index logic from the (unrelated) EGM96 geoid correction
            dem.applyEarthGravitionalModel(false);
            try {
                // Exact center of pixel (col=3, row=2): lon = 13.0, lat = 48.0 (see writeSyntheticDem)
                final double elevation = dem.getElevation(new GeoPos(48.0, 13.0));

                assertEquals(valueAt(2, 3), elevation, 1.0e-9);
            } finally {
                dem.dispose();
            }
        } finally {
            demFile.delete();
        }
    }

    @Test
    @STTM("SNAP-4391")
    public void samplesEqualToTheNoDataValueBecomeNaN() throws Exception {
        final File demFile = File.createTempFile("FileElevationModelTest", ".tif");
        demFile.deleteOnExit();
        try {
            writeSyntheticDem(demFile);
            final FileElevationModel dem = new FileElevationModel(demFile,
                    ResamplingFactory.NEAREST_NEIGHBOUR_NAME, valueAt(2, 3));
            dem.applyEarthGravitionalModel(false);
            try {
                final double[][] samples = new double[2][2];
                assertFalse(dem.getSamples(new int[]{2, 3}, new int[]{1, 2}, samples));
                assertEquals(valueAt(1, 2), samples[0][0], 0.0);
                assertEquals(valueAt(1, 3), samples[0][1], 0.0);
                assertEquals(valueAt(2, 2), samples[1][0], 0.0);
                assertTrue(Double.isNaN(samples[1][1]));
                assertTrue(Double.isNaN(dem.getSample(3, 2)));
                assertTrue(dem.getSamples(new int[]{0, 1}, new int[]{0, 1}, samples));
            } finally {
                dem.dispose();
            }
        } finally {
            demFile.delete();
        }
    }

    @Test
    public void pixelWidthOfGlobalDemIsNotFoldedToOnePixel() throws Exception {
        // 360 x 4 one-degree pixels covering -180..180: a single UL-UR difference (359 deg) folded by
        // "360 - d" would report 1 deg for the whole raster.
        assertPixelWidth(360, -179.5, 359.0);
    }

    @Test
    public void pixelWidthOfAntimeridianCrossingDemIsItsRealSpan() throws Exception {
        // 20 one-degree pixels from 170E to 170W
        assertPixelWidth(20, 170.5, 19.0);
    }

    @Test
    public void lonSpanHandlesGeoCodingsThatWrapLongitudes() {
        // tie-point / pixel geocodings report longitudes in [-180, 180]: an antimeridian-crossing
        // raster from 170E to 171W has UL 170, mid -180 (= 180), UR -171. |UL - UR| would give 341.
        assertEquals(19.0, FileElevationModel.lonSpan(170.0, -180.0, -171.0), 1.0e-9);
        // global raster: UL -180, mid 0, UR 179
        assertEquals(359.0, FileElevationModel.lonSpan(-180.0, 0.0, 179.0), 1.0e-9);
        // ordinary raster
        assertEquals(2.5, FileElevationModel.lonSpan(10.0, 11.25, 12.5), 1.0e-9);
    }

    @Test
    public void pixelWidthInMetersIsTheMeridionalDistance() throws Exception {
        // Terrain Flattening sizes its (degree-spaced, both axes) grid oversampling on this value,
        // so it must not shrink with cos(lat)
        final File demFile = File.createTempFile("FileElevationModelTest", ".tif");
        demFile.deleteOnExit();
        try {
            writeSyntheticDem(demFile); // 1 deg pixels around 48N
            final FileElevationModel dem = new FileElevationModel(demFile,
                    ResamplingFactory.NEAREST_NEIGHBOUR_NAME, 0.0, false);
            try {
                final double expected = dem.getPixelWidthInDegrees() * Math.PI / 180.0
                        * org.esa.snap.engine_utilities.eo.Constants.semiMinorAxis;
                assertEquals(expected, dem.getPixelWidthInMeters(), 1.0e-6);
            } finally {
                dem.dispose();
            }
        } finally {
            demFile.delete();
        }
    }

    private static void assertPixelWidth(final int width, final double easting, final double expectedSpan) throws Exception {
        final File demFile = File.createTempFile("FileElevationModelTest", ".tif");
        demFile.deleteOnExit();
        try {
            final int height = 4;
            final Product product = new Product("synthetic-dem", "GeoTIFF", width, height);
            final Band band = product.addBand("elevation", ProductData.TYPE_FLOAT32);
            band.setDataElems(new float[width * height]);
            ImageManager.getInstance().getSourceImage(band, 0);
            product.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, width, height,
                    easting, NORTHING, PIXEL_SIZE_DEG, PIXEL_SIZE_DEG));
            ProductIO.writeProduct(product, demFile, "GeoTIFF", false);

            // applyEGM = false: the geoid is never loaded, so this also runs offline
            final FileElevationModel dem = new FileElevationModel(demFile,
                    ResamplingFactory.NEAREST_NEIGHBOUR_NAME, 0.0, false);
            try {
                assertEquals(expectedSpan, dem.getTileWidthInDegrees(), 1.0e-6);
                assertEquals(PIXEL_SIZE_DEG, dem.getPixelWidthInDegrees(), 1.0e-6);
            } finally {
                dem.dispose();
            }
        } finally {
            demFile.delete();
        }
    }

    private static double valueAt(final int row, final int col) {
        return row * 10.0 + col;
    }

    private static void writeSyntheticDem(final File file) throws Exception {
        final Product product = new Product("synthetic-dem", "GeoTIFF", RASTER_SIZE, RASTER_SIZE);
        final Band band = product.addBand("elevation", ProductData.TYPE_FLOAT32);
        final float[] data = new float[RASTER_SIZE * RASTER_SIZE];
        for (int row = 0; row < RASTER_SIZE; row++) {
            for (int col = 0; col < RASTER_SIZE; col++) {
                data[row * RASTER_SIZE + col] = (float) valueAt(row, col);
            }
        }
        band.setDataElems(data);
        ImageManager.getInstance().getSourceImage(band, 0);

        // referencePixelX = referencePixelY = 0.5: the center of pixel (0,0) is placed at (EASTING, NORTHING).
        product.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84,
                RASTER_SIZE, RASTER_SIZE, EASTING, NORTHING, PIXEL_SIZE_DEG, PIXEL_SIZE_DEG));

        ProductIO.writeProduct(product, file, "GeoTIFF", false);
    }
}
