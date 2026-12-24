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
package org.esa.snap.core.dataop.dem;

import org.esa.snap.core.dataio.ProductIOPlugInManager;
import org.esa.snap.core.dataio.ProductReaderPlugIn;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.dataop.resamp.Resampling;

import java.io.File;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.locks.LockSupport;

public abstract class BaseElevationModel implements ElevationModel, Resampling.Raster {

    protected final int NUM_X_TILES;
    protected final int NUM_Y_TILES;
    protected int NUM_PIXELS_PER_TILE_X;
    protected int NUM_PIXELS_PER_TILE_Y;
    protected double NUM_PIXELS_PER_TILE_X_inv;
    protected double NUM_PIXELS_PER_TILE_Y_inv;
    protected final double NO_DATA_VALUE;
    protected int DEGREE_RES;
    protected int RASTER_WIDTH;
    protected int RASTER_HEIGHT;
    protected double DEGREE_RES_BY_NUM_PIXELS_PER_TILE_X;
    protected double DEGREE_RES_BY_NUM_PIXELS_PER_TILE_Y;
    protected double DEGREE_RES_BY_NUM_PIXELS_PER_TILE_X_inv;
    protected double DEGREE_RES_BY_NUM_PIXELS_PER_TILE_Y_inv;

    protected final ElevationModelDescriptor descriptor;
    protected final ElevationFile[][] elevationFiles;
    protected final Resampling resampling;
    protected final Resampling.Raster resamplingRaster;
    // getElevation is called per pixel from many threads: one reusable index per thread instead of one per call
    private final ThreadLocal<Resampling.Index> threadIndex;
    private static final ThreadLocal<GeoPos> THREAD_GEO_POS = ThreadLocal.withInitial(GeoPos::new);

    // see tileAfterDisposal: each repeat reads a freshly loaded tile, so needing more than a few
    // means other threads evict tiles faster than one sample can be read
    static final int MAX_READS_OF_DISPOSED_TILE = 8;

    private final List<ElevationTile> elevationTileCache = new ArrayList<>(20);
    private int maxCacheSize = 60;

    public BaseElevationModel(final ElevationModelDescriptor descriptor, Resampling resamplingMethod) {
        this.descriptor = descriptor;
        if (resamplingMethod == null) {
            resamplingMethod = Resampling.BILINEAR_INTERPOLATION;
        }
        this.resampling = resamplingMethod;
        this.resamplingRaster = this;
        final Resampling indexResampling = resamplingMethod;
        this.threadIndex = ThreadLocal.withInitial(indexResampling::createIndex);

        NUM_X_TILES = descriptor.getNumXTiles();
        NUM_Y_TILES = descriptor.getNumYTiles();
        NO_DATA_VALUE = descriptor.getNoDataValue();
        NUM_PIXELS_PER_TILE_X = descriptor.getTileWidth();
        NUM_PIXELS_PER_TILE_Y = descriptor.getTileHeight();
        NUM_PIXELS_PER_TILE_X_inv = 1.0 / (double) NUM_PIXELS_PER_TILE_X;
        NUM_PIXELS_PER_TILE_Y_inv = 1.0 / (double) NUM_PIXELS_PER_TILE_Y;
        DEGREE_RES = descriptor.getTileWidthInDegrees();

        RASTER_WIDTH = NUM_X_TILES * NUM_PIXELS_PER_TILE_X;
        RASTER_HEIGHT = NUM_Y_TILES * NUM_PIXELS_PER_TILE_Y;

        DEGREE_RES_BY_NUM_PIXELS_PER_TILE_X = DEGREE_RES / (double) NUM_PIXELS_PER_TILE_X;
        DEGREE_RES_BY_NUM_PIXELS_PER_TILE_Y = DEGREE_RES / (double) NUM_PIXELS_PER_TILE_Y;
        DEGREE_RES_BY_NUM_PIXELS_PER_TILE_X_inv = 1.0 / DEGREE_RES_BY_NUM_PIXELS_PER_TILE_X;
        DEGREE_RES_BY_NUM_PIXELS_PER_TILE_Y_inv = 1.0 / DEGREE_RES_BY_NUM_PIXELS_PER_TILE_Y;

        elevationFiles = createElevationFiles();    // must be last
    }

    public Resampling getResampling() {
        return resampling;
    }

    public ElevationModelDescriptor getDescriptor() {
        return descriptor;
    }

    protected void setMaxCacheSize(final int size) {
        maxCacheSize = size;
    }

    public double getElevation(final GeoPos geoPos) throws Exception {
        if (!Double.isFinite(geoPos.lat) || !Double.isFinite(geoPos.lon)) {
            return NO_DATA_VALUE;
        }
        final GeoPos queryPos;
        if (geoPos.lon > 180.0 || geoPos.lon < -180.0) {
            double lon = ((geoPos.lon + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
            if (lon == -180.0 && geoPos.lon > 0.0) {
                lon = 180.0;
            }
            queryPos = THREAD_GEO_POS.get();
            queryPos.setLocation(geoPos.lat, lon);
        } else {
            queryPos = geoPos;
        }
        final double pixelY = getIndexY(queryPos);
        if (!Double.isFinite(pixelY) || pixelY < 0 || pixelY > RASTER_HEIGHT) {
            return NO_DATA_VALUE;
        }
        final double pixelX = getIndexX(queryPos);
        if (!Double.isFinite(pixelX) || pixelX < 0 || pixelX > RASTER_WIDTH) {
            return NO_DATA_VALUE;
        }

        final Resampling.Index index = getThreadIndex();
        resampling.computeCornerBasedIndex(pixelX, pixelY, RASTER_WIDTH, RASTER_HEIGHT, index);
        final double elevation = resampling.resample(resamplingRaster, index);
        return Double.isNaN(elevation) ? NO_DATA_VALUE : elevation;
    }

    /**
     * The calling thread's reusable index for {@link #getResampling()}, so that per-pixel lookups do not
     * allocate an index per call. It is only valid until the thread's next call, and must not be handed
     * to another thread.
     *
     * @return the calling thread's index for this model's resampling method
     */
    protected final Resampling.Index getThreadIndex() {
        return threadIndex.get();
    }

    public abstract double getIndexX(final GeoPos geoPos);

    public abstract double getIndexY(final GeoPos geoPos);

    public abstract GeoPos getGeoPos(final PixelPos pixelPos);

    public PixelPos getIndex(final GeoPos geoPos) {
        return new PixelPos(getIndexX(geoPos), getIndexY(geoPos));
    }

    public int getWidth() {
        return RASTER_WIDTH;
    }

    public int getHeight() {
        return RASTER_HEIGHT;
    }

    public void updateCache(final ElevationTile tile) {
        synchronized (elevationTileCache) {
            elevationTileCache.remove(tile);
            elevationTileCache.add(0, tile);
            while (elevationTileCache.size() > maxCacheSize) {
                final int index = elevationTileCache.size() - 1;
                final ElevationTile lastTile = elevationTileCache.remove(index);
                if (lastTile != null) {
                    lastTile.dispose();
                }
            }
        }
    }

    // Per-sample hot path: no cancellation check here. ElevationFile.getTile() and the tile's line loading
    // check for cancellation when a tile has to be downloaded or read, and the callers' pixel loops
    // (e.g. DEMFactory) check per row.
    public final double getSample(final double pixelX, final double pixelY) throws Exception {
        if (!Double.isFinite(pixelX) || !Double.isFinite(pixelY)) {
            return Double.NaN;
        }
        final int px = (int) Math.floor(pixelX);
        final int py = (int) Math.floor(pixelY);
        if (px < 0 || px >= RASTER_WIDTH || py < 0 || py >= RASTER_HEIGHT) {
            return Double.NaN;
        }
        int tileXIndex = (int) (px * NUM_PIXELS_PER_TILE_X_inv);
        if (tileXIndex * NUM_PIXELS_PER_TILE_X > px) {
            tileXIndex--;
        } else if ((tileXIndex + 1) * NUM_PIXELS_PER_TILE_X <= px) {
            tileXIndex++;
        }
        int tileYIndex = (int) (py * NUM_PIXELS_PER_TILE_Y_inv);
        if (tileYIndex * NUM_PIXELS_PER_TILE_Y > py) {
            tileYIndex--;
        } else if ((tileYIndex + 1) * NUM_PIXELS_PER_TILE_Y <= py) {
            tileYIndex++;
        }
        final ElevationFile file = elevationFiles[tileXIndex][tileYIndex];
        if (file == null) {
            return Double.NaN;
        }
        final int x = px - tileXIndex * NUM_PIXELS_PER_TILE_X;
        final int y = py - tileYIndex * NUM_PIXELS_PER_TILE_Y;
        ElevationTile tile = file.getTile();
        for (int attempt = 0; ; attempt++) {
            if (tile == null) {
                return Double.NaN;
            }
            final double sample;
            try {
                sample = tile.getSample(x, y);
            } catch (Exception e) {
                tile = tileAfterDisposal(file, tile, attempt, e);
                continue;
            }
            if (!tile.isDisposed()) {
                return (Double.isNaN(sample) || sample == NO_DATA_VALUE) ? Double.NaN : sample;
            }
            tile = tileAfterDisposal(file, tile, attempt, null);
        }
    }

    /**
     * A tile may be disposed by {@link #updateCache}'s eviction on another thread between
     * {@link ElevationFile#getTile()} handing it out and the read: the read then throws, or returns
     * a value from a tile being torn down. Tiles mark themselves disposed before tearing down, so a
     * read whose tile reports disposed afterwards is discarded and repeated on the reloaded tile.
     * Rethrows {@code failure} when the tile was not disposed (a genuine read error).
     */
    private static ElevationTile tileAfterDisposal(final ElevationFile file, final ElevationTile tile,
                                                   final int attempt, final Exception failure) throws Exception {
        if (!tile.isDisposed()) {
            throw failure;
        }
        if (attempt >= MAX_READS_OF_DISPOSED_TILE) {
            final IllegalStateException e = new IllegalStateException(
                    "DEM tile " + file.getFileName() + " was disposed by cache eviction during each of "
                    + (attempt + 1) + " reads; the DEM tile cache is too small for the number of threads");
            if (failure != null) {
                e.initCause(failure);
            }
            throw e;
        }
        if (attempt == 1) {
            Thread.yield();
        } else if (attempt > 1) {
            LockSupport.parkNanos(100_000L * attempt);
        }
        return file.getTile();
    }

    public final boolean getSamples(final int[] xArray, final int[] yArray, final double[][] samples) throws Exception {
        boolean allValid = true;
        int cachedTileX = -1;
        int cachedTileY = -1;
        ElevationFile cachedFile = null;
        ElevationTile cachedTile = null;
        int i = 0;
        for (int y : yArray) {
            if (y < 0 || y >= RASTER_HEIGHT) {
                for (int j = 0; j < xArray.length; j++) {
                    samples[i][j] = Double.NaN;
                }
                allValid = false;
                ++i;
                continue;
            }
            int tileYIndex = (int) (y * NUM_PIXELS_PER_TILE_Y_inv);
            if (tileYIndex * NUM_PIXELS_PER_TILE_Y > y) {
                tileYIndex--;
            } else if ((tileYIndex + 1) * NUM_PIXELS_PER_TILE_Y <= y) {
                tileYIndex++;
            }
            final int pixelY = y - tileYIndex * NUM_PIXELS_PER_TILE_Y;

            int j = 0;
            for (int x : xArray) {
                if (x < 0 || x >= RASTER_WIDTH) {
                    samples[i][j] = Double.NaN;
                    allValid = false;
                    ++j;
                    continue;
                }
                int tileXIndex = (int) (x * NUM_PIXELS_PER_TILE_X_inv);
                if (tileXIndex * NUM_PIXELS_PER_TILE_X > x) {
                    tileXIndex--;
                } else if ((tileXIndex + 1) * NUM_PIXELS_PER_TILE_X <= x) {
                    tileXIndex++;
                }
                final int pixelX = x - tileXIndex * NUM_PIXELS_PER_TILE_X;

                ElevationFile file;
                ElevationTile tile;
                if (tileXIndex == cachedTileX && tileYIndex == cachedTileY) {
                    file = cachedFile;
                    tile = cachedTile;
                    if (tile != null && tile.isDisposed()) {
                        tile = file != null ? file.getTile() : null;
                        cachedTile = tile;
                    }
                } else {
                    file = elevationFiles[tileXIndex][tileYIndex];
                    tile = file != null ? file.getTile() : null;
                    cachedTileX = tileXIndex;
                    cachedTileY = tileYIndex;
                    cachedFile = file;
                    cachedTile = tile;
                }

                for (int attempt = 0; tile != null; attempt++) {
                    try {
                        samples[i][j] = tile.getSample(pixelX, pixelY);
                    } catch (Exception e) {
                        tile = tileAfterDisposal(file, tile, attempt, e);
                        cachedTile = tile;
                        continue;
                    }
                    if (!tile.isDisposed()) {
                        break;
                    }
                    tile = tileAfterDisposal(file, tile, attempt, null);
                    cachedTile = tile;
                }
                if (tile == null) {
                    samples[i][j] = Double.NaN;
                    allValid = false;
                    ++j;
                    continue;
                }

                if (Double.isNaN(samples[i][j]) || samples[i][j] == NO_DATA_VALUE) {
                    samples[i][j] = Double.NaN;
                    allValid = false;
                }
                ++j;
            }
            ++i;
        }
        return allValid;
    }

    public void dispose() {
        final List<ElevationTile> tilesToDispose;
        synchronized (elevationTileCache) {
            tilesToDispose = new ArrayList<>(elevationTileCache);
            elevationTileCache.clear();
        }
        for (ElevationTile tile : tilesToDispose) {
            if (tile != null) {
                tile.dispose();
            }
        }
        for (ElevationFile[] elevationFile : elevationFiles) {
            for (ElevationFile anElevationFile : elevationFile) {
                if (anElevationFile != null) {
                    anElevationFile.dispose();
                }
            }
        }
    }

    protected abstract void createElevationFile(final ElevationFile[][] elevationFiles,
                                                final int x, final int y, final File demInstallDir);

    protected static ProductReaderPlugIn getReaderPlugIn(final String formatName) {
        final Iterator<ProductReaderPlugIn> readerPlugIns = ProductIOPlugInManager.getInstance().getReaderPlugIns(formatName);
        if (!readerPlugIns.hasNext()) {
            throw new IllegalStateException("No ProductReaderPlugIn found for format '" + formatName + "'");
        }
        return readerPlugIns.next();
    }

    private ElevationFile[][] createElevationFiles() {
        final ElevationFile[][] elevationFiles = new ElevationFile[NUM_X_TILES][NUM_Y_TILES];
        final File demInstallDir = descriptor.getDemInstallDir();
        for (int x = 0; x < elevationFiles.length; x++) {
            for (int y = 0; y < elevationFiles[x].length; y++) {

                createElevationFile(elevationFiles, x, y, demInstallDir);
            }
        }
        return elevationFiles;
    }

}
