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
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * BaseElevationModel's tile cache disposes the least recently used tile when a new one is loaded. A
 * tile handed out by ElevationFile.getTile() could be disposed by another thread before the read:
 * the read threw (Copernicus) or read a torn-down product (BaseElevationTile), and DEMFactory turned
 * the exception into a whole DEM tile of no-data. A read whose tile reports disposed afterwards
 * must now be repeated on the reloaded tile, so it returns the right value.
 */
public class BaseElevationModelDisposalRaceTest {

    private static final int TILE = 64;

    private static float value(int x, int y) {
        return 1 + x + 1000 * y;
    }

    /** How a scripted tile behaves when it is disposed in the middle of a read. */
    private enum MidReadEviction { THROWS, RETURNS_GARBAGE }

    @Test
    @STTM("SNAP-4395")
    public void getSampleRereadsATileDisposedDuringTheReadThatThrows() throws Exception {
        final ScriptedModel model = new ScriptedModel(MidReadEviction.THROWS, 1);
        try {
            assertEquals(value(7, 9), model.getSample(7, 9), 0);
            assertEquals("the disposed tile was replaced by one reload", 2, model.loads.get());
        } finally {
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4395")
    public void getSampleDiscardsAValueReadFromATileDisposedDuringTheRead() throws Exception {
        final ScriptedModel model = new ScriptedModel(MidReadEviction.RETURNS_GARBAGE, 1);
        try {
            assertEquals(value(7, 9), model.getSample(7, 9), 0);
            assertEquals(2, model.loads.get());
        } finally {
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4395")
    public void getSamplesRereadsTilesDisposedDuringTheRead() throws Exception {
        for (MidReadEviction mode : MidReadEviction.values()) {
            final ScriptedModel model = new ScriptedModel(mode, 2);
            try {
                final double[][] s = new double[2][2];
                assertTrue(mode.name(), model.getSamples(new int[]{3, 4}, new int[]{5, 6}, s));
                assertEquals(mode.name(), value(3, 5), s[0][0], 0);
                assertEquals(mode.name(), value(4, 5), s[0][1], 0);
                assertEquals(mode.name(), value(3, 6), s[1][0], 0);
                assertEquals(mode.name(), value(4, 6), s[1][1], 0);
            } finally {
                model.dispose();
            }
        }
    }

    @Test
    @STTM("SNAP-4395")
    public void aReadErrorOnALiveTileIsNotSwallowed() {
        final ScriptedModel model = new ScriptedModel(MidReadEviction.THROWS, 0);
        model.failLiveReads = true;
        try {
            final IOException e = assertThrows(IOException.class, () -> model.getSample(7, 9));
            assertEquals("read failed", e.getMessage());
            assertEquals("a genuine error is not retried", 1, model.loads.get());
        } finally {
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4395")
    public void aTileDisposedOnEveryReadFailsLoudlyAfterTheBound() {
        final ScriptedModel model = new ScriptedModel(MidReadEviction.THROWS, Integer.MAX_VALUE);
        try {
            final IllegalStateException e = assertThrows(IllegalStateException.class, () -> model.getSample(7, 9));
            assertTrue(e.getMessage(), e.getMessage().contains("disposed by cache eviction"));
            assertEquals(BaseElevationModel.MAX_READS_OF_DISPOSED_TILE + 1, model.loads.get());
        } finally {
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4395")
    public void aOneTileCacheSharedByManyThreadsGivesExactSamples() throws Exception {
        // Real eviction, no scripting: four tiles, a cache of one, eight threads reading all four. Every
        // load disposes the tile another thread is reading.
        final ProductModel model = new ProductModel();
        model.setMaxCacheSize(1);
        final ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            final List<Future<Integer>> futures = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                final int seed = t;
                futures.add(pool.submit((Callable<Integer>) () -> {
                    int wrong = 0;
                    final double[][] s = new double[1][2];
                    for (int k = 0; k < 4000; k++) {
                        final int x = (k * 7 + seed * 13) % (2 * TILE);
                        final int y = (k * 11 + seed * 5) % (2 * TILE);
                        if (model.getSample(x, y) != value(x, y)) {
                            wrong++;
                        }
                        final int x2 = (x + TILE) % (2 * TILE);
                        model.getSamples(new int[]{x, x2}, new int[]{y}, s);
                        if (s[0][0] != value(x, y) || s[0][1] != value(x2, y)) {
                            wrong++;
                        }
                    }
                    return wrong;
                }));
            }
            for (Future<Integer> f : futures) {
                assertEquals(0, (int) f.get(120, TimeUnit.SECONDS));
            }
            assertTrue("the cache must really have evicted (" + model.loads.get() + " loads)", model.loads.get() > 8);
        } finally {
            pool.shutdownNow();
            model.dispose();
        }
    }

    // ---- scripted tiles: disposed mid-read on demand -------------------------------------------------

    private static final class ScriptedTile implements ElevationTile {
        private final int tx, ty;
        private final ScriptedModel model;
        private final boolean evictMidRead;
        private volatile boolean disposed;

        ScriptedTile(ScriptedModel model, int tx, int ty, boolean evictMidRead) {
            this.model = model;
            this.tx = tx;
            this.ty = ty;
            this.evictMidRead = evictMidRead;
        }

        @Override
        public float getSample(int pixelX, int pixelY) throws Exception {
            if (evictMidRead && !disposed) {
                dispose();   // what another thread's updateCache does in the race
                if (model.mode == MidReadEviction.THROWS) {
                    throw new IllegalStateException("tile has been disposed");
                }
                return -1234f;
            }
            if (model.failLiveReads) {
                throw new IOException("read failed");
            }
            return value(tx * TILE + pixelX, ty * TILE + pixelY);
        }

        @Override public void clearCache() { }
        @Override public void dispose() { disposed = true; }
        @Override public boolean isDisposed() { return disposed; }
    }

    private static final class ScriptedFile extends ElevationFile {
        private final ScriptedModel model;
        private final int tx, ty;

        ScriptedFile(ScriptedModel model, int tx, int ty) {
            super(new File(System.getProperty("java.io.tmpdir"), "race_" + tx + "_" + ty + ".tif"), null);
            this.model = model;
            this.tx = tx;
            this.ty = ty;
        }

        @Override protected boolean findLocalFile() { return true; }

        @Override
        protected void getLocalFile() {
            final boolean evict = model.loads.getAndIncrement() < model.evictingLoads;
            tile = new ScriptedTile(model, tx, ty, evict);
        }

        @Override protected Boolean getRemoteFile() { return Boolean.FALSE; }
    }

    private static final class ScriptedModel extends BaseElevationModel {
        final AtomicInteger loads = new AtomicInteger();
        MidReadEviction mode;
        int evictingLoads;
        volatile boolean failLiveReads;

        ScriptedModel(MidReadEviction mode, int evictingLoads) {
            super(new Descriptor(), Resampling.NEAREST_NEIGHBOUR);
            this.mode = mode;
            this.evictingLoads = evictingLoads;
        }

        @Override
        protected void createElevationFile(ElevationFile[][] files, int x, int y, File demInstallDir) {
            files[x][y] = new ScriptedFile(this, x, y);
        }

        @Override public double getIndexX(GeoPos geoPos) { return geoPos.lon * TILE; }
        @Override public double getIndexY(GeoPos geoPos) { return (2 - geoPos.lat) * TILE; }
        @Override public GeoPos getGeoPos(PixelPos pixelPos) { return new GeoPos(2 - pixelPos.y / TILE, pixelPos.x / TILE); }
    }

    // ---- product-backed BaseElevationTiles with the model's real LRU cache ---------------------------

    private static final class ProductFile extends ElevationFile {
        private final ProductModel model;
        private final int tx, ty;

        ProductFile(ProductModel model, int tx, int ty) {
            super(new File(System.getProperty("java.io.tmpdir"), "race_p_" + tx + "_" + ty + ".tif"), null);
            this.model = model;
            this.tx = tx;
            this.ty = ty;
        }

        @Override protected boolean findLocalFile() { return true; }

        @Override
        protected void getLocalFile() {
            model.loads.incrementAndGet();
            final Product product = new Product("t", "t", TILE, TILE);
            final Band band = product.addBand("elevation", ProductData.TYPE_FLOAT32);
            final float[] data = new float[TILE * TILE];
            for (int y = 0; y < TILE; y++) {
                for (int x = 0; x < TILE; x++) {
                    data[y * TILE + x] = value(tx * TILE + x, ty * TILE + y);
                }
            }
            band.setData(ProductData.createInstance(data));
            final ElevationTile t = new NoGeoidTile(model, product);
            tile = t;
            model.updateCache(t);
        }

        @Override protected Boolean getRemoteFile() { return Boolean.FALSE; }
    }

    private static final class NoGeoidTile extends BaseElevationTile {
        NoGeoidTile(ElevationModel model, Product product) {
            super(model, product);
        }

        @Override
        protected void addGravitationalModel(int index, float[] line) {
            // heights in the test product are the expected values as they are
        }
    }

    private static final class ProductModel extends BaseElevationModel {
        final AtomicInteger loads = new AtomicInteger();

        ProductModel() {
            super(new Descriptor(), Resampling.NEAREST_NEIGHBOUR);
        }

        @Override
        protected void createElevationFile(ElevationFile[][] files, int x, int y, File demInstallDir) {
            files[x][y] = new ProductFile(this, x, y);
        }

        @Override public double getIndexX(GeoPos geoPos) { return geoPos.lon * TILE; }
        @Override public double getIndexY(GeoPos geoPos) { return (2 - geoPos.lat) * TILE; }
        @Override public GeoPos getGeoPos(PixelPos pixelPos) { return new GeoPos(2 - pixelPos.y / TILE, pixelPos.x / TILE); }
    }

    private static final class Descriptor implements ElevationModelDescriptor {
        @Override public String getName() { return "Race"; }
        @Override public float getNoDataValue() { return -32768f; }
        @Override public int getRasterWidth() { return 2 * TILE; }
        @Override public int getRasterHeight() { return 2 * TILE; }
        @Override public int getTileWidthInDegrees() { return 1; }
        @Override public int getTileWidth() { return TILE; }
        @Override public int getNumXTiles() { return 2; }
        @Override public int getNumYTiles() { return 2; }
        @Override public ElevationModel createDem(Resampling resampling) { return null; }
        @Override public boolean canBeDownloaded() { return false; }
        @Override public File getDemInstallDir() { return new File("."); }
    }
}
