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
package org.esa.snap.core.dataop.resamp;

import com.bc.ceres.annotation.STTM;
import org.apache.commons.math3.util.FastMath;
import org.junit.Test;

import java.lang.management.ManagementFactory;
import java.util.Random;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * resample() keeps its scratch arrays in the per-caller {@link Resampling.Index} instead of allocating
 * them per call. The results must be bit-identical to the former allocating implementations (copied
 * below as the reference), including the paths where the raster reports invalid samples, rasters that
 * leave some sample slots unwritten, and an index reused across positions and rasters.
 */
public class ResamplingScratchReuseTest {

    private static final Resampling[] METHODS = {
            Resampling.NEAREST_NEIGHBOUR, Resampling.BILINEAR_INTERPOLATION, Resampling.CUBIC_CONVOLUTION,
            Resampling.BICUBIC_INTERPOLATION, Resampling.BISINC_5_POINT_INTERPOLATION,
            Resampling.BISINC_11_POINT_INTERPOLATION, Resampling.BISINC_21_POINT_INTERPOLATION
    };

    @Test
    @STTM("SNAP-4395")
    public void reusedIndexGivesBitIdenticalResultsToLegacyImplementation() throws Exception {
        final Random random = new Random(42);
        final RandomRaster valid = new RandomRaster(37, 29, 0.0, false, 1);
        final RandomRaster withNaN = new RandomRaster(37, 29, 0.15, false, 2);
        final RandomRaster partial = new RandomRaster(37, 29, 0.15, true, 3);
        final RandomRaster[] rasters = {valid, withNaN, partial};
        for (Resampling resampling : METHODS) {
            final Resampling.Index reused = resampling.createIndex();
            for (int k = 0; k < 20000; k++) {
                final RandomRaster raster = rasters[random.nextInt(rasters.length)];
                // also outside the raster, to exercise the clamping
                final double x = -3 + random.nextDouble() * (raster.getWidth() + 6);
                final double y = -3 + random.nextDouble() * (raster.getHeight() + 6);
                resampling.computeIndex(x, y, raster.getWidth(), raster.getHeight(), reused);
                final double actual = resampling.resample(raster, reused);

                final Resampling.Index fresh = resampling.createIndex();
                resampling.computeIndex(x, y, raster.getWidth(), raster.getHeight(), fresh);
                final double expected = legacyResample(resampling, raster, fresh);

                assertEquals(resampling.getName() + " at " + x + "," + y,
                             Double.doubleToRawLongBits(expected), Double.doubleToRawLongBits(actual));
            }
        }
    }

    @Test
    @STTM("SNAP-4395")
    public void indexReusedAcrossMethodsStillWorks() throws Exception {
        // the Index javadoc allows recomputing an index for another resampling method; scratch buffers
        // must adapt to the other kernel size
        final RandomRaster raster = new RandomRaster(40, 40, 0.1, false, 7);
        final Resampling.Index big = Resampling.BISINC_21_POINT_INTERPOLATION.createIndex();
        for (Resampling resampling : new Resampling[]{Resampling.BISINC_21_POINT_INTERPOLATION,
                Resampling.BILINEAR_INTERPOLATION, Resampling.NEAREST_NEIGHBOUR, Resampling.BISINC_5_POINT_INTERPOLATION,
                Resampling.BISINC_21_POINT_INTERPOLATION}) {
            for (int k = 0; k < 200; k++) {
                final double x = 0.3 + k * 0.17, y = 39.1 - k * 0.13;
                resampling.computeIndex(x, y, 40, 40, big);
                final double actual = resampling.resample(raster, big);
                final Resampling.Index fresh = resampling.createIndex();
                resampling.computeIndex(x, y, 40, 40, fresh);
                assertEquals(Double.doubleToRawLongBits(legacyResample(resampling, raster, fresh)),
                             Double.doubleToRawLongBits(actual));
            }
        }
    }

    @Test
    @STTM("SNAP-4395")
    public void resampleDoesNotAllocateOnceWarm() throws Exception {
        final com.sun.management.ThreadMXBean bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        final RandomRaster raster = new RandomRaster(64, 64, 0.0, false, 9);
        // BiSinc is left out: its FastMath.sin/cos argument reduction allocates a small CodyWaite object per call
        // unless C2 escape-analyses it, which depends on what else the JVM has compiled (it does in the benchmark)
        for (Resampling resampling : new Resampling[]{Resampling.NEAREST_NEIGHBOUR, Resampling.BILINEAR_INTERPOLATION,
                Resampling.CUBIC_CONVOLUTION, Resampling.BICUBIC_INTERPOLATION}) {
            final Resampling.Index index = resampling.createIndex();
            double sink = 0;
            for (int k = 0; k < 50; k++) {      // first call allocates the scratch buffers
                resampling.computeIndex(5.5 + k * 0.3, 7.5, 64, 64, index);
                sink += resampling.resample(raster, index);
            }
            final int n = 10000;
            final long before = bean.getCurrentThreadAllocatedBytes();
            for (int k = 0; k < n; k++) {
                resampling.computeIndex(5.5 + (k % 50), 7.5 + (k % 41), 64, 64, index);
                sink += resampling.resample(raster, index);
            }
            final long allocated = bean.getCurrentThreadAllocatedBytes() - before;
            // the former code allocated >= 48 bytes per call (two int[] and a double[][]); allow some noise
            assertTrue(resampling.getName() + " allocated " + allocated + " bytes for " + n + " calls (sink " + sink + ")",
                       allocated < 8L * n);
        }
    }

    /** A raster with random values, optional NaNs (reported via the return value) and optionally unwritten slots. */
    private static final class RandomRaster implements Resampling.Raster {
        private final int w, h;
        private final double[] data;
        private final boolean skipNaNSlots;

        RandomRaster(int w, int h, double nanFraction, boolean skipNaNSlots, long seed) {
            this.w = w;
            this.h = h;
            this.skipNaNSlots = skipNaNSlots;
            final Random r = new Random(seed);
            data = new double[w * h];
            for (int i = 0; i < data.length; i++) {
                data[i] = r.nextDouble() < nanFraction ? Double.NaN : r.nextGaussian() * 300 + 500;
            }
        }

        @Override
        public int getWidth() {
            return w;
        }

        @Override
        public int getHeight() {
            return h;
        }

        @Override
        public boolean getSamples(int[] x, int[] y, double[][] samples) {
            boolean allValid = true;
            for (int i = 0; i < y.length; i++) {
                for (int j = 0; j < x.length; j++) {
                    final double v = data[y[i] * w + x[j]];
                    if (Double.isNaN(v)) {
                        allValid = false;
                        if (skipNaNSlots) {
                            continue;       // leave the slot as the caller handed it in
                        }
                    }
                    samples[i][j] = v;
                }
            }
            return allValid;
        }
    }

    // ---- the former, allocating implementations of resample(), kept verbatim as the reference ----

    private static double legacyResample(Resampling resampling, Resampling.Raster raster, Resampling.Index index) throws Exception {
        if (resampling instanceof NearestNeighbourResampling) {
            return legacyNearest(raster, index);
        } else if (resampling instanceof BilinearInterpolationResampling) {
            return legacyBilinear(raster, index);
        } else if (resampling instanceof CubicConvolutionResampling) {
            return legacyCubicConvolution(raster, index);
        } else if (resampling instanceof BiCubicInterpolationResampling) {
            return legacyBiCubic(raster, index);
        } else if (resampling instanceof BiSincInterpolationResampling) {
            return legacyBiSinc(resampling.getKernelSize(), raster, index);
        }
        throw new IllegalArgumentException(resampling.getName());
    }

    private static double legacyNearest(Resampling.Raster raster, Resampling.Index index) throws Exception {
        final int[] x = {(int) index.i0};
        final int[] y = {(int) index.j0};
        final double[][] samples = new double[1][1];
        raster.getSamples(x, y, samples);
        return samples[0][0];
    }

    private static double legacyBilinear(Resampling.Raster raster, Resampling.Index index) throws Exception {
        final int[] x = new int[]{(int) index.i[0], (int) index.i[1]};
        final int[] y = new int[]{(int) index.j[0], (int) index.j[1]};
        final double[][] samples = new double[2][2];
        if (!raster.getSamples(x, y, samples)) {
            return samples[0][0];
        }
        final double ki = index.ki[0];
        final double kj = index.kj[0];
        return samples[0][0] * (1f - ki) * (1f - kj) +
                samples[0][1] * ki * (1f - kj) +
                samples[1][0] * (1f - ki) * kj +
                samples[1][1] * ki * kj;
    }

    private static double legacyCubicConvolution(Resampling.Raster raster, Resampling.Index index) throws Exception {
        final int[] x = new int[4];
        final int[] y = new int[4];
        final double[][] samples = new double[4][4];
        for (int i = 0; i < 4; i++) {
            x[i] = (int) index.i[i];
            y[i] = (int) index.j[i];
        }
        if (!raster.getSamples(x, y, samples)) {
            if (Double.isNaN(samples[1][1])) {
                return samples[1][1];
            }
            double mean = 0.0;
            int k = 0;
            for (int i = 0; i < 4; i++) {
                for (int j = 0; j < 4; j++) {
                    if (!Double.isNaN(samples[i][j])) {
                        mean += samples[i][j];
                        k++;
                    }
                }
            }
            mean /= k;
            for (int i = 0; i < 4; i++) {
                for (int j = 0; j < 4; j++) {
                    if (Double.isNaN(samples[i][j])) {
                        samples[i][j] = mean;
                    }
                }
            }
        }
        final double muX = index.ki[0];
        final double muY = index.kj[0];
        final double muX2 = muX * muX;
        final double muX3 = muX2 * muX;
        final double c0 = 0.5 * (-muX + 2 * muX2 - muX3);
        final double c1 = 0.5 * (2 - 5 * muX2 + 3 * muX3);
        final double c2 = 0.5 * (muX + 4 * muX2 - 3 * muX3);
        final double c3 = 0.5 * (-muX2 + muX3);
        final double sum = c0 + c1 + c2 + c3;
        final double tmpV0 = (c0 * samples[0][0] + c1 * samples[0][1] + c2 * samples[0][2] + c3 * samples[0][3]) / sum;
        final double tmpV1 = (c0 * samples[1][0] + c1 * samples[1][1] + c2 * samples[1][2] + c3 * samples[1][3]) / sum;
        final double tmpV2 = (c0 * samples[2][0] + c1 * samples[2][1] + c2 * samples[2][2] + c3 * samples[2][3]) / sum;
        final double tmpV3 = (c0 * samples[3][0] + c1 * samples[3][1] + c2 * samples[3][2] + c3 * samples[3][3]) / sum;
        final double t = muY, t2 = muY * muY, t3 = muY * muY * muY;
        final double d0 = 0.5 * (-t + 2 * t2 - t3);
        final double d1 = 0.5 * (2 - 5 * t2 + 3 * t3);
        final double d2 = 0.5 * (t + 4 * t2 - 3 * t3);
        final double d3 = 0.5 * (-t2 + t3);
        final double dsum = d0 + d1 + d2 + d3;
        return (d0 * tmpV0 + d1 * tmpV1 + d2 * tmpV2 + d3 * tmpV3) / dsum;
    }

    private static final float[][] invA = {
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

    private static double legacyBiCubic(Resampling.Raster raster, Resampling.Index index) throws Exception {
        final int[] x = new int[4];
        final int[] y = new int[4];
        final double[][] samples = new double[4][4];
        for (int i = 0; i < 4; i++) {
            x[i] = (int) Resampling.Index.crop(index.i[0] - 1 + i, index.width - 1);
            y[i] = (int) Resampling.Index.crop(index.j[0] - 1 + i, index.height - 1);
        }
        if (!raster.getSamples(x, y, samples)) {
            if (Double.isNaN(samples[1][1])) {
                return samples[1][1];
            }
            BiCubicInterpolationResampling.replaceNaNWithMean(samples);
        }
        final double[] z = new double[4];
        final double[] z1 = new double[4];
        final double[] z2 = new double[4];
        final double[] z12 = new double[4];
        z[0] = samples[1][1];
        z[1] = samples[1][2];
        z[2] = samples[2][1];
        z[3] = samples[2][2];
        z1[0] = (samples[1][2] - samples[1][0]) / 2.0;
        z1[1] = (samples[1][3] - samples[1][1]) / 2.0;
        z1[2] = (samples[2][2] - samples[2][0]) / 2.0;
        z1[3] = (samples[2][3] - samples[2][1]) / 2.0;
        z2[0] = (samples[2][1] - samples[0][1]) / 2.0;
        z2[1] = (samples[2][2] - samples[0][2]) / 2.0;
        z2[2] = (samples[3][1] - samples[1][1]) / 2.0;
        z2[3] = (samples[3][2] - samples[1][2]) / 2.0;
        z12[0] = (samples[2][2] - samples[2][0] - samples[0][2] + samples[0][0]) / 4.0;
        z12[1] = (samples[2][3] - samples[2][1] - samples[0][3] + samples[0][1]) / 4.0;
        z12[2] = (samples[3][2] - samples[3][0] - samples[1][2] + samples[1][0]) / 4.0;
        z12[3] = (samples[3][3] - samples[3][1] - samples[1][3] + samples[1][1]) / 4.0;

        final double t = index.ki[0], u = index.kj[0];
        final double[][] a = new double[4][4];
        final double[] xx16 = new double[16];
        for (int i = 0; i < 4; i++) {
            xx16[i] = z[i];
            xx16[i + 4] = z1[i];
            xx16[i + 8] = z2[i];
            xx16[i + 12] = z12[i];
        }
        final double[] cl = new double[16];
        for (int i = 0; i < 16; i++) {
            double xx = 0.0;
            for (int k = 0; k < 16; k++) {
                xx += invA[i][k] * xx16[k];
            }
            cl[i] = xx;
        }
        int l = 0;
        for (int i = 0; i < 4; i++) {
            for (int j = 0; j < 4; j++) {
                a[j][i] = cl[l++];
            }
        }
        double ansy = 0.0f;
        for (int i = 3; i >= 0; i--) {
            ansy = t * ansy + ((a[i][3] * u + a[i][2]) * u + a[i][1]) * u + a[i][0];
        }
        return ansy;
    }

    private static double legacyBiSinc(int kernelSize, Resampling.Raster raster, Resampling.Index index) throws Exception {
        final double PI = Math.PI;
        final int size = kernelSize;
        final int halfSize = kernelSize / 2;
        final int nhalfSize = -halfSize;
        final double kernelSizefract = 2.0 * Math.PI / (kernelSize - 1);

        final int[] x = new int[size];
        final int[] y = new int[size];
        final double[][] samples = new double[size][size];
        final double[] winX = new double[size];

        final double cx = index.ki[0] + halfSize;
        double sumX = 0.0, xx, xxPI;
        for (int n = 0; n < size; n++) {
            x[n] = (int) index.i[n];
            y[n] = (int) index.j[n];
            xx = cx - n;
            xxPI = xx * PI;
            winX[n] = xx >= nhalfSize && xx <= halfSize ?
                    xx == 0 ? 1.0 : FastMath.sin(xxPI) / (xxPI) *
                            (0.5 * (1.0 + FastMath.cos(kernelSizefract * xx))) : 0.0;
            sumX += winX[n];
        }
        if (!raster.getSamples(x, y, samples)) {
            if (Double.isNaN(samples[halfSize][halfSize])) {
                return samples[halfSize][halfSize];
            }
            BiCubicInterpolationResampling.replaceNaNWithMean(samples);
        }
        final double cy = index.kj[0] + halfSize;
        double sumY = 0, winY;
        double v = 0.0;
        for (int j = 0; j < size; j++) {
            xx = cy - j;
            xxPI = xx * PI;
            winY = xx >= nhalfSize && xx <= halfSize ?
                    xx == 0 ? 1.0 : FastMath.sin(xxPI) / (xxPI) *
                            (0.5 * (1.0 + FastMath.cos(kernelSizefract * xx))) : 0.0;
            sumY += winY;
            for (int i = 0; i < size; i++) {
                v += samples[j][i] * winX[i] * winY;
            }
        }
        v /= sumX * sumY;
        return v;
    }
}
