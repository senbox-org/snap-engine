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

package org.esa.snap.core.dataop.resamp;

final class BiCubicInterpolationResampling implements Resampling {

    private final static float[][] invA = {
            {1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
            {0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
            {-3, 3, 0, 0, -2, -1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
            {2, -2, 0, 0, 1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
            {0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0},
            {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0},
            {0, 0, 0, 0, 0, 0, 0, 0, -3, 3, 0, 0, -2, -1, 0, 0},
            {0, 0, 0, 0, 0, 0, 0, 0, 2, -2, 0, 0, 1, 1, 0, 0},
            {-3, 0, 3, 0, 0, 0, 0, 0, -2, 0, -1, 0, 0, 0, 0, 0},
            {0, 0, 0, 0, -3, 0, 3, 0, 0, 0, 0, 0, -2, 0, -1, 0},
            {9, -9, -9, 9, 6, 3, -6, -3, 6, -6, 3, -3, 4, 2, 2, 1},
            {-6, 6, 6, -6, -3, -3, 3, 3, -4, 4, -2, 2, -2, -2, -1, -1},
            {2, 0, -2, 0, 0, 0, 0, 0, 1, 0, 1, 0, 0, 0, 0, 0},
            {0, 0, 0, 0, 2, 0, -2, 0, 0, 0, 0, 0, 1, 0, 1, 0},
            {-6, 6, 6, -6, -4, -2, 4, 2, -3, 3, -3, 3, -2, -1, -2, -1},
            {4, -4, -4, 4, 2, 2, -2, -2, 2, -2, 2, -2, 1, 1, 1, 1}};

    public String getName() {
        return "BICUBIC_INTERPOLATION";
    }

    public final Index createIndex() {
        return new Index(2, 1);
    }

    public final void computeIndex(final double x,
                                   final double y,
                                   final int width,
                                   final int height,
                                   final Index index) {
        index.x = x;
        index.y = y;
        index.width = width;
        index.height = height;

        final int i0 = (int) Math.floor(x);
        final int j0 = (int) Math.floor(y);

        final double di = x - (i0 + 0.5);
        final double dj = y - (j0 + 0.5);

        index.i0 = i0;
        index.j0 = j0;

        final int iMax = width - 1;
        final int jMax = height - 1;

        if (di >= 0) {
            final int i1 = i0 + 1;
            index.i[0] = (i0 < 0) ? 0 : (i0 > iMax) ? iMax : i0;
            index.i[1] = (i1 < 0) ? 0 : (i1 > iMax) ? iMax : i1;
            index.ki[0] = di;
        } else {
            final int i1 = i0 - 1;
            index.i[0] = (i1 < 0) ? 0 : (i1 > iMax) ? iMax : i1;
            index.i[1] = (i0 < 0) ? 0 : (i0 > iMax) ? iMax : i0;
            index.ki[0] = di + 1;
        }

        if (dj >= 0) {
            final int j1 = j0 + 1;
            index.j[0] = (j0 < 0) ? 0 : (j0 > jMax) ? jMax : j0;
            index.j[1] = (j1 < 0) ? 0 : (j1 > jMax) ? jMax : j1;
            index.kj[0] = dj;
        } else {
            final int j1 = j0 - 1;
            index.j[0] = (j1 < 0) ? 0 : (j1 > jMax) ? jMax : j1;
            index.j[1] = (j0 < 0) ? 0 : (j0 > jMax) ? jMax : j0;
            index.kj[0] = dj + 1;
        }
    }

    public final double resample(final Raster raster,
                                 final Index index) throws Exception {

        final int[] x = index.sampleX(4);
        final int[] y = index.sampleY(4);
        final double[][] samples = index.samples(4);

        for (int i = 0; i < 4; i++) {
            x[i] = (int) Index.crop(index.i[0] - 1 + i, index.width - 1);
            y[i] = (int) Index.crop(index.j[0] - 1 + i, index.height - 1);
        }
        if (!raster.getSamples(x, y, samples)) {
            if (Double.isNaN(samples[1][1])) {
                return samples[1][1];
            }
            replaceNaNWithMean(samples);
        }

        // the four grid points of a rectangular grid cell are numbered as the following:
        // p1    p2
        //
        // p3    p4
        //
        // w[0..15] = [f(p1..p4), fy(p1..p4), fx(p1..p4), fxy(p1..p4)]: function values, 1st order derivatives
        // in y and x direction and the cross derivatives; w[16..31] = the bicubic coefficients
        final double[] w = index.work(32);

        w[0] = samples[1][1];
        w[1] = samples[1][2];
        w[2] = samples[2][1];
        w[3] = samples[2][2];

        w[4] = (samples[1][2] - samples[1][0]) / 2.0;
        w[5] = (samples[1][3] - samples[1][1]) / 2.0;
        w[6] = (samples[2][2] - samples[2][0]) / 2.0;
        w[7] = (samples[2][3] - samples[2][1]) / 2.0;

        w[8] = (samples[2][1] - samples[0][1]) / 2.0;
        w[9] = (samples[2][2] - samples[0][2]) / 2.0;
        w[10] = (samples[3][1] - samples[1][1]) / 2.0;
        w[11] = (samples[3][2] - samples[1][2]) / 2.0;

        w[12] = (samples[2][2] - samples[2][0] - samples[0][2] + samples[0][0]) / 4.0;
        w[13] = (samples[2][3] - samples[2][1] - samples[0][3] + samples[0][1]) / 4.0;
        w[14] = (samples[3][2] - samples[3][0] - samples[1][2] + samples[1][0]) / 4.0;
        w[15] = (samples[3][3] - samples[3][1] - samples[1][3] + samples[1][1]) / 4.0;

        return bcuint(w, index.ki[0], index.kj[0]);
    }

    private static double bcuint(final double[] w, final double t, final double u) {

        bcucof(w);

        // alpha = [a00 a10 a20 a30 a01 a11 a21 a31 a02 a12 a22 a32 a03 a13 a23 a33] = w[16..31],
        // with a[i][j] = w[16 + 4 * j + i]
        double ansy = 0.0f;
        for (int i = 3; i >= 0; i--) {
            ansy = t * ansy + ((w[28 + i] * u + w[24 + i]) * u + w[20 + i]) * u + w[16 + i];
        }

        return ansy;
    }

    private static void bcucof(final double[] w) {

        // x = [f(0,0) f(1,0) f(0,1) f(1,1) fx(0,0) fx(1,0) fx(0,1) fx(1,1) fy(0,0) fy(1,0) fy(0,1) fy(1,1) fxy(0,0) fxy(1,0) fxy(0,1) fxy(1,1)]
        // alpha = [a00 a10 a20 a30 a01 a11 a21 a31 a02 a12 a22 a32 a03 a13 a23 a33]
        // alpha = invA*x, x = w[0..15], alpha = w[16..31]
        for (int i = 0; i < 16; i++) {
            double xx = 0.0;
            for (int k = 0; k < 16; k++) {
                xx += invA[i][k] * w[k];
            }
            w[16 + i] = xx;
        }
    }

    public static void replaceNaNWithMean(final double[][] samples) {
        double mean = 0.0;
        int k = 0;
        int jmax = samples[0].length;
        for (double[] sample : samples) {
            for (int j = 0; j < jmax; j++) {
                if (!Double.isNaN(sample[j])) {
                    mean += sample[j];
                    ++k;
                }
            }
        }
        mean /= k;
        for (double[] sample : samples) {
            for (int j = 0; j < jmax; j++) {
                if (Double.isNaN(sample[j])) {
                    sample[j] = mean;
                }
            }
        }
    }

    @Override
    public String toString() {
        return "BiCubic interpolation resampling";
    }
}
