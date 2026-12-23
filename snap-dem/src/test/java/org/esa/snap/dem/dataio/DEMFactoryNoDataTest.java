/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.dem.ElevationModel;
import org.esa.snap.core.dataop.dem.ElevationModelDescriptor;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.engine_utilities.gpf.TileGeoreferencing;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.junit.Assume;
import org.junit.Test;

import java.awt.Rectangle;
import java.util.function.ToDoubleFunction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * DEMFactory.fillElevationData and getLocalDEM compare elevations with the no-data value as primitives now
 * (formerly {@code Double alt; alt.equals(demNoDataValue)}). The comparison must keep the
 * {@link Double#equals} semantics: bitwise, so a NaN no-data value matches NaN elevations and 0.0 does not
 * match -0.0.
 */
public class DEMFactoryNoDataTest {

    private static final int W = 6, H = 5;

    @Test
    @STTM("SNAP-4395")
    public void nanNoDataValueMatchesNaNElevations() throws Exception {
        final ElevationModel dem = new FunctionDem(g -> Double.NaN);
        assertFalse("all pixels are no-data", fill(dem, Double.NaN, true, new float[W * H]));
        assertFalse("all pixels are no-data", localDEM(dem, Double.NaN, true, new double[H + 2][W + 2]));
    }

    @Test
    @STTM("SNAP-4395")
    public void nanElevationsDoNotMatchANumericNoDataValue() throws Exception {
        final ElevationModel dem = new FunctionDem(g -> Double.NaN);
        assertTrue(fill(dem, -32768.0, true, new float[W * H]));
        assertTrue(localDEM(dem, -32768.0, true, new double[H + 2][W + 2]));
    }

    @Test
    @STTM("SNAP-4395")
    public void negativeZeroIsNotTheNoDataValueZero() throws Exception {
        final ElevationModel minusZero = new FunctionDem(g -> -0.0);
        assertTrue(fill(minusZero, 0.0, true, new float[W * H]));
        assertTrue(localDEM(minusZero, 0.0, true, new double[H + 2][W + 2]));

        final ElevationModel zero = new FunctionDem(g -> 0.0);
        assertFalse(fill(zero, 0.0, true, new float[W * H]));
        assertFalse(localDEM(zero, 0.0, true, new double[H + 2][W + 2]));
    }

    @Test
    @STTM("SNAP-4395")
    public void noDataPixelsAreReplacedByTheGeoidUnlessNoDataAtSea() throws Exception {
        final GeoidModel egm96;
        try {
            egm96 = EarthGravitationalModel96.instance();
        } catch (Exception e) {
            Assume.assumeNoException("EGM96 grid not available", e);
            return;
        }
        final double noData = -32768.0;
        // west half land, east half sea
        final ElevationModel dem = new FunctionDem(g -> g.lon < 10.03 ? 100.0 + g.lat : noData);

        final float[] filled = new float[W * H];
        assertTrue(fill(dem, noData, false, filled));
        final double[][] local = new double[H + 2][W + 2];
        assertTrue(localDEM(dem, noData, false, local));
        final float[] filledAtSea = new float[W * H];
        assertTrue(fill(dem, noData, true, filledAtSea));

        final TileGeoreferencing geoRef = geoRef();
        final GeoPos g = new GeoPos();
        int seaPixels = 0;
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                geoRef.getGeoPos(x, y, g);
                final double expected = g.lon < 10.03 ? 100.0 + g.lat : egm96.getEGM(g.lat, g.lon, new double[4][4]);
                seaPixels += g.lon < 10.03 ? 0 : 1;
                assertEquals((float) expected, filled[y * W + x], 0f);
                assertEquals((float) (g.lon < 10.03 ? expected : noData), filledAtSea[y * W + x], 0f);
            }
        }
        assertTrue(seaPixels > 0 && seaPixels < W * H);
        // the tile starts at (1, 1) and localDEM has a one pixel border, so localDEM[y][x] is pixel (x, y)
        for (int yy = 0; yy < H; yy++) {
            for (int xx = 0; xx < W; xx++) {
                geoRef.getGeoPos(xx, yy, g);
                final double expected = g.lon < 10.03 ? 100.0 + g.lat : egm96.getEGM(g.lat, g.lon, new double[4][4]);
                assertEquals(Double.doubleToLongBits(expected), Double.doubleToLongBits(local[yy][xx]));
            }
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void unreadableDemIsAnErrorNotNoData() {
        final ElevationModel dem = new FunctionDem(g -> {
            throw new java.io.UncheckedIOException(new java.io.IOException("disk gone"));
        });
        for (org.junit.function.ThrowingRunnable read : new org.junit.function.ThrowingRunnable[]{
                () -> fill(dem, 0.0, true, new float[W * H]),
                () -> localDEM(dem, 0.0, true, new double[H + 2][W + 2])}) {
            final Exception e = org.junit.Assert.assertThrows(java.io.IOException.class, read);
            assertTrue(e.getMessage(), e.getMessage().contains("disk gone"));
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void cancellationIsPassedOn() {
        final ElevationModel dem = new FunctionDem(g -> {
            throw new java.util.concurrent.CancellationException("stop");
        });
        org.junit.Assert.assertThrows(java.util.concurrent.CancellationException.class,
                                      () -> fill(dem, 0.0, true, new float[W * H]));
        org.junit.Assert.assertThrows(java.util.concurrent.CancellationException.class,
                                      () -> localDEM(dem, 0.0, true, new double[H + 2][W + 2]));
    }

    private static Product product() {
        final Product product = new Product("p", "t", W + 4, H + 4);
        try {
            product.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, W + 4, H + 4, 10.0, 50.0, 0.01, 0.01));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return product;
    }

    private static TileGeoreferencing geoRef() {
        return new TileGeoreferencing(product(), 0, 0, W + 2, H + 2);
    }

    private static boolean fill(ElevationModel dem, double noData, boolean noDataAtSea, float[] target) throws Exception {
        return DEMFactory.fillElevationData(dem, noData, geoRef(), new Rectangle(0, 0, W, H),
                                            ProductData.createInstance(target), noDataAtSea, ProgressMonitor.NULL);
    }

    private static boolean localDEM(ElevationModel dem, double noData, boolean noDataAtSea, double[][] local) throws Exception {
        // tile (1, 1, W - 2, H - 2) plus its one pixel border = pixels 0 .. W-1, 0 .. H-1
        return DEMFactory.getLocalDEM(dem, noData, "BILINEAR_INTERPOLATION", geoRef(), 1, 1, W - 2, H - 2,
                                      product(), noDataAtSea, local, ProgressMonitor.NULL);
    }

    private static final class FunctionDem implements ElevationModel {
        private final ToDoubleFunction<GeoPos> f;

        FunctionDem(ToDoubleFunction<GeoPos> f) {
            this.f = f;
        }

        @Override
        public ElevationModelDescriptor getDescriptor() {
            return null;
        }

        @Override
        public double getElevation(GeoPos geoPos) {
            return f.applyAsDouble(geoPos);
        }

        @Override
        public PixelPos getIndex(GeoPos geoPos) {
            return null;
        }

        @Override
        public GeoPos getGeoPos(PixelPos pixelPos) {
            return null;
        }

        @Override
        public double getSample(double x, double y) {
            return 0;
        }

        @Override
        public boolean getSamples(int[] x, int[] y, double[][] samples) {
            return false;
        }

        @Override
        public Resampling getResampling() {
            return Resampling.BILINEAR_INTERPOLATION;
        }

        @Override
        public void dispose() {
        }
    }
}
