/*
 * Copyright (C) 2014 by Array Systems Computing Inc. http://www.array.ca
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

import org.esa.snap.engine_utilities.util.Maths;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

/**
 * MathUtils Tester.
 *
 * @author lveci
 */
public class TestMathUtils {

    // Math.sin/cos may differ by 1 ulp between platforms and JIT tiers, so compare with a tolerance
    private static final double EPS = 1e-12;

    @Test
    public void testHanning() {
        int windowLength = 5;
        double w0 = Maths.hanning(-2.0, windowLength);
        double w1 = Maths.hanning(-1.0, windowLength);
        double w2 = Maths.hanning(0.0, windowLength);
        double w3 = Maths.hanning(1.0, windowLength);
        double w4 = Maths.hanning(2.0, windowLength);
        assertEquals(0.2500000000000001, w0, EPS);
        assertEquals(0.75, w1, EPS);
        assertEquals(1.0, w2, EPS);
        assertEquals(0.75, w3, EPS);
        assertEquals(0.2500000000000001, w4, EPS);
    }

    @Test
    public void testInterpolationSinc() {

        double y0 = (-2.0 - 0.3) * (-2.0 - 0.3);
        double y1 = (-1.0 - 0.3) * (-1.0 - 0.3);
        double y2 = (0.0 - 0.3) * (0.0 - 0.3);
        double y3 = (1.0 - 0.3) * (1.0 - 0.3);
        double y4 = (2.0 - 0.3) * (2.0 - 0.3);
        double mu = 0.3;
        double y = Maths.interpolationSinc(y0, y1, y2, y3, y4, mu);

        double yExpected = -0.06751353045007909;
        assertEquals(yExpected, y, EPS);
    }

    @Test
    public void testLagrangeWeightsInsideAndOutside() {
        // whole-second orbit epochs: the extrapolation branch used to turn them into equal fractions -> NaN weights
        final double[] pos = {10.0, 20.0, 30.0, 40.0};
        final double[] val = {1.0, 4.0, 9.0, 16.0};  // (x/10)^2: exactly representable by a cubic
        for (double x : new double[]{25.0, 45.0, 5.0}) {
            final double[] w = Maths.lagrangeWeight(pos, x);
            double v = 0;
            for (int i = 0; i < pos.length; i++) {
                v += w[i] * val[i];
            }
            assertEquals("at " + x, (x / 10) * (x / 10), v, 1e-9);
        }
    }

    @Test
    public void testLagrangeEightOrder() {
        final double[] samples = new double[9];
        for (int i = 0; i < 9; i++) {
            samples[i] = 2 * i + 1;
        }
        assertEquals(8.0, Maths.lagrangeEightOrderInterpolation(samples, 3.5), 1e-9);
        assertEquals(7.0, Maths.lagrangeEightOrderInterpolation(samples, 3.0), 0);
        try {
            Maths.lagrangeEightOrderInterpolation(new double[10], 1.5);
            org.junit.Assert.fail("must reject 10 samples (it threw ArrayIndexOutOfBounds; fewer gave garbage)");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }
}
