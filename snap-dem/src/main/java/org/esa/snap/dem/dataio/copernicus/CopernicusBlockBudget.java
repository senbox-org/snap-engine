package org.esa.snap.dem.dataio.copernicus;

import org.esa.snap.core.dataop.dem.ElevationModel;
import org.esa.snap.runtime.Config;

import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * Memory budget for the row blocks of all {@link CopernicusDirectElevationTile}s of one
 * {@link CopernicusElevationModel}.
 * <p>
 * Without it, a tile kept every block it had loaded until the tile itself was evicted, and the
 * only bound was the number of tiles: on a GRD terrain correction at a 2 GB heap the DEM held
 * 480 MB of blocks (36 blocks of 3600 x 1024 floats over 15 tiles) when the heap ran out.
 * <p>
 * Blocks are evicted by CLOCK (second chance): in load order, skipping and un-marking any block
 * read since it was last looked at. Evicting a block only clears its slot in the tile; the tile
 * stays open and reads the block again on its next touch, so eviction never invalidates a tile
 * another thread is reading.
 * <p>
 * Locking: tiles call in while holding their own lock; the budget never takes a tile's lock.
 */
public final class CopernicusBlockBudget {

    /** Megabytes of Copernicus DEM blocks to keep per DEM model; 0 or unset derives it from the heap. */
    public static final String MAX_CACHE_MB_KEY = "snap.dem.copernicus.maxCacheMB";

    static final long MIN_DEFAULT_BYTES = 128L << 20;
    static final long MAX_DEFAULT_BYTES = 1024L << 20;

    private static final class Entry {
        final CopernicusDirectElevationTile tile;
        final int block;
        final long bytes;

        Entry(final CopernicusDirectElevationTile tile, final int block, final long bytes) {
            this.tile = tile;
            this.block = block;
            this.bytes = bytes;
        }
    }

    private final long maxBytes;
    private final ArrayDeque<Entry> clock = new ArrayDeque<>();
    private long usedBytes;

    public CopernicusBlockBudget(final long maxBytes) {
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes must be positive: " + maxBytes);
        }
        this.maxBytes = maxBytes;
    }

    /**
     * The budget from {@link #MAX_CACHE_MB_KEY}, or, when that is unset or not positive, an eighth
     * of the maximum heap held between 128 MB and 1 GB: about 17 blocks of the 30 m DEM at a 2 GB
     * heap, and more than a whole scene's worth at the standard 12 GB heap.
     */
    static CopernicusBlockBudget fromPreferences() {
        final long mb = Config.instance().preferences().getLong(MAX_CACHE_MB_KEY, 0L);
        if (mb > 0) {
            final long cappedMb = Math.min(mb, Long.MAX_VALUE >>> 20);
            return new CopernicusBlockBudget(cappedMb << 20);
        }
        return new CopernicusBlockBudget(defaultMaxBytes(Runtime.getRuntime().maxMemory()));
    }

    static long defaultMaxBytes(final long maxHeapBytes) {
        return Math.max(MIN_DEFAULT_BYTES, Math.min(MAX_DEFAULT_BYTES, maxHeapBytes / 8));
    }

    /** The budget of a Copernicus DEM model, or {@code null} (no budget) for any other model. */
    static CopernicusBlockBudget of(final ElevationModel demModel) {
        return demModel instanceof CopernicusElevationModel
                ? ((CopernicusElevationModel) demModel).getBlockBudget() : null;
    }

    public long getMaxBytes() {
        return maxBytes;
    }

    public synchronized long getUsedBytes() {
        return usedBytes;
    }

    synchronized int getBlockCount() {
        return clock.size();
    }

    /**
     * Records a block the tile has just loaded and published, then evicts blocks until the budget
     * holds again. The block just loaded is never the one evicted, so a budget smaller than one
     * block still keeps the block in use.
     */
    synchronized void loaded(final CopernicusDirectElevationTile tile, final int block, final long bytes) {
        final Entry added = new Entry(tile, block, bytes);
        clock.addLast(added);
        usedBytes += bytes;
        // Two passes: the first clears every reference bit it skips, so the second finds a victim
        // unless readers keep re-marking blocks; then the budget is exceeded until the next load.
        int steps = 2 * clock.size();
        while (usedBytes > maxBytes && clock.size() > 1 && steps-- > 0) {
            final Entry e = clock.pollFirst();
            if (e == added || e.tile.takeReferenced(e.block)) {
                clock.addLast(e);
                continue;
            }
            e.tile.evictBlock(e.block);
            usedBytes -= e.bytes;
        }
    }

    /** Drops the bookkeeping for every block of a tile that has cleared its blocks itself. */
    synchronized void forget(final CopernicusDirectElevationTile tile) {
        for (Iterator<Entry> it = clock.iterator(); it.hasNext(); ) {
            final Entry e = it.next();
            if (e.tile == tile) {
                usedBytes -= e.bytes;
                it.remove();
            }
        }
    }
}
