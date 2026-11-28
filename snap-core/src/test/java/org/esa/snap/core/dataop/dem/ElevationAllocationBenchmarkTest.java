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
package org.esa.snap.core.dataop.dem;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.junit.Assume;
import org.junit.Test;

import java.lang.management.ManagementFactory;
import java.util.Locale;

/**
 * Allocation and timing benchmark of the per-pixel resampling and DEM lookup hot paths
 * ({@link Resampling#resample} with a reused index, as RangeDopplerGeocodingOp calls it, and
 * {@link BaseElevationModel#getElevation}). Prints bytes allocated per million calls, measured
 * with {@code com.sun.management.ThreadMXBean#getCurrentThreadAllocatedBytes}.
 * <p>
 * Skipped unless run with {@code -Dsnap.benchmark=true}, e.g.
 * {@code mvn -o test -pl snap-core -Dtest=ElevationAllocationBenchmarkTest -Dsnap.benchmark=true}
 */
public class ElevationAllocationBenchmarkTest {

    private static final int CALLS = 1_000_000;

    @Test
    @STTM("SNAP-4395")
    public void benchmarkResampleAndGetElevation() throws Exception {
        Assume.assumeTrue(Boolean.getBoolean("snap.benchmark"));
        final Resampling[] methods = {
                Resampling.NEAREST_NEIGHBOUR, Resampling.BILINEAR_INTERPOLATION, Resampling.CUBIC_CONVOLUTION,
                Resampling.BICUBIC_INTERPOLATION, Resampling.BISINC_5_POINT_INTERPOLATION
        };
        for (Resampling resampling : methods) {
            final BaseElevationModelTimingTest.InMemoryModel model = new BaseElevationModelTimingTest.InMemoryModel(resampling);
            try {
                final Resampling.Index index = resampling.createIndex();
                final int w = model.getWidth(), h = model.getHeight();
                final Measured resample = measure(() -> {
                    double sink = 0;
                    for (int k = 0; k < CALLS; k++) {
                        resampling.computeIndex(3.3 + (k % 500), 4.7 + ((k >> 9) % 500), w, h, index);
                        sink += resampling.resample(model, index);
                    }
                    return sink;
                });
                final GeoPos geoPos = new GeoPos();
                final Measured getElevation = measure(() -> {
                    double sink = 0;
                    for (int k = 0; k < CALLS; k++) {
                        geoPos.lat = 1.9 - (k % 1000) * 0.0017;
                        geoPos.lon = 0.05 + ((k >> 10) % 1000) * 0.0017;
                        sink += model.getElevation(geoPos);
                    }
                    return sink;
                });
                System.out.printf(Locale.ROOT, "%-32s resample: %,12d B/1M calls %6.1f ns/call | getElevation: %,12d B/1M calls %6.1f ns/call%n",
                                  resampling.getName() + "(" + resampling.getKernelSize() + ")",
                                  resample.bytes, resample.ns, getElevation.bytes, getElevation.ns);
            } finally {
                model.dispose();
            }
        }
    }

    interface Body {
        double run() throws Exception;
    }

    static final class Measured {
        final long bytes;
        final double ns;

        Measured(long bytes, double ns) {
            this.bytes = bytes;
            this.ns = ns;
        }
    }

    /** Runs the body 5 times to warm up, then reports the minimum bytes and time of 5 measured runs. */
    static Measured measure(Body body) throws Exception {
        final com.sun.management.ThreadMXBean bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        double sink = 0;
        for (int i = 0; i < 5; i++) {
            sink += body.run();
        }
        long bytes = Long.MAX_VALUE;
        double ns = Double.MAX_VALUE;
        for (int i = 0; i < 5; i++) {
            final long b0 = bean.getCurrentThreadAllocatedBytes();
            final long t0 = System.nanoTime();
            sink += body.run();
            final long t1 = System.nanoTime();
            final long b1 = bean.getCurrentThreadAllocatedBytes();
            bytes = Math.min(bytes, b1 - b0);
            ns = Math.min(ns, (t1 - t0) / (double) CALLS);
        }
        if (sink == 42.4242) {
            System.out.print("");
        }
        return new Measured(bytes, ns);
    }
}
