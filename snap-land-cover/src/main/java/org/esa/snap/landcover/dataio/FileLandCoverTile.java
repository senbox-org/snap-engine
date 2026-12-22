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

import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.download.DownloadableContentImpl;
import org.esa.snap.engine_utilities.download.DownloadableFile;

import java.awt.Rectangle;
import java.awt.image.Raster;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URL;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * One land cover raster file (local, or downloaded on demand), sampled through a bounded block cache.
 * <p>
 * The file is opened when the tile is created. If that fails, {@link #load()} tries again and reports why the tile is
 * unusable: callers must not take a tile that could not be read for an area without land cover. Only a file that the
 * server says does not exist is treated as "no coverage" (logged once).
 * <p>
 * Samples equal to the descriptor's no-data value, to the band's own no-data value or to one of the descriptor's
 * {@link LandCoverModelDescriptor#getInvalidValues() invalid values} are returned as NaN by {@link #getSamples}.
 * {@link #getNoDataValue()} is always the descriptor's no-data value, the value declared on the output band.
 * <p>
 * Thread-safe: the cache is a concurrent map of fixed-size blocks, kept in the band's own data type and evicted least
 * recently used first; the loaded state is immutable and published through a volatile field.
 */
public class FileLandCoverTile extends DownloadableContentImpl implements Resampling.Raster {

    /** width and height of a cached block, in pixels */
    static final int BLOCK_SIZE = 256;
    /** cache budget per tile */
    private static final long CACHE_BYTES_PER_TILE = 32L * 1024 * 1024;
    /** points per side of the raster used for its geographical bounding box */
    private static final int BOUNDS_POINTS_PER_SIDE = 16;

    private final File localFile;
    private final LandCoverModel model;
    private final ProductReader reader;
    private final double noDataValue;

    private volatile Loaded loaded = null;
    private volatile boolean disposed = false;
    private Exception lastLoadError = null;
    private boolean missingReported = false;

    private final Map<Long, Block> blocks = new ConcurrentHashMap<>();
    /** advanced whenever another block than the last one is used; a block remembers the value of its last use */
    private final AtomicLong clock = new AtomicLong();
    private final Object evictLock = new Object();
    private volatile int maxBlocksOverride = 0;

    /** how a block stores its samples */
    private enum Storage { INT8, UINT8, INT16, UINT16, INT32, UINT32, FLOAT }

    /** what is known once the file has been opened; never changes afterwards */
    private static final class Loaded {
        final Product product;
        final Band band;
        final int width;
        final int height;
        final GeoCoding geoCoding;
        final int[] invalidBits;   // Float.floatToIntBits of the values read as no-data
        final Storage storage;
        final int maxBlocks;
        /** the geographical extent (with a margin), to skip tiles without a geocoding transform */
        final double latMin, latMax, lonMin, lonMax;

        Loaded(Product product, Band band, GeoCoding geoCoding, int[] invalidBits) {
            this.product = product;
            this.band = band;
            this.width = band.getRasterWidth();
            this.height = band.getRasterHeight();
            this.geoCoding = geoCoding;
            this.invalidBits = invalidBits;
            this.storage = storageOf(band);
            this.maxBlocks = (int) Math.max(1, CACHE_BYTES_PER_TILE / ((long) BLOCK_SIZE * BLOCK_SIZE * bytesPerSample(storage)));
            final double[] b = bounds(geoCoding, width, height);
            latMin = b[0];
            latMax = b[1];
            lonMin = b[2];
            lonMax = b[3];
        }

        boolean mayContain(final GeoPos pos) {
            return pos.lat >= latMin && pos.lat <= latMax && pos.lon >= lonMin && pos.lon <= lonMax;
        }
    }

    /** a cached block of samples, in the storage of its tile */
    private static final class Block {
        final Object data;
        final Storage storage;
        volatile long lastUse;

        Block(Object data, Storage storage, long lastUse) {
            this.data = data;
            this.storage = storage;
            this.lastUse = lastUse;
        }

        float get(final int i) {
            switch (storage) {
                case INT8:
                    return ((byte[]) data)[i];
                case UINT8:
                    return ((byte[]) data)[i] & 0xFF;
                case INT16:
                    return ((short[]) data)[i];
                case UINT16:
                    return ((short[]) data)[i] & 0xFFFF;
                case INT32:
                    return ((int[]) data)[i];
                case UINT32:
                    return (float) (((int[]) data)[i] & 0xFFFFFFFFL);
                default:
                    return ((float[]) data)[i];
            }
        }
    }

    public FileLandCoverTile(final LandCoverModel model, final File localFile, final ProductReader reader)
            throws IOException {
        this(model, localFile, reader, ".zip");
    }

    public FileLandCoverTile(final LandCoverModel model, final File localFile, final ProductReader reader,
                             final String archiveExt) throws IOException {
        this(model, localFile, model.getDescriptor().getArchiveUrl(), reader, archiveExt);
    }

    public FileLandCoverTile(final LandCoverModel model, final File localFile, final URL remoteURL,
                             final ProductReader reader, final String archiveExt) throws IOException {
        super(localFile, remoteURL, archiveExt);
        this.localFile = localFile;
        this.model = model;
        this.reader = reader;
        this.noDataValue = model.getDescriptor().getNoDataValue();

        // open (download) the file now, as callers expect; a failure is reported by load()
        try {
            load();
        } catch (IOException e) {
            SystemUtils.LOG.warning(e.getMessage());
        }
    }

    /**
     * Makes sure the file is open.
     *
     * @return true if the tile can be sampled; false if the file does not exist on the server (no coverage)
     * @throws IOException if the file could not be downloaded or read
     */
    public boolean load() throws IOException {
        if (loaded != null) {
            return true;
        }
        return loadSynchronized();
    }

    private synchronized boolean loadSynchronized() throws IOException {
        if (disposed) {
            throw new IOException("Land cover tile " + getFileName() + " has been disposed");
        }
        if (loaded != null) {
            return true;
        }
        if (reader == null) {
            throw new IOException("No product reader for land cover file " + localFile);
        }
        // downloads and opens the file; sets 'loaded' through createContentFile. Within the retry delay of a failure
        // it does nothing: lastLoadError then still tells why
        getContentFile();
        if (loaded != null) {
            return true;
        }
        if (isRemoteFileMissing()) {
            if (!missingReported) {
                missingReported = true;
                SystemUtils.LOG.warning("Land cover file " + getFileName() + " is not available from the server; " +
                        "its area is returned as no-data");
            }
            return false;
        }
        final StringBuilder msg = new StringBuilder("Unable to read land cover file ").append(localFile);
        if (lastLoadError != null) {
            msg.append(": ").append(lastLoadError.getMessage());
        } else if (!localFile.exists()) {
            msg.append(": the file does not exist and could not be downloaded");
        }
        throw new IOException(msg.toString(), lastLoadError);
    }

    /** @return true if the file is open and can be sampled */
    public boolean isLoaded() {
        return loaded != null;
    }

    /** for tests: try again at once after a failure, without waiting for the retry delay */
    void retryNow() {
        forgetFailedAttempt();
    }

    protected DownloadableFile createContentFile(final File file) {
        Product product = null;
        try {
            product = reader.readProductNodes(file, null);
            if (product == null || product.getNumBands() == 0) {
                throw new IOException("no band found in " + file);
            }
            final GeoCoding geoCoding = product.getSceneGeoCoding();
            if (geoCoding == null || !geoCoding.canGetPixelPos()) {
                throw new IOException("no usable geocoding in " + file);
            }
            final Band band = product.getBandAt(0);
            loaded = new Loaded(product, band, geoCoding, invalidBits(band));
            lastLoadError = null;
            // the product is owned by this tile (see dispose), not by the content file
            return () -> { };
        } catch (Exception e) {
            // reported by load()
            lastLoadError = e;
            if (product != null) {
                product.dispose();
            } else {
                try {
                    reader.close();
                } catch (IOException ignored) {
                    // nothing more to release
                }
            }
            return null;
        }
    }

    private int[] invalidBits(final Band band) {
        final LandCoverModelDescriptor descriptor = model.getDescriptor();
        final double[] extra = descriptor.getInvalidValues();
        final int[] bits = new int[2 + (extra == null ? 0 : extra.length)];
        int n = 0;
        bits[n++] = Float.floatToIntBits((float) noDataValue);
        if (band.isNoDataValueUsed()) {
            bits[n++] = Float.floatToIntBits((float) band.getGeophysicalNoDataValue());
        }
        if (extra != null) {
            for (double v : extra) {
                bits[n++] = Float.floatToIntBits((float) v);
            }
        }
        return Arrays.copyOf(bits, n);
    }

    private static Storage storageOf(final Band band) {
        if (band.isScalingApplied()) {
            return Storage.FLOAT;
        }
        switch (band.getDataType()) {
            case ProductData.TYPE_INT8:
                return Storage.INT8;
            case ProductData.TYPE_UINT8:
                return Storage.UINT8;
            case ProductData.TYPE_INT16:
                return Storage.INT16;
            case ProductData.TYPE_UINT16:
                return Storage.UINT16;
            case ProductData.TYPE_INT32:
                return Storage.INT32;
            case ProductData.TYPE_UINT32:
                return Storage.UINT32;
            default:
                return Storage.FLOAT;
        }
    }

    private static int bytesPerSample(final Storage storage) {
        switch (storage) {
            case INT8:
            case UINT8:
                return 1;
            case INT16:
            case UINT16:
                return 2;
            default:
                return 4;
        }
    }

    /**
     * The extent of the raster from points along its border, with a margin. A raster that spans more than 180 degrees
     * of longitude (crosses the antimeridian or contains a pole) gets all longitudes and reaches the pole.
     *
     * @return lat min, lat max, lon min, lon max
     */
    static double[] bounds(final GeoCoding geoCoding, final int width, final int height) {
        double latMin = Double.MAX_VALUE, latMax = -Double.MAX_VALUE;
        double lonMin = Double.MAX_VALUE, lonMax = -Double.MAX_VALUE;
        final int n = BOUNDS_POINTS_PER_SIDE;
        final GeoPos g = new GeoPos();
        final PixelPos p = new PixelPos();
        for (int side = 0; side < 4; side++) {
            for (int i = 0; i <= n; i++) {
                final double t = (double) i / n;
                switch (side) {
                    case 0: p.setLocation(t * width, 0); break;
                    case 1: p.setLocation(width, t * height); break;
                    case 2: p.setLocation(t * width, height); break;
                    default: p.setLocation(0, t * height); break;
                }
                geoCoding.getGeoPos(p, g);
                if (!g.isValid()) {
                    return new double[]{-90, 90, -180, 180};   // can't tell: never skip the raster
                }
                final GeoPos pos = FileLandCoverModel.normalize(g);
                latMin = Math.min(latMin, pos.lat);
                latMax = Math.max(latMax, pos.lat);
                lonMin = Math.min(lonMin, pos.lon);
                lonMax = Math.max(lonMax, pos.lon);
            }
        }
        if (lonMax - lonMin > 180) {
            if (latMin + latMax > 0) {
                latMax = 90;
            } else {
                latMin = -90;
            }
            lonMin = -180;
            lonMax = 180;
        }
        // a pixel of margin and more: the border points are a polygon, the raster edges may bulge out
        final double latMargin = (latMax - latMin) * 0.02 + 1e-6;
        final double lonMargin = (lonMax - lonMin) * 0.02 + 1e-6;
        return new double[]{latMin - latMargin, latMax + latMargin, lonMin - lonMargin, lonMax + lonMargin};
    }

    /** @return the tile geocoding, or null while the file is not open */
    public GeoCoding getTileGeocoding() {
        final Loaded l = loaded;
        return l == null ? null : l.geoCoding;
    }

    public int getWidth() {
        final Loaded l = loaded;
        return l == null ? 0 : l.width;
    }

    public int getHeight() {
        final Loaded l = loaded;
        return l == null ? 0 : l.height;
    }

    /**
     * @return the descriptor's no-data value: what the models return for no-data samples
     */
    public double getNoDataValue() {
        return noDataValue;
    }

    /**
     * Finds the pixel of the tile at a geographical position.
     *
     * @param geoPos   the position, longitude in [-180, 180]
     * @param pixelPos receives the pixel position
     * @return true if the tile is open and the position falls inside it
     */
    public boolean getPixelPos(final GeoPos geoPos, final PixelPos pixelPos) {
        final Loaded l = loaded;
        if (l == null || !l.mayContain(geoPos)) {
            return false;
        }
        l.geoCoding.getPixelPos(geoPos, pixelPos);
        return pixelPos.isValid() && pixelPos.x >= 0 && pixelPos.y >= 0 && pixelPos.x < l.width && pixelPos.y < l.height;
    }

    /**
     * Checks that the file holds all of its data: a file cut short (e.g. by an interrupted download of an older
     * version) opens, as its header comes first, and the GeoTIFF reader returns zeros for the missing part. For a TIFF
     * the end of its last strip or tile must lie within the file; the last block of the raster must be readable.
     *
     * @throws IOException if the file is not open or its data is incomplete or unreadable
     */
    public void checkReadable() throws IOException {
        final Loaded l = loaded;
        if (l == null) {
            throw new IOException("Land cover file " + localFile + " is not open");
        }
        final String name = localFile.getName().toLowerCase(java.util.Locale.ROOT);
        if (name.endsWith(".tif") || name.endsWith(".tiff")) {
            final long end = tiffDataEnd(localFile);
            if (end > localFile.length()) {
                throw new IOException("Land cover file " + localFile + " is incomplete: its data ends at byte " + end +
                        ", the file has " + localFile.length());
            }
        }
        sample(l, l.width - 1, l.height - 1);
    }

    /**
     * @return where the data of the first image of a TIFF or BigTIFF ends (offset + byte count of its last strip or
     * tile), or 0 if the file has no strip or tile offsets
     */
    static long tiffDataEnd(final File file) throws IOException {
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(file, "r");
             java.nio.channels.FileChannel channel = raf.getChannel()) {
            final java.nio.ByteBuffer header = read(channel, 0, 16);
            final short order = header.getShort(0);
            if (order == 0x4949) {
                header.order(java.nio.ByteOrder.LITTLE_ENDIAN);
            } else if (order != 0x4D4D) {
                throw new IOException(file + " is not a TIFF file");
            }
            final boolean big = header.getShort(2) == 43;
            long ifd = big ? header.getLong(8) : header.getInt(4) & 0xFFFFFFFFL;
            final int countSize = big ? 8 : 2;
            final int entrySize = big ? 20 : 12;
            final java.nio.ByteBuffer countBuf = read(channel, ifd, countSize).order(header.order());
            final long n = big ? countBuf.getLong(0) : countBuf.getShort(0) & 0xFFFF;
            if (n < 0 || n > file.length() / entrySize) {
                throw new IOException(file + " has a damaged TIFF header: " + n + " tags");
            }
            final java.nio.ByteBuffer entries = read(channel, ifd + countSize, n * entrySize).order(header.order());
            long[] offsets = null;
            long[] counts = null;
            for (int i = 0; i < n; i++) {
                final int tag = entries.getShort(i * entrySize) & 0xFFFF;
                if (tag == 273 || tag == 324) {
                    offsets = values(channel, entries, i * entrySize, big);
                } else if (tag == 279 || tag == 325) {
                    counts = values(channel, entries, i * entrySize, big);
                }
            }
            long end = 0;
            if (offsets != null && counts != null) {
                for (int i = 0; i < Math.min(offsets.length, counts.length); i++) {
                    if (offsets[i] < 0 || counts[i] < 0 || offsets[i] + counts[i] < 0) {
                        throw new IOException(file + " has a damaged TIFF header: wrong data offset");
                    }
                    end = Math.max(end, offsets[i] + counts[i]);
                }
            }
            return end;
        } catch (java.nio.BufferUnderflowException | IndexOutOfBoundsException e) {
            throw new IOException(file + " has a damaged TIFF header", e);
        }
    }

    private static long[] values(final java.nio.channels.FileChannel channel, final java.nio.ByteBuffer entries,
                                 final int pos, final boolean big) throws IOException {
        final int type = entries.getShort(pos + 2) & 0xFFFF;
        final long count = big ? entries.getLong(pos + 4) : entries.getInt(pos + 4) & 0xFFFFFFFFL;
        final int size = type == 3 ? 2 : type == 16 ? 8 : 4;   // SHORT, LONG8, else LONG
        final int inline = big ? 8 : 4;
        final int valuePos = pos + (big ? 12 : 8);
        if (count < 0 || count > Integer.MAX_VALUE / size) {
            throw new IOException("TIFF tag with " + count + " values");
        }
        final java.nio.ByteBuffer buf;
        if (count * size <= inline) {
            buf = entries.duplicate().order(entries.order());
            buf.position(valuePos);
        } else {
            final long offset = big ? entries.getLong(valuePos) : entries.getInt(valuePos) & 0xFFFFFFFFL;
            buf = read(channel, offset, count * size).order(entries.order());
        }
        final long[] values = new long[(int) count];
        for (int i = 0; i < count; i++) {
            values[i] = size == 2 ? buf.getShort() & 0xFFFF : size == 8 ? buf.getLong() : buf.getInt() & 0xFFFFFFFFL;
        }
        return values;
    }

    private static java.nio.ByteBuffer read(final java.nio.channels.FileChannel channel, final long position,
                                            final long length) throws IOException {
        // checked before anything is allocated: a damaged header may give any position and length
        if (position < 0 || length > Integer.MAX_VALUE || length > channel.size() - position) {
            throw new IOException("TIFF header cut short or damaged");
        }
        final java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocate((int) length);
        while (buf.hasRemaining()) {
            if (channel.read(buf, position + buf.position()) < 0) {
                throw new IOException("TIFF header cut short");
            }
        }
        buf.flip();
        return buf;
    }

    public synchronized void dispose() {
        disposed = true;
        clearCache();
        final Loaded l = loaded;
        loaded = null;
        if (l != null) {
            l.product.dispose();
        }
        super.dispose();
    }

    public void clearCache() {
        blocks.clear();
    }

    /** for tests */
    void setMaxCachedBlocks(final int max) {
        maxBlocksOverride = Math.max(1, max);
    }

    /** for tests */
    int getCachedBlockCount() {
        return blocks.size();
    }

    /** for tests */
    boolean isBlockCached(final int x, final int y) {
        return blocks.containsKey(blockKey(x / BLOCK_SIZE, y / BLOCK_SIZE));
    }

    public boolean getSamples(final int[] x, final int[] y, final double[][] samples) throws Exception {
        final Loaded l = loaded;
        if (l == null) {
            throw new IOException("Land cover file " + localFile + " is not open" + (disposed ? " (disposed)" : ""));
        }
        boolean allValid = true;
        for (int i = 0; i < y.length; i++) {
            for (int j = 0; j < x.length; j++) {
                final float v = sample(l, x[j], y[i]);
                if (isInvalid(l, v)) {
                    samples[i][j] = Double.NaN;
                    allValid = false;
                } else {
                    samples[i][j] = v;
                }
            }
        }
        return allValid;
    }

    private static boolean isInvalid(final Loaded l, final float v) {
        if (Float.isNaN(v)) {
            return true;
        }
        final int b = Float.floatToIntBits(v);
        for (int invalid : l.invalidBits) {
            if (b == invalid) {
                return true;
            }
        }
        return false;
    }

    /** unique for any raster narrower than 2^16 blocks, and spread over the hash bits */
    private static long blockKey(final int bx, final int by) {
        return (long) by * 65_537L + bx;
    }

    private float sample(final Loaded l, final int x, final int y) throws IOException {
        final int bx = x / BLOCK_SIZE;
        final int by = y / BLOCK_SIZE;
        final long key = blockKey(bx, by);
        Block block = blocks.get(key);
        if (block == null) {
            try {
                block = blocks.computeIfAbsent(key, k -> new Block(readBlock(l, bx, by), l.storage, clock.incrementAndGet()));
            } catch (UncheckedIOException e) {
                throw e.getCause();
            }
            evict(l);
        } else {
            // not advanced while the same block is used again: no write per sample
            if (block.lastUse != clock.get()) {
                block.lastUse = clock.incrementAndGet();
            }
        }
        final int blockWidth = Math.min(BLOCK_SIZE, l.width - bx * BLOCK_SIZE);
        return block.get((y - by * BLOCK_SIZE) * blockWidth + (x - bx * BLOCK_SIZE));
    }

    /** drops the least recently used blocks above the budget (only after a block was read, not on every sample) */
    private void evict(final Loaded l) {
        final int override = maxBlocksOverride;
        final int max = override > 0 ? override : l.maxBlocks;
        if (blocks.size() <= max) {
            return;
        }
        synchronized (evictLock) {
            while (blocks.size() > max) {
                Long oldest = null;
                long oldestUse = Long.MAX_VALUE;
                for (Map.Entry<Long, Block> e : blocks.entrySet()) {
                    if (e.getValue().lastUse < oldestUse) {
                        oldestUse = e.getValue().lastUse;
                        oldest = e.getKey();
                    }
                }
                if (oldest == null) {
                    return;
                }
                blocks.remove(oldest);
            }
        }
    }

    private static Object readBlock(final Loaded l, final int bx, final int by) {
        final int x0 = bx * BLOCK_SIZE;
        final int y0 = by * BLOCK_SIZE;
        final int w = Math.min(BLOCK_SIZE, l.width - x0);
        final int h = Math.min(BLOCK_SIZE, l.height - y0);
        if (w <= 0 || h <= 0) {
            throw new UncheckedIOException(new IOException("Pixel block (" + bx + ", " + by + ") is outside the land cover raster"));
        }
        try {
            final Raster raster = l.band.getSourceImage().getData(new Rectangle(x0, y0, w, h));
            final int n = w * h;
            if (l.storage == Storage.FLOAT) {
                final float[] data = raster.getSamples(x0, y0, w, h, 0, new float[n]);
                if (l.band.isScalingApplied()) {
                    for (int i = 0; i < n; i++) {
                        data[i] = (float) l.band.scale(data[i]);
                    }
                }
                return data;
            }
            final int[] ints = raster.getSamples(x0, y0, w, h, 0, new int[n]);
            switch (l.storage) {
                case INT8:
                case UINT8: {
                    final byte[] data = new byte[n];
                    for (int i = 0; i < n; i++) data[i] = (byte) ints[i];
                    return data;
                }
                case INT16:
                case UINT16: {
                    final short[] data = new short[n];
                    for (int i = 0; i < n; i++) data[i] = (short) ints[i];
                    return data;
                }
                default:
                    return ints;
            }
        } catch (RuntimeException e) {
            throw new UncheckedIOException(new IOException("Unable to read land cover data of " +
                    l.product.getFileLocation() + ": " + e.getMessage(), e));
        }
    }
}
