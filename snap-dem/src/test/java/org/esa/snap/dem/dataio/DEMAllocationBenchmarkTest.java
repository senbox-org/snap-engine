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
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.dem.dataio.copernicus.CopernicusElevationModel;
import org.esa.snap.engine_utilities.gpf.TileGeoreferencing;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.junit.Assume;
import org.junit.Test;

import java.lang.management.ManagementFactory;
import java.util.Locale;

/**
 * Allocation and timing benchmark of the Copernicus DEM lookup used by terrain correction:
 * {@link CopernicusElevationModel#getElevation} (bilinear, and nearest neighbour next to a
 * resolution step), {@link DEMFactory#getLocalDEM} per pixel, and {@link GeoidModel#getEGM(double, double)}.
 * Prints bytes allocated per million calls / pixels, measured with
 * {@code com.sun.management.ThreadMXBean#getCurrentThreadAllocatedBytes}. The DEM is synthetic and in memory.
 * <p>
 * Skipped unless run with {@code -Dsnap.benchmark=true}, e.g.
 * {@code mvn -o test -pl snap-dem -Dtest=DEMAllocationBenchmarkTest -Dsnap.benchmark=true}
 */
public class DEMAllocationBenchmarkTest {

    private static final int CALLS = 1_000_000;

    @Test
    @STTM("SNAP-4395")
    public void benchmarkCopernicusGetElevationAndLocalDEM() throws Exception {
        Assume.assumeTrue(Boolean.getBoolean("snap.benchmark"));
        final CopernicusElevationModel model = new SyntheticCopernicusModel(Resampling.BILINEAR_INTERPOLATION);
        try {
            final GeoPos geoPos = new GeoPos();
            final Measured bilinear = measure(CALLS, () -> {
                double sink = 0;
                for (int k = 0; k < CALLS; k++) {
                    geoPos.lat = 45.9 - (k % 1000) * 0.0007;
                    geoPos.lon = -179.9 + ((k >> 10) % 1000) * 0.0007;
                    sink += model.getElevation(geoPos);
                }
                return sink;
            });
            final Measured nearest = measure(CALLS, () -> {
                double sink = 0;
                for (int k = 0; k < CALLS; k++) {
                    geoPos.lat = 50.01 - (k % 1000) * 0.00002;     // within 2 pixels of the 50 degree step
                    geoPos.lon = -179.9 + ((k >> 10) % 1000) * 0.0007;
                    sink += model.getElevation(geoPos);
                }
                return sink;
            });

            // terrain-correction style: 512x512 tile (+1 border), sea pixels (no-data) replaced by the geoid
            final int tile = 512;
            final Product product = new Product("p", "t", 4 * tile, 4 * tile);
            product.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, 4 * tile, 4 * tile,
                                                       -179.95, 45.95, 0.0004, 0.0004));
            final double[][] localDEM = new double[tile + 2][tile + 2];
            final int pixels = (tile + 2) * (tile + 2);
            final int tilesPerRun = 4;
            final GeoidModel previous = useEgm96();
            final Measured localDem;
            try {
                localDem = measure(tilesPerRun * pixels, () -> {
                    double sink = 0;
                    for (int t = 0; t < tilesPerRun; t++) {
                        final int x0 = 1 + (t % 2) * tile, y0 = 1 + (t / 2) * tile;
                        final TileGeoreferencing geoRef = new TileGeoreferencing(product, x0 - 1, y0 - 1, tile + 2, tile + 2);
                        DEMFactory.getLocalDEM(model, 0.0, "BILINEAR_INTERPOLATION", geoRef, x0, y0, tile, tile,
                                               product, false, localDEM, ProgressMonitor.NULL);
                        sink += localDEM[tile / 2][tile / 2];
                    }
                    return sink;
                });
            } finally {
                restore(previous);
            }
            // the per-tile TileGeoreferencing (lat/lon arrays) alone, to separate it from the per-pixel loop
            final Measured geoRefOnly = measure(tilesPerRun * pixels, () -> {
                double sink = 0;
                for (int t = 0; t < tilesPerRun; t++) {
                    final int x0 = 1 + (t % 2) * tile, y0 = 1 + (t / 2) * tile;
                    final TileGeoreferencing geoRef = new TileGeoreferencing(product, x0 - 1, y0 - 1, tile + 2, tile + 2);
                    geoRef.getGeoPos(x0, y0, geoPos);
                    sink += geoPos.lat;
                }
                return sink;
            });
            System.out.printf(Locale.ROOT, "Copernicus getElevation bilinear : %,12d B/1M calls %6.1f ns/call%n", bilinear.bytesPerMillion, bilinear.ns);
            System.out.printf(Locale.ROOT, "Copernicus getElevation nearest  : %,12d B/1M calls %6.1f ns/call%n", nearest.bytesPerMillion, nearest.ns);
            System.out.printf(Locale.ROOT, "DEMFactory.getLocalDEM           : %,12d B/1M px    %6.1f ns/px (incl. TileGeoreferencing)%n", localDem.bytesPerMillion, localDem.ns);
            System.out.printf(Locale.ROOT, "  of which TileGeoreferencing    : %,12d B/1M px    %6.1f ns/px%n", geoRefOnly.bytesPerMillion, geoRefOnly.ns);
        } finally {
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4395")
    public void benchmarkGeoidConvenienceGetEGM() throws Exception {
        Assume.assumeTrue(Boolean.getBoolean("snap.benchmark"));
        final GeoidModel egm96;
        try {
            egm96 = EarthGravitationalModel96.instance();
        } catch (Exception e) {
            Assume.assumeNoException("EGM96 grid not available", e);
            return;
        }
        final Measured m = measure(CALLS, () -> {
            double sink = 0;
            for (int k = 0; k < CALLS; k++) {
                sink += egm96.getEGM(-60 + (k % 1200) * 0.1, -179 + (k >> 11) * 0.7);
            }
            return sink;
        });
        System.out.printf(Locale.ROOT, "EGM96 getEGM(lat, lon)           : %,12d B/1M calls %6.1f ns/call%n", m.bytesPerMillion, m.ns);
    }

    /** Makes the geoid lookup offline: EGM2008 fails to load, so instanceOrEGM96() returns EGM96. */
    private static GeoidModel useEgm96() throws Exception {
        final java.io.File dir = java.nio.file.Files.createTempDirectory("egm2008-none").toFile();
        EarthGravitationalModel2008.resetForTests(dir, zip -> {
            throw new java.io.IOException("offline benchmark");
        });
        try {
            return EarthGravitationalModel96.instance();
        } catch (Exception e) {
            Assume.assumeNoException("EGM96 grid not available", e);
            return null;
        }
    }

    private static void restore(GeoidModel ignored) {
        EarthGravitationalModel2008.resetForTests(null, EarthGravitationalModel2008.DOWNLOAD);
    }

    interface Body {
        double run() throws Exception;
    }

    static final class Measured {
        final long bytesPerMillion;
        final double ns;

        Measured(long bytesPerMillion, double ns) {
            this.bytesPerMillion = bytesPerMillion;
            this.ns = ns;
        }
    }

    /** Warms up 5 runs, then reports the minimum of 5 measured runs, normalised to one million operations. */
    static Measured measure(long opsPerRun, Body body) throws Exception {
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
            ns = Math.min(ns, (t1 - t0) / (double) opsPerRun);
        }
        if (sink == 42.4242) {
            System.out.print("");
        }
        return new Measured(Math.round(bytes * (1_000_000.0 / opsPerRun)), ns);
    }
}
