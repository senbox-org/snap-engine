package org.esa.snap.dem.dataio.copernicus;

import eu.esa.snap.core.util.ProgressMonitorContext;
import org.esa.snap.core.dataop.dem.ElevationModel;
import org.esa.snap.core.dataop.dem.ElevationTile;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.dem.dataio.GeoidModel;
import org.esa.snap.runtime.Config;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Consumer;
import java.util.logging.Level;


/**
 * Holds one Copernicus DEM tile, read straight from its GeoTIFF.
 * <p>
 * The tile is filled one row block at a time on first touch. Block height follows the source's
 * own internal tiling (1024 rows for the 30 m DEM, the whole image for the 90 m DEM): a partial
 * read of a tiled GeoTIFF decodes every internal tile it overlaps, so smaller blocks would repeat
 * that work, while larger ones would decode rows nobody asked for.
 * <p>
 * Loaded blocks count against the model's {@link CopernicusBlockBudget}, shared by all tiles of
 * one {@link CopernicusElevationModel}. When the budget is exceeded it drops the least recently
 * used blocks of any tile; a dropped block is simply read again on its next touch. Without a
 * budget (a tile built for another model, as in tests) blocks are kept for the life of the tile.
 * <p>
 * Reads of an already loaded block take no lock. Only the first touch of a block synchronizes,
 * which also serialises access to the single-threaded GeoTIFF reader underneath.
 */
public final class CopernicusDirectElevationTile implements ElevationTile {

    /**
     * Floor for the derived block height, so a strip-organised source that reports a handful of
     * rows per strip does not degenerate into thousands of tiny reads.
     */
    private static final int MIN_DERIVED_BLOCK_ROWS = 256;

    /** Retired in favour of per-block filling; warned about once if a user still has it set. */
    private static final String RETIRED_CACHE_BYTES_KEY = "snap.dem.copernicus.fullTileCacheMaxBytes";
    private static final String BLOCK_ROWS_KEY = "snap.dem.copernicus.blockRows";

    private static final AtomicBoolean RETIRED_KEY_WARNED = new AtomicBoolean();
    private static final AtomicBoolean OVERRIDE_ADJUSTED_WARNED = new AtomicBoolean();

    private final ElevationModel demModel;
    private final CopernicusTileSource source;
    private final int sourceWidth;
    private final int sourceHeight;
    private final int targetWidth;
    private final int targetHeight;
    private final int tileXIndex;
    private final int tileYIndex;
    private final int blockRows;
    private final boolean useDEMGravitationalModel;
    private final CopernicusBlockBudget budget;

    /** One entry per row block, published by {@link AtomicReferenceArray} once fully built. */
    private final AtomicReferenceArray<float[]> blocks;

    /** Per block: read since the budget last looked at it (the second chance of its CLOCK eviction). */
    private final AtomicIntegerArray referenced;

    private volatile boolean disposed;


    public CopernicusDirectElevationTile(final ElevationModel demModel, final CopernicusTileSource source,
                                         final int targetWidth, final int targetHeight,
                                         final int tileXIndex, final int tileYIndex) {
        this(demModel, source, targetWidth, targetHeight, tileXIndex, tileYIndex,
             readBlockRowsPreference(),
             Config.instance().preferences().getBoolean("snap.useDEMGravitationalModel", true));
    }

    private static int readBlockRowsPreference() {
        if (Config.instance().preferences().get(RETIRED_CACHE_BYTES_KEY, null) != null
                && RETIRED_KEY_WARNED.compareAndSet(false, true)) {
            SystemUtils.LOG.warning(RETIRED_CACHE_BYTES_KEY + " is no longer used and is being ignored."
                    + " Copernicus DEM tiles are now filled one aligned row block at a time. Bound total"
                    + " DEM memory with " + CopernicusBlockBudget.MAX_CACHE_MB_KEY + " instead.");
        }
        return Config.instance().preferences().getInt(BLOCK_ROWS_KEY, 0);
    }

    /**
     * @param blockRowsOverride rows to read per block, or 0 to derive it from the source's
     *                          internal tiling (the default, and the right choice for a COG).
     *                          A non-zero value is rounded up to a whole multiple of that
     *                          internal tile height - see {@link #alignUp}.
     */
    CopernicusDirectElevationTile(final ElevationModel demModel, final CopernicusTileSource source,
                                  final int targetWidth, final int targetHeight,
                                  final int tileXIndex, final int tileYIndex,
                                  final int blockRowsOverride, final boolean useDEMGravitationalModel) {
        this(demModel, source, targetWidth, targetHeight, tileXIndex, tileYIndex, blockRowsOverride,
             useDEMGravitationalModel, CopernicusBlockBudget.of(demModel));
    }

    /**
     * @param budget the block budget to count loaded blocks against, or {@code null} to keep every
     *               loaded block for the life of the tile
     */
    CopernicusDirectElevationTile(final ElevationModel demModel, final CopernicusTileSource source,
                                  final int targetWidth, final int targetHeight,
                                  final int tileXIndex, final int tileYIndex,
                                  final int blockRowsOverride, final boolean useDEMGravitationalModel,
                                  final CopernicusBlockBudget budget) {
        this.demModel = demModel;
        this.source = source;
        sourceWidth = source.getWidth();
        sourceHeight = source.getHeight();
        if (sourceWidth <= 0 || sourceHeight <= 0 || targetWidth <= 0 || targetHeight <= 0) {
            throw new IllegalArgumentException("Copernicus DEM tile dimensions must be positive: source="
                                                       + sourceWidth + "x" + sourceHeight + ", target="
                                                       + targetWidth + "x" + targetHeight);
        }
        this.targetWidth = targetWidth;
        this.targetHeight = targetHeight;
        this.tileXIndex = tileXIndex;
        this.tileYIndex = tileYIndex;
        this.useDEMGravitationalModel = useDEMGravitationalModel;
        this.budget = budget;
        this.blockRows = computeBlockRows(source, targetHeight, blockRowsOverride);
        final int numBlocks = (targetHeight + blockRows - 1) / blockRows;
        blocks = new AtomicReferenceArray<>(numBlocks);
        referenced = new AtomicIntegerArray(numBlocks);
        warnIfOverrideAdjusted(source, targetHeight, blockRowsOverride, blockRows);
    }

    private static int computeBlockRows(final CopernicusTileSource source, final int targetHeight,
                                        final int blockRowsOverride) {
        final int preferred = source.getPreferredBlockHeight();
        if (blockRowsOverride > 0) {
            // A source reporting 0 or 1 gives alignUp nothing to align to (every value is a
            // multiple of 1), so hold the override to the same floor the derived path uses
            // rather than letting a tiny block height through unchallenged.
            final int rows = preferred > 1 ? alignUp(blockRowsOverride, preferred)
                                           : Math.max(blockRowsOverride, MIN_DERIVED_BLOCK_ROWS);
            return Math.min(rows, targetHeight);
        }
        if (preferred <= 0) {
            return targetHeight;
        }
        int rows = preferred;
        if (rows < MIN_DERIVED_BLOCK_ROWS) {
            // whole multiples only, so blocks stay aligned to the source's internal tiling
            rows *= (MIN_DERIVED_BLOCK_ROWS + rows - 1) / rows;
        }
        return Math.min(rows, targetHeight);
    }

    /**
     * Rounds a requested block height up to a whole multiple of the source's internal tile
     * height. Reading fewer rows than that, or across its boundaries, makes the reader decode
     * the same internal tiles again for the next block, so an unaligned request is never
     * cheaper than the aligned one that contains it - it is the defect this class was reworked
     * to remove. The override therefore sets a floor, not an exact size.
     */
    private static int alignUp(final int rows, final int preferred) {
        if (preferred <= 0 || rows % preferred == 0) {
            return rows;
        }
        // in long arithmetic: rounding up a near-Integer.MAX_VALUE request (or aligning to a
        // near-Integer.MAX_VALUE tile height) overflows in int, and a negative block height
        // would size the blocks array to zero
        final long aligned = ((long) rows + preferred - 1) / preferred * preferred;
        return (int) Math.min(aligned, Integer.MAX_VALUE);
    }

    private static void warnIfOverrideAdjusted(final CopernicusTileSource source, final int targetHeight,
                                               final int blockRowsOverride, final int effectiveBlockRows) {
        if (blockRowsOverride <= 0 || effectiveBlockRows == blockRowsOverride
                || !OVERRIDE_ADJUSTED_WARNED.compareAndSet(false, true)) {
            return;
        }
        final int preferred = source.getPreferredBlockHeight();
        final String reason;
        if (effectiveBlockRows == targetHeight && blockRowsOverride > targetHeight) {
            reason = " is larger than the DEM tile (" + targetHeight + " rows)";
        } else if (preferred <= 1) {
            reason = " is below the minimum block height (" + MIN_DERIVED_BLOCK_ROWS + " rows)";
        } else {
            reason = " is not a whole multiple of the DEM GeoTIFF's internal tile height ("
                    + preferred + "), and a smaller read decodes the same internal tiles repeatedly";
        }
        SystemUtils.LOG.warning(BLOCK_ROWS_KEY + '=' + blockRowsOverride + reason
                + "; using " + effectiveBlockRows + " instead.");
    }


    @Override
    public void dispose() {
        // Marked before taking the monitor: BaseElevationModel re-reads any sample whose tile
        // reports disposed after the read, and an in-flight loadBlockAndGetSample will abort
        // before committing a dead block into the shared budget.
        disposed = true;
        synchronized (this) {
            if (blocksCleared) {
                return;
            }
            blocksCleared = true;
            clearCache();
            source.close();
        }
    }

    private boolean blocksCleared;

    @Override
    public float getSample(final int pixelX, final int pixelY) throws Exception {
        if (pixelX < 0 || pixelX >= targetWidth || pixelY < 0 || pixelY >= targetHeight) {
            throw new IndexOutOfBoundsException("Pixel (" + pixelX + ", " + pixelY + ") outside "
                                                        + targetWidth + "x" + targetHeight);
        }
        final int blockIndex = pixelY / blockRows;
        final float[] block = blocks.get(blockIndex);
        if (block != null) {
            // Loaded blocks are immutable, so this needs no lock, and a thread holding the block
            // reads valid data even if the budget drops the block or the tile is disposed right
            // after. The reference bit is written only when it is clear, so a block in steady use
            // costs one read here, not a write per sample.
            if (budget != null && referenced.get(blockIndex) == 0) {
                referenced.lazySet(blockIndex, 1);
            }
            return block[(pixelY - blockIndex * blockRows) * targetWidth + pixelX];
        }
        return loadBlockAndGetSample(blockIndex, pixelX, pixelY);
    }

    /**
     * Receives failures to read the tile's own data from its source while the tile is not disposed (after
     * {@value #READ_ATTEMPTS} attempts), i.e. a cached
     * file whose header is valid but whose data is corrupt. Other failures of a block load (the geoid,
     * cancellation) are not passed on. Called without this tile's lock held.
     */
    public void setReadFailureHandler(final Consumer<Exception> handler) {
        this.readFailureHandler = handler;
    }

    private volatile Consumer<Exception> readFailureHandler;

    // A single failed read can be transient (network share, antivirus lock): the read is repeated at once, so that
    // also a run that stops at its first error gets the file repaired
    static final int READ_ATTEMPTS = 2;
    private static final long READ_RETRY_DELAY_MILLIS = 200;
    // A block that failed is not read again for this long: the tile may stay in use for its other blocks
    private static final long FAILED_BLOCK_NANOS = TimeUnit.MINUTES.toNanos(1);
    private final Map<Integer, FailedBlock> failedBlocks = new ConcurrentHashMap<>();

    private static final class FailedBlock {
        final Exception failure;
        final long nanos = System.nanoTime();

        FailedBlock(final Exception failure) {
            this.failure = failure;
        }
    }

    /** A failure of {@code source.readRows}: the cached file itself cannot be read. */
    static final class UnreadableTileDataException extends IOException {
        UnreadableTileDataException(final Exception cause) {
            super("Unreadable Copernicus DEM tile data: " + cause, cause);
        }
    }

    private float loadBlockAndGetSample(final int blockIndex, final int pixelX, final int pixelY) throws Exception {
        final FailedBlock failed = failedBlocks.get(blockIndex);
        if (failed != null) {
            if (System.nanoTime() - failed.nanos < FAILED_BLOCK_NANOS) {
                throw failed.failure;
            }
            failedBlocks.remove(blockIndex, failed);
        }
        if (useDEMGravitationalModel) {
            // may download the geoid grid: not while holding this tile's lock, for which an eviction would wait
            CopernicusElevationModel.geoidOf(demModel);
        }
        try {
            return loadBlockAndGetSampleLocked(blockIndex, pixelX, pixelY);
        } catch (NullPointerException | ClassCastException e) {
            if (!disposed && failedBlocks.put(blockIndex, new FailedBlock(e)) == null) {
                SystemUtils.LOG.log(Level.SEVERE, "Copernicus DEM tile " + tileXIndex + '/' + tileYIndex + " cannot be read", e);
            }
            throw e;
        } catch (UnreadableTileDataException e) {
            final Consumer<Exception> handler = readFailureHandler;
            // threads that waited for the lock fail with the same error; only the first reports it
            if (!disposed && failedBlocks.put(blockIndex, new FailedBlock(e)) == null && handler != null) {
                // outside the tile lock: the handler takes its ElevationFile's lock, which in turn
                // disposes tiles (file lock, then tile lock)
                handler.accept(e);
            }
            throw e;
        }
    }

    private synchronized float loadBlockAndGetSampleLocked(final int blockIndex, final int pixelX, final int pixelY)
            throws Exception {
        if (disposed) {
            throw new IllegalStateException("Copernicus DEM tile has been disposed");
        }
        float[] block = blocks.get(blockIndex);
        if (block == null) {
            final FailedBlock failed = failedBlocks.get(blockIndex);
            if (failed != null) {
                throw failed.failure;   // another thread failed while this one waited for the lock
            }
            final int blockStartY = blockIndex * blockRows;
            block = loadRows(blockStartY, Math.min(blockRows, targetHeight - blockStartY));
            if (disposed) {
                throw new IllegalStateException("Copernicus DEM tile has been disposed");
            }
            blocks.set(blockIndex, block);
            referenced.set(blockIndex, 0);
            if (budget != null) {
                // Lock order is always tile, then budget; the budget never takes a tile's lock.
                budget.loaded(this, blockIndex, (long) block.length * Float.BYTES);
            }
            if (SystemUtils.LOG.isLoggable(Level.FINE)) {
                SystemUtils.LOG.fine("Copernicus DEM tile " + tileXIndex + '/' + tileYIndex
                        + ": loaded rows " + blockStartY + ".." + (blockStartY + block.length / targetWidth - 1)
                        + ", now retaining " + (getRetainedBytes() >> 20) + " MiB of "
                        + ((long) targetWidth * targetHeight * Float.BYTES >> 20) + " MiB");
            }
        }
        return block[(pixelY - blockIndex * blockRows) * targetWidth + pixelX];
    }

    /**
     * Called by the budget, under the budget's lock and without this tile's: whether the block
     * was read since the last call, clearing the mark. A block not read again gets evicted.
     */
    boolean takeReferenced(final int blockIndex) {
        return referenced.getAndSet(blockIndex, 0) != 0;
    }

    /**
     * Called by the budget, under the budget's lock and without this tile's: drops the block. A
     * reader that already holds the array keeps valid data; the next touch reads it again.
     */
    void evictBlock(final int blockIndex) {
        blocks.set(blockIndex, null);
    }

    @Override
    public synchronized void clearCache() {
        for (int i = 0; i < blocks.length(); i++) {
            blocks.set(i, null);
            referenced.set(i, 0);
        }
        failedBlocks.clear();
        if (budget != null) {
            budget.forget(this);
        }
    }

    @Override
    public boolean isDisposed() {
        return disposed;
    }

    int getBlockRows() {
        return blockRows;
    }

    /**
     * Bytes currently held by loaded blocks. A tile retains only the blocks it has been asked
     * for, so this is well below the whole-tile figure for a product that overlaps part of a
     * tile. Package-private: the tests pin the trailing block's real height with it, and the
     * FINE log line emitted on each block load reports it.
     */
    long getRetainedBytes() {
        long total = 0;
        for (int i = 0; i < blocks.length(); i++) {
            final float[] block = blocks.get(i);
            if (block != null) {
                total += (long) block.length * Float.BYTES;
            }
        }
        return total;
    }

    private float[] readSourceRows(final int startY, final int rows) throws IOException {
        for (int attempt = 1; ; attempt++) {
            try {
                return source.readRows(startY, rows);
            } catch (CancellationException | NullPointerException | ClassCastException e) {
                throw e;
            } catch (IOException | RuntimeException e) {
                if (disposed || attempt >= READ_ATTEMPTS) {
                    throw e;
                }
                try {
                    Thread.sleep(READ_RETRY_DELAY_MILLIS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    private float[] loadRows(final int targetStartY, final int rows) throws Exception {
        ProgressMonitorContext.checkCanceled();
        final int sourceStartY = Math.min(targetStartY, sourceHeight - 1);
        final int sourceRows = Math.max(1, Math.min(rows, sourceHeight - sourceStartY));
        // the geoid first: failing to load it says nothing about this tile's file
        final GeoidModel egm = useDEMGravitationalModel ? CopernicusElevationModel.geoidOf(demModel) : null;
        final float[] sourceRowsData;
        try {
            sourceRowsData = readSourceRows(sourceStartY, sourceRows);
        } catch (CancellationException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            if (disposed || e instanceof NullPointerException || e instanceof ClassCastException) {
                // the source was closed under the read, or a bug: neither is a sign of a bad file
                throw e;
            }
            throw new UnreadableTileDataException(e);
        }

        final double[][] workspace = useDEMGravitationalModel ? new double[4][4] : null;
        final double noDataValue = (demModel != null && demModel.getDescriptor() != null)
                ? demModel.getDescriptor().getNoDataValue()
                : Double.NaN;

        final float[] targetRows;
        if (sourceWidth == targetWidth && sourceRows == rows) {
            // 1:1 resolution (all tiles between 50S and 50N): modify in-place without extra copy or
            // horizontal resampling, avoiding both a 14.7 MB transient spike and 0.0 * NaN corruption.
            targetRows = sourceRowsData;
            if (useDEMGravitationalModel) {
                for (int row = 0; row < rows; row++) {
                    if ((row & 31) == 0) {
                        ProgressMonitorContext.checkCanceled();
                    }
                    addGravitationalModel(targetStartY + row, targetRows, row * targetWidth, egm, workspace, noDataValue);
                }
            }
            return targetRows;
        }

        targetRows = new float[targetWidth * rows];
        final double upSamplingFactor = (double) targetWidth / (double) sourceWidth;

        for (int row = 0; row < rows; row++) {
            if ((row & 31) == 0) {
                ProgressMonitorContext.checkCanceled();
            }
            final int sourceRow = Math.min(row, sourceRows - 1);
            final int sourceOffset = sourceRow * sourceWidth;
            final int targetOffset = row * targetWidth;
            if (sourceWidth == targetWidth) {
                System.arraycopy(sourceRowsData, sourceOffset, targetRows, targetOffset, targetWidth);
            } else {
                for (int x = 0; x < targetWidth; x++) {
                    final double sourceX = x / upSamplingFactor;
                    final int sx0 = Math.min((int) sourceX, sourceWidth - 1);
                    final int sx1 = Math.min(sx0 + 1, sourceWidth - 1);
                    final double mu = sourceX - sx0;
                    final float sv0 = sourceRowsData[sourceOffset + sx0];
                    if (mu == 0.0 || sx0 == sx1) {
                        targetRows[targetOffset + x] = sv0;
                    } else {
                        final float sv1 = sourceRowsData[sourceOffset + sx1];
                        final boolean valid0 = !Float.isNaN(sv0);
                        final boolean valid1 = !Float.isNaN(sv1);
                        if (valid0 && valid1) {
                            targetRows[targetOffset + x] = (float) ((1.0 - mu) * sv0 + mu * sv1);
                        } else if (!valid0 && !valid1) {
                            targetRows[targetOffset + x] = Float.NaN;
                        } else {
                            // Do not smear NaN into adjacent valid terrain: pick nearest sample.
                            targetRows[targetOffset + x] = mu < 0.5 ? sv0 : sv1;
                        }
                    }
                }
            }
            if (useDEMGravitationalModel) {
                addGravitationalModel(targetStartY + row, targetRows, targetOffset, egm, workspace, noDataValue);
            }
        }
        return targetRows;
    }

    private void addGravitationalModel(final int localY, final float[] targetRows, final int targetOffset,
                                       final GeoidModel egm, final double[][] workspace, final double noDataValue) {
        final double lat = 90.0 - tileYIndex - (double) localY / (double) targetHeight;
        final double lon0 = tileXIndex - 180.0;
        final double lonStep = 1.0 / (double) targetWidth;
        for (int x = 0; x < targetWidth; x++) {
            final float h = targetRows[targetOffset + x];
            if (!Float.isNaN(h) && h != noDataValue) {
                float ellipsoidal = h + egm.getEGM(lat, lon0 + x * lonStep, workspace);
                if (noDataValue == 0.0 && ellipsoidal == 0.0f) {
                    // Valid land whose H + N happens to round to 0.0f must not collide with NO_DATA_VALUE (0.0)
                    ellipsoidal = Float.MIN_VALUE;
                }
                targetRows[targetOffset + x] = ellipsoidal;
            }
        }
    }
}
