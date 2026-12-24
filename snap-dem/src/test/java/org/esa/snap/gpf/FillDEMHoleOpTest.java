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
package org.esa.snap.gpf;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.dem.gpf.FillDEMHoleOp;
import org.junit.Test;

import java.awt.Dimension;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

public class FillDEMHoleOpTest {

    @Test
    @STTM("SNAP-4411")
    public void fillsInteriorAndRightBottomEdgeHoles() throws Exception {
        final int w = 20, h = 16;
        final Product src = createProduct(w, h, ProductData.TYPE_FLOAT32, (x, y) -> 10.0f * x + 20.0f * y + 5.0f);
        src.setPreferredTileSize(new Dimension(12, 10)); // forces clipped right/bottom edge tiles
        final float[] elems = (float[]) src.getBandAt(0).getData().getElems();
        // Interior hole at (5, 5), right-edge hole at (19, 8), bottom-edge hole at (10, 15)
        elems[5 * w + 5] = -9999.0f;
        elems[8 * w + 19] = -9999.0f;
        elems[15 * w + 10] = -9999.0f;

        final FillDEMHoleOp op = new FillDEMHoleOp();
        op.setSourceProduct(src);
        op.setParameter("NoDataValue", -9999.0);
        final Product target = op.getTargetProduct();
        try {
            final float[] out = new float[w * h];
            target.getBandAt(0).readPixels(0, 0, w, h, out, ProgressMonitor.NULL);

            // Linear plane => exact recovery at interior, right edge (vertical interp), bottom edge (horiz interp)
            assertEquals(10.0f * 5 + 20.0f * 5 + 5.0f, out[5 * w + 5], 1e-4f);
            assertEquals(10.0f * 19 + 20.0f * 8 + 5.0f, out[8 * w + 19], 1e-4f);
            assertEquals(10.0f * 10 + 20.0f * 15 + 5.0f, out[15 * w + 10], 1e-4f);
        } finally {
            op.dispose();
            src.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void fillsNaNNoDataHoles() throws Exception {
        final int w = 9, h = 9;
        final Product src = createProduct(w, h, ProductData.TYPE_FLOAT32, (x, y) -> 100.0f + 2.0f * x);
        final float[] elems = (float[]) src.getBandAt(0).getData().getElems();
        elems[4 * w + 4] = Float.NaN;

        final FillDEMHoleOp op = new FillDEMHoleOp();
        op.setSourceProduct(src);
        op.setParameter("NoDataValue", Double.NaN);
        final Product target = op.getTargetProduct();
        try {
            final float[] out = new float[w * h];
            target.getBandAt(0).readPixels(0, 0, w, h, out, ProgressMonitor.NULL);
            assertFalse("NaN hole must be filled", Float.isNaN(out[4 * w + 4]));
            assertEquals(108.0f, out[4 * w + 4], 1e-4f);
        } finally {
            op.dispose();
            src.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void preservesValidZeroInterpolatedValueWhenNoDataIsZero() throws Exception {
        final int w = 7, h = 7;
        // Horizontal values go from -30 to +30 with 0 at x=3; vertical is constant +50
        final Product src = createProduct(w, h, ProductData.TYPE_FLOAT32, (x, y) -> (x - 3) * 10.0f);
        final float[] elems = (float[]) src.getBandAt(0).getData().getElems();
        // Make column x=3 all holes (value 0.0), except put valid +50 at (3, 0) and -50 at (3, 6) so both vHoriz=0 and vVert=0!
        elems[0 * w + 3] = 50.0f;
        elems[6 * w + 3] = -50.0f;
        // At (3, 3): vHoriz = 0.0 (between -10 and +10), vVert = 0.0 (between +50 and -50).
        // Put +20 at (3, 2) and +20 at (3, 4) so vVert = 20 while vHoriz = 0 -> average MUST be 10.0 (not 20.0!)
        elems[2 * w + 3] = 20.0f;
        elems[4 * w + 3] = 20.0f;

        final FillDEMHoleOp op = new FillDEMHoleOp();
        op.setSourceProduct(src);
        op.setParameter("NoDataValue", 0.0);
        final Product target = op.getTargetProduct();
        try {
            final float[] out = new float[w * h];
            target.getBandAt(0).readPixels(0, 0, w, h, out, ProgressMonitor.NULL);
            // If valid vHoriz=0.0 were falsely discarded as NoData, out would be 20.0 instead of (0+20)/2 = 10.0
            assertEquals(10.0f, out[3 * w + 3], 1e-4f);
        } finally {
            op.dispose();
            src.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void roundsIntegerBandsInsteadOfTruncating() throws Exception {
        final int w = 5, h = 5;
        final Product src = new Product("intDem", "test", w, h);
        final Band band = src.addBand("elevation", ProductData.TYPE_INT16);
        final short[] data = new short[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                data[y * w + x] = 10;
            }
        }
        // Surround (2, 2) with 10, 11, 11, 11 -> average 10.75 -> should round to 11, not truncate to 10
        data[2 * w + 1] = 10;
        data[2 * w + 3] = 11;
        data[1 * w + 2] = 11;
        data[3 * w + 2] = 11;
        data[2 * w + 2] = -32768;
        band.setData(ProductData.createInstance(data));

        final FillDEMHoleOp op = new FillDEMHoleOp();
        op.setSourceProduct(src);
        op.setParameter("NoDataValue", -32768.0);
        final Product target = op.getTargetProduct();
        try {
            final int[] out = new int[w * h];
            target.getBandAt(0).readPixels(0, 0, w, h, out, ProgressMonitor.NULL);
            assertEquals(11, out[2 * w + 2]);
        } finally {
            op.dispose();
            src.dispose();
        }
    }

    private static float[] run(final Product src, final Double noData) throws Exception {
        final FillDEMHoleOp op = new FillDEMHoleOp();
        op.setSourceProduct(src);
        if (noData != null) {
            op.setParameter("NoDataValue", noData);
        }
        final int w = src.getSceneRasterWidth(), h = src.getSceneRasterHeight();
        try {
            return op.getTargetProduct().getBandAt(0).readPixels(0, 0, w, h, new float[w * h], ProgressMonitor.NULL);
        } finally {
            op.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void holeTooLargeToFillKeepsItsValue() throws Exception {
        final int w = 400, h = 400;
        for (Double noData : new Double[]{null, -9999.0}) {   // null: the default, 0
            final Product src = createProduct(w, h, ProductData.TYPE_FLOAT32,
                    (x, y) -> x >= 20 && x < 380 && y >= 20 && y < 380 ? Float.NaN : 100f);
            final float[] out = run(src, noData);
            assertEquals("a void must not become a height", Float.NaN, out[200 * w + 200], 0f);
            assertEquals(100f, out[0], 0f);
            src.dispose();
        }
        final Product all = createProduct(30, 30, ProductData.TYPE_FLOAT32, (x, y) -> Float.NaN);
        for (float v : run(all, null)) {
            assertEquals(Float.NaN, v, 0f);
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void resultDoesNotDependOnTheTileSize() throws Exception {
        final int w = 330, h = 330;
        float[] expected = null;
        for (int tileSize : new int[]{330, 100, 32}) {
            final Product src = createProduct(w, h, ProductData.TYPE_FLOAT32,
                    (x, y) -> Math.hypot(x - 160, y - 170) < 100 ? -9999f : 100f + (x * 7 + y * 13) % 50);
            src.setPreferredTileSize(new Dimension(tileSize, tileSize));
            final float[] out = run(src, -9999.0);
            if (expected == null) {
                expected = out;
            } else {
                org.junit.Assert.assertArrayEquals("tiles of " + tileSize, expected, out, 0f);
            }
            src.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void noDataValueWithoutAnExactFloatIsRecognized() throws Exception {
        final Product src = createProduct(9, 9, ProductData.TYPE_FLOAT32, (x, y) -> x == 4 && y == 4 ? -9999.9f : 100f);
        assertEquals(100f, run(src, -9999.9)[4 * 9 + 4], 0f);
        src.dispose();
    }

    private interface PixelFn {
        float eval(int x, int y);
    }

    private static Product createProduct(int w, int h, int dataType, PixelFn fn) {
        final Product p = new Product("dem", "test", w, h);
        final Band b = p.addBand("elevation", dataType);
        final float[] data = new float[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                data[y * w + x] = fn.eval(x, y);
            }
        }
        b.setData(ProductData.createInstance(data));
        return p;
    }
}
