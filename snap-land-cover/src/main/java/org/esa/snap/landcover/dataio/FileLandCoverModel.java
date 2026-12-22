/*
 * Copyright (C) 2015 by Array Systems Computing Inc. http://www.array.ca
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
package org.esa.snap.landcover.dataio;

import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.dataio.ProductReaderPlugIn;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.dataio.geotiff.GeoTiffProductReaderPlugIn;
import org.esa.snap.engine_utilities.download.DownloadableContentImpl;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * A land cover model made of one or more georeferenced files, all opened on first use.
 * <p>
 * {@link #getLandCover} is thread-safe and not synchronized: each thread has its own resampling index and pixel
 * position, and each file is opened under its own lock. Where files overlap, the first file in the list with data at the
 * position gives the value, whatever thread asks. A position without data in any of the files is no-data, unless a file
 * could not be read: the position may lie in it, so an {@link IOException} is thrown instead of a silent no-data. Such a
 * file is tried again (at most once a minute, see {@link DownloadableContentImpl}), so a passing network or disk error
 * does not last for the life of the model.
 */
public class FileLandCoverModel implements LandCoverModel {

    protected final Resampling resampling;
    /**
     * @deprecated shared by all threads: only for subclasses whose getLandCover is synchronized. Use
     * {@link #sample(FileLandCoverTile, PixelPos)}, which uses one index per thread.
     */
    @Deprecated
    protected final Resampling.Index resamplingIndex;
    protected final File[] fileList;
    private final String archiveExt;

    protected final LandCoverModelDescriptor descriptor;
    /** @deprecated not used: the tiles are kept per file, see {@link #getTile(File)} */
    @Deprecated
    protected volatile FileLandCoverTile[] tileList = null;
    private volatile boolean disposed = false;
    private volatile boolean allOpened = false;

    /** one per file of fileList, in the same order; the tile is opened under the slot's lock */
    private static final class TileSlot {
        final File file;
        volatile FileLandCoverTile tile;

        TileSlot(File file) {
            this.file = file;
        }
    }

    private final TileSlot[] slots;
    private final Map<File, TileSlot> slotOfFile = new HashMap<>();

    private final ThreadLocal<Resampling.Index> threadIndex;
    private final ThreadLocal<PixelPos> threadPixelPos = ThreadLocal.withInitial(PixelPos::new);
    /** which slots the first pass of getLandCover looked at */
    private final ThreadLocal<boolean[]> threadLookedAt;

    protected static final ProductReaderPlugIn productReaderPlugIn = new GeoTiffProductReaderPlugIn();

    public FileLandCoverModel(final LandCoverModelDescriptor descriptor, final File[] files,
                              final Resampling resamplingMethod) {
        this(descriptor, files, resamplingMethod, ".zip");
    }

    public FileLandCoverModel(final LandCoverModelDescriptor descriptor, final File[] files,
                              final Resampling resamplingMethod, final String archiveExt) {

        this.descriptor = descriptor;
        this.resampling = resamplingMethod != null ? resamplingMethod : Resampling.NEAREST_NEIGHBOUR;
        this.resamplingIndex = resampling.createIndex();
        this.threadIndex = ThreadLocal.withInitial(resampling::createIndex);
        this.fileList = files;
        this.archiveExt = archiveExt;
        this.slots = new TileSlot[files == null ? 0 : files.length];
        for (int i = 0; i < slots.length; i++) {
            slots[i] = slotOfFile.computeIfAbsent(files[i], TileSlot::new);
        }
        this.threadLookedAt = ThreadLocal.withInitial(() -> new boolean[slots.length]);
    }

    public void dispose() {
        disposed = true;
        for (TileSlot slot : slots) {
            synchronized (slot) {
                // the disposed tile stays in the slot: a late reader gets an error, and nothing is opened again
                if (slot.tile != null) {
                    slot.tile.dispose();
                }
            }
        }
    }

    public LandCoverModelDescriptor getDescriptor() {
        return descriptor;
    }

    public Resampling getResampling() {
        return resampling;
    }

    public double getLandCover(final GeoPos geoPos) throws Exception {
        openAll();
        final GeoPos pos = normalize(geoPos);
        final PixelPos pix = threadPixelPos.get();
        final double noData = descriptor.getNoDataValue();

        // the files that are open, in order
        final boolean[] lookedAt = threadLookedAt.get();
        for (int i = 0; i < slots.length; i++) {
            final FileLandCoverTile tile = slots[i].tile;
            lookedAt[i] = tile != null && tile.isLoaded();
            if (lookedAt[i] && tile.getPixelPos(pos, pix)) {
                final double value = sample(tile, pix);
                if (value != noData) {
                    return value;
                }
            }
        }
        checkNotDisposed();
        // no data in the open files: the files that could not be read so far may have it
        IOException error = null;
        for (int i = 0; i < slots.length; i++) {
            if (lookedAt[i]) {
                continue;
            }
            final FileLandCoverTile tile;
            try {
                tile = getTile(slots[i]);
                if (!tile.load()) {
                    continue;   // not on the server (no coverage)
                }
            } catch (IOException e) {
                if (error == null) {
                    error = e;
                }
                continue;
            }
            if (tile.getPixelPos(pos, pix)) {
                final double value = sample(tile, pix);
                if (value != noData) {
                    return value;
                }
            }
        }
        if (error != null) {
            throw new IOException("No land cover for " + pos + ": " + error.getMessage(), error);
        }
        return noData;
    }

    /** opens (downloads) every file on first use; one that fails is reported by getLandCover */
    private void openAll() throws IOException {
        if (allOpened) {
            return;
        }
        synchronized (this) {
            if (allOpened) {
                return;
            }
            if (slots.length == 0) {
                throw new IOException("No files given for land cover " + descriptor.getName());
            }
            for (TileSlot slot : slots) {
                try {
                    getTile(slot);
                } catch (IOException e) {
                    SystemUtils.LOG.warning(e.getMessage());
                }
            }
            allOpened = true;
        }
    }

    /**
     * The tile of one of the model's files, opened (downloaded) on first use under a lock of its own: reading other
     * files goes on meanwhile.
     *
     * @throws IOException if the file is not one of the model's files, the model is disposed or no reader fits the file
     */
    protected final FileLandCoverTile getTile(final File file) throws IOException {
        final TileSlot slot = slotOfFile.get(file);
        if (slot == null) {
            throw new IOException(file + " is not a file of land cover " + descriptor.getName());
        }
        return getTile(slot);
    }

    private FileLandCoverTile getTile(final TileSlot slot) throws IOException {
        final FileLandCoverTile tile = slot.tile;
        if (tile != null) {
            return tile;
        }
        synchronized (slot) {
            checkNotDisposed();
            if (slot.tile == null) {
                slot.tile = openTile(slot.file, archiveExt);
            }
            return slot.tile;
        }
    }

    /** @return true once the model is disposed */
    protected final boolean isDisposed() {
        return disposed;
    }

    /** to call before returning no-data: a model that is disposed can't tell */
    protected final void checkNotDisposed() throws IOException {
        if (disposed) {
            throw new IOException("Land cover model " + descriptor.getName() + " has been disposed");
        }
    }

    /**
     * Creates the tile of a file, with the GeoTIFF reader for .tif and .zip files and else the reader that accepts it.
     */
    protected FileLandCoverTile openTile(final File file, final String archiveExt) throws IOException {
        return new FileLandCoverTile(this, file, createReader(file), archiveExt);
    }

    protected ProductReader createReader(final File file) throws IOException {
        return createDefaultReader(file);
    }

    /**
     * The GeoTIFF reader by name, not whichever reader accepts the file first: that order varies between runs, and
     * the GDAL reader does not report the no-data value.
     */
    static ProductReader createDefaultReader(final File file) throws IOException {
        final String name = file.getName().toLowerCase(Locale.ROOT);
        if (name.endsWith(".tif") || name.endsWith(".tiff") || name.endsWith(".zip")) {
            return productReaderPlugIn.createReaderInstance();
        }
        final ProductReader reader = file.exists() ? ProductIO.getProductReaderForInput(file) : null;
        if (reader == null) {
            throw new IOException("No reader found for land cover file " + file);
        }
        return reader;
    }

    /**
     * Resamples the tile at a pixel position (as found by {@link FileLandCoverTile#getPixelPos}).
     *
     * @return the land cover, or the descriptor's no-data value
     */
    protected final double sample(final FileLandCoverTile tile, final PixelPos pix) throws Exception {
        final Resampling.Index index = threadIndex.get();
        resampling.computeIndex(pix.x, pix.y, tile.getWidth(), tile.getHeight(), index);
        final double value = resampling.resample(tile, index);
        return Double.isNaN(value) ? descriptor.getNoDataValue() : value;
    }

    /** @return a pixel position owned by the calling thread */
    protected final PixelPos getThreadPixelPos() {
        return threadPixelPos.get();
    }

    /** @return the position with its longitude in [-180, 180] (a new object only if it had to change) */
    protected static GeoPos normalize(final GeoPos geoPos) {
        if (geoPos.lon > 180 || geoPos.lon < -180) {
            double lon = geoPos.lon % 360;
            if (lon > 180) {
                lon -= 360;
            } else if (lon < -180) {
                lon += 360;
            }
            return new GeoPos(geoPos.lat, lon);
        }
        return geoPos;
    }

    public PixelPos getIndex(final GeoPos geoPos) {
        return null;
    }

    public GeoPos getGeoPos(final PixelPos pixelPos) {
        return null;
    }

    /** not supported: this model has no single reference raster */
    public float getSample(double pixelX, double pixelY) throws IOException {
        throw new UnsupportedOperationException("getSample is not supported by " + getClass().getSimpleName());
    }

    /** not supported: this model has no single reference raster */
    public boolean getSamples(final int[] x, final int[] y, final double[][] samples) throws IOException {
        throw new UnsupportedOperationException("getSamples is not supported by " + getClass().getSimpleName());
    }
}
