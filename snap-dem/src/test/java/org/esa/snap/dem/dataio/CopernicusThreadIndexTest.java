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
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.dem.dataio.copernicus.CopernicusElevationModel;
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
import static org.junit.Assert.assertTrue;

/**
 * CopernicusElevationModel.getElevation reuses per-thread resampling indexes (bilinear, and nearest neighbour
 * next to a resolution step) instead of creating one per call. Results must be bit-identical to a fresh index
 * per call, with no-data and sea pixels, and under concurrent use.
 */
public class CopernicusThreadIndexTest {

    @Test
    @STTM("SNAP-4395")
    public void getElevationMatchesAFreshIndexPerCall() throws Exception {
        for (Resampling resampling : new Resampling[]{Resampling.BILINEAR_INTERPOLATION, Resampling.BICUBIC_INTERPOLATION,
                Resampling.NEAREST_NEIGHBOUR}) {
            final CopernicusElevationModel model = new SyntheticCopernicusModel(resampling);
            try {
                final GeoPos geoPos = new GeoPos();
                int noData = 0, nearestStep = 0;
                for (int k = 0; k < 20000; k++) {
                    position(k, geoPos);
                    final double expected = reference(model, resampling, geoPos);
                    position(k, geoPos);
                    final double actual = model.getElevation(geoPos);
                    assertEquals(resampling.getName() + " #" + k + " at " + geoPos,
                                 Double.doubleToLongBits(expected), Double.doubleToLongBits(actual));
                    noData += actual == SyntheticCopernicusModel.NO_DATA ? 1 : 0;
                    nearestStep += isNearStep(model, resampling, geoPos) ? 1 : 0;
                }
                assertTrue("covers no-data pixels", noData > 0);
                assertTrue("covers the nearest-neighbour band at the 50 degree step", nearestStep > 0);
            } finally {
                model.dispose();
            }
        }
    }

    @Test
    @STTM("SNAP-4395")
    public void concurrentGetElevationGivesTheSequentialResults() throws Exception {
        final CopernicusElevationModel model = new SyntheticCopernicusModel(Resampling.BILINEAR_INTERPOLATION);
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
                final int offset = t * 2311;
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
    public void getElevationDoesNotAllocateOnceWarm() throws Exception {
        final com.sun.management.ThreadMXBean bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        final CopernicusElevationModel model = new SyntheticCopernicusModel(Resampling.BILINEAR_INTERPOLATION);
        try {
            final GeoPos geoPos = new GeoPos();
            double sink = 0;
            for (int k = 0; k < 20000; k++) {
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
            assertTrue("allocated " + allocated + " bytes for " + n + " calls (sink " + sink + ")", allocated < 8L * n);
        } finally {
            model.dispose();
        }
    }

    /** Positions in lon -180..-178, alternating between lat 44..46 and the band around the 50 degree step. */
    private static void position(int k, GeoPos geoPos) {
        geoPos.lon = -179.99 + ((k * 37) % 1993) * 0.00099;
        geoPos.lat = (k & 1) == 0 ? 45.99 - (k % 1999) * 0.00099 : 50.02 - (k % 401) * 0.0001;
    }

    private static boolean isNearStep(CopernicusElevationModel model, Resampling resampling, GeoPos geoPos) {
        final double pixelY = model.getIndexY(geoPos);
        final int dist = Math.abs(((int) (pixelY + 0.5)) - 90 * SyntheticCopernicusModel.TILE);
        final int guard = Math.max(2, resampling.getKernelSize() / 2 + 1);
        return Math.abs(dist - 50 * SyntheticCopernicusModel.TILE) <= guard;
    }

    /** The reference getElevation, with a new index per call. */
    private static double reference(CopernicusElevationModel model, Resampling resampling, GeoPos geoPos) throws Exception {
        final double pixelY = model.getIndexY(geoPos);
        final int w = model.getWidth(), h = model.getHeight();
        final double elevation;
        if (isNearStep(model, resampling, geoPos)) {
            final Resampling.Index index = Resampling.NEAREST_NEIGHBOUR.createIndex();
            Resampling.NEAREST_NEIGHBOUR.computeCornerBasedIndex(model.getIndexX(geoPos), pixelY, w, h, index);
            elevation = Resampling.NEAREST_NEIGHBOUR.resample(model, index);
        } else {
            final Resampling.Index index = resampling.createIndex();
            resampling.computeCornerBasedIndex(model.getIndexX(geoPos), pixelY, w, h, index);
            elevation = resampling.resample(model, index);
        }
        return Double.isNaN(elevation) ? SyntheticCopernicusModel.NO_DATA : elevation;
    }
}
