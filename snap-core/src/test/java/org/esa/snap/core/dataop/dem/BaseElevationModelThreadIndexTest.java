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
import org.junit.Test;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * BaseElevationModel.getElevation reuses one resampling index per thread instead of creating one per call.
 * The results must be bit-identical to a fresh index per call, also when many threads share the model.
 */
public class BaseElevationModelThreadIndexTest {

    private static final Resampling[] METHODS = {
            Resampling.NEAREST_NEIGHBOUR, Resampling.BILINEAR_INTERPOLATION, Resampling.CUBIC_CONVOLUTION,
            Resampling.BICUBIC_INTERPOLATION, Resampling.BISINC_5_POINT_INTERPOLATION
    };

    @Test
    @STTM("SNAP-4395")
    public void getElevationMatchesAFreshIndexPerCall() throws Exception {
        for (Resampling resampling : METHODS) {
            final BaseElevationModelTimingTest.InMemoryModel model = new BaseElevationModelTimingTest.InMemoryModel(resampling);
            try {
                final GeoPos geoPos = new GeoPos();
                for (int k = 0; k < 5000; k++) {
                    position(k, geoPos);
                    final double expected = freshIndexElevation(model, resampling, geoPos);
                    position(k, geoPos);
                    assertEquals(resampling.getName() + " #" + k, Double.doubleToLongBits(expected),
                                 Double.doubleToLongBits(model.getElevation(geoPos)));
                }
            } finally {
                model.dispose();
            }
        }
    }

    @Test
    @STTM("SNAP-4395")
    public void concurrentGetElevationGivesTheSequentialResults() throws Exception {
        final BaseElevationModelTimingTest.InMemoryModel model =
                new BaseElevationModelTimingTest.InMemoryModel(Resampling.BILINEAR_INTERPOLATION);
        final int n = 20000;
        final double[] expected = new double[n];
        final GeoPos geoPos = new GeoPos();
        for (int k = 0; k < n; k++) {
            position(k, geoPos);
            expected[k] = model.getElevation(geoPos);
        }
        final ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            final List<Future<Integer>> futures = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                final int offset = t * 1237;
                futures.add(pool.submit((Callable<Integer>) () -> {
                    final GeoPos p = new GeoPos();
                    int mismatches = 0;
                    for (int r = 0; r < n; r++) {
                        final int k = (offset + r) % n;
                        position(k, p);
                        if (Double.doubleToLongBits(model.getElevation(p)) != Double.doubleToLongBits(expected[k])) {
                            mismatches++;
                        }
                    }
                    return mismatches;
                }));
            }
            for (Future<Integer> f : futures) {
                assertEquals(0, (int) f.get(60, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4395")
    public void threadIndexIsPerThreadAndReused() throws Exception {
        final BaseElevationModelTimingTest.InMemoryModel model =
                new BaseElevationModelTimingTest.InMemoryModel(Resampling.BILINEAR_INTERPOLATION);
        try {
            final Resampling.Index mine = model.getThreadIndex();
            assertSame(mine, model.getThreadIndex());
            final ExecutorService pool = Executors.newSingleThreadExecutor();
            try {
                assertNotSame(mine, pool.submit(model::getThreadIndex).get());
            } finally {
                pool.shutdownNow();
            }
        } finally {
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4395")
    public void getElevationDoesNotAllocateOnceWarm() throws Exception {
        final com.sun.management.ThreadMXBean bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        final BaseElevationModelTimingTest.InMemoryModel model =
                new BaseElevationModelTimingTest.InMemoryModel(Resampling.BILINEAR_INTERPOLATION);
        try {
            final GeoPos geoPos = new GeoPos();
            double sink = 0;
            for (int k = 0; k < 20000; k++) {     // loads all tiles
                position(k, geoPos);
                sink += model.getElevation(geoPos);
            }
            final int n = 20000;
            final long before = bean.getCurrentThreadAllocatedBytes();
            for (int k = 0; k < n; k++) {
                position(k, geoPos);
                sink += model.getElevation(geoPos);
            }
            final long allocated = bean.getCurrentThreadAllocatedBytes() - before;
            // the former code allocated an Index (~150 bytes) plus the resampling arrays per call
            assertTrue("allocated " + allocated + " bytes for " + n + " calls (sink " + sink + ")", allocated < 8L * n);
        } finally {
            model.dispose();
        }
    }

    private static void position(int k, GeoPos geoPos) {
        geoPos.lat = 1.98 - (k % 997) * 0.00197;
        geoPos.lon = 0.01 + ((k * 31) % 1009) * 0.00197;
    }

    private static double freshIndexElevation(BaseElevationModel model, Resampling resampling, GeoPos geoPos) throws Exception {
        final double pixelY = model.getIndexY(geoPos);
        final Resampling.Index index = resampling.createIndex();
        resampling.computeCornerBasedIndex(model.getIndexX(geoPos), pixelY, model.getWidth(), model.getHeight(), index);
        final double elevation = resampling.resample(model, index);
        return Double.isNaN(elevation) ? model.getDescriptor().getNoDataValue() : elevation;
    }
}
