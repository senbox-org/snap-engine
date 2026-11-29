package org.esa.snap.dem.dataio.copernicus;

import com.bc.ceres.annotation.STTM;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicIntegerArray;

import static org.junit.Assert.*;

/**
 * The row blocks of all Copernicus tiles of one model share a byte budget. Before it, a tile kept
 * every block it loaded for its whole life and only the tile count bounded DEM memory (480 MB of
 * blocks in a GRD terrain correction at a 2 GB heap). Eviction must never change a sample: an
 * evicted block is read again, and a reader holding a block keeps valid data.
 */
public class CopernicusBlockBudgetTest {

    private static final int W = 16;
    private static final int H = 80;
    private static final int ROWS = 8;                       // 10 blocks per tile
    private static final long BLOCK_BYTES = (long) W * ROWS * Float.BYTES;

    private static float value(int tile, int x, int y) {
        return tile * 1_000_000 + y * 1000 + x;
    }

    @Test
    @STTM("SNAP-4395")
    public void usedBytesStayWithinTheBudgetAcrossTiles() throws Exception {
        final CopernicusBlockBudget budget = new CopernicusBlockBudget(3 * BLOCK_BYTES);
        final Source s0 = new Source(0), s1 = new Source(1);
        final CopernicusDirectElevationTile t0 = tile(s0, budget), t1 = tile(s1, budget);
        for (int y = 0; y < H; y += ROWS) {
            assertEquals(value(0, 3, y), t0.getSample(3, y), 0f);
            assertTrue("after tile 0 row " + y + ": " + budget.getUsedBytes(), budget.getUsedBytes() <= budget.getMaxBytes());
            assertEquals(value(1, 5, y), t1.getSample(5, y), 0f);
            assertTrue("after tile 1 row " + y + ": " + budget.getUsedBytes(), budget.getUsedBytes() <= budget.getMaxBytes());
        }
        assertEquals(3, budget.getBlockCount());
        assertEquals(budget.getUsedBytes(), t0.getRetainedBytes() + t1.getRetainedBytes());
    }

    @Test
    @STTM("SNAP-4395")
    public void anEvictedBlockIsReadAgainWithTheSameValues() throws Exception {
        final CopernicusBlockBudget budget = new CopernicusBlockBudget(2 * BLOCK_BYTES);
        final Source s = new Source(0);
        final CopernicusDirectElevationTile t = tile(s, budget);
        assertEquals(value(0, 1, 0), t.getSample(1, 0), 0f);
        t.getSample(1, ROWS);
        t.getSample(1, 2 * ROWS);                            // evicts block 0
        assertEquals(1, s.reads.get(0));
        for (int x = 0; x < W; x++) {
            assertEquals(value(0, x, 2), t.getSample(x, 2), 0f);
        }
        assertEquals("block 0 was read a second time", 2, s.reads.get(0));
    }

    @Test
    @STTM("SNAP-4395")
    public void aBlockReadBetweenLoadsSurvivesEviction() throws Exception {
        final CopernicusBlockBudget budget = new CopernicusBlockBudget(3 * BLOCK_BYTES);
        final Source s = new Source(0);
        final CopernicusDirectElevationTile t = tile(s, budget);
        t.getSample(0, 0);
        for (int b = 1; b < H / ROWS; b++) {
            t.getSample(0, 0);                               // block 0 in steady use
            t.getSample(0, b * ROWS);                        // a new block each step
        }
        assertEquals("CLOCK gives the block in use its second chance", 1, s.reads.get(0));
        for (int b = 1; b < H / ROWS - 2; b++) {
            assertEquals(1, s.reads.get(b));
        }
    }

    @Test
    @STTM("SNAP-4395")
    public void aBudgetSmallerThanOneBlockStillServesEverySample() throws Exception {
        final CopernicusBlockBudget budget = new CopernicusBlockBudget(1);
        final CopernicusDirectElevationTile t = tile(new Source(0), budget);
        for (int y = 0; y < H; y++) {
            assertEquals(value(0, y % W, y), t.getSample(y % W, y), 0f);
            assertEquals(1, budget.getBlockCount());
        }
    }

    @Test
    @STTM("SNAP-4395")
    public void clearingOrDisposingATileReleasesItsShare() throws Exception {
        final CopernicusBlockBudget budget = new CopernicusBlockBudget(100 * BLOCK_BYTES);
        final CopernicusDirectElevationTile t0 = tile(new Source(0), budget);
        final Source s1 = new Source(1);
        final CopernicusDirectElevationTile t1 = tile(s1, budget);
        t0.getSample(0, 0);
        t0.getSample(0, ROWS);
        t1.getSample(0, 0);
        assertEquals(3 * BLOCK_BYTES, budget.getUsedBytes());
        t0.clearCache();
        assertEquals(BLOCK_BYTES, budget.getUsedBytes());
        t1.dispose();
        assertEquals(0, budget.getUsedBytes());
        assertEquals(0, budget.getBlockCount());
        assertTrue(s1.closed);
    }

    @Test
    @STTM("SNAP-4395")
    public void concurrentReadersWithATinyBudgetGetExactValues() throws Exception {
        final CopernicusBlockBudget budget = new CopernicusBlockBudget(2 * BLOCK_BYTES);
        final CopernicusDirectElevationTile[] tiles = {
                tile(new Source(0), budget), tile(new Source(1), budget), tile(new Source(2), budget)};
        final ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            final List<Future<Integer>> futures = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                final int seed = t;
                futures.add(pool.submit((Callable<Integer>) () -> {
                    int wrong = 0;
                    for (int k = 0; k < 50_000; k++) {
                        final int ti = (k + seed) % tiles.length;
                        final int x = (k * 7 + seed) % W;
                        final int y = (k * 13 + seed * 3) % H;
                        if (tiles[ti].getSample(x, y) != value(ti, x, y)) {
                            wrong++;
                        }
                    }
                    return wrong;
                }));
            }
            for (Future<Integer> f : futures) {
                assertEquals(0, (int) f.get(120, TimeUnit.SECONDS));
            }
            assertTrue("bounded: " + budget.getUsedBytes(), budget.getUsedBytes() <= 2 * BLOCK_BYTES + 8 * BLOCK_BYTES);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @STTM("SNAP-4395")
    public void theDefaultBudgetIsAnEighthOfTheHeapWithinLimits() {
        assertEquals(CopernicusBlockBudget.MIN_DEFAULT_BYTES, CopernicusBlockBudget.defaultMaxBytes(512L << 20));
        assertEquals(256L << 20, CopernicusBlockBudget.defaultMaxBytes(2048L << 20));
        assertEquals(CopernicusBlockBudget.MAX_DEFAULT_BYTES, CopernicusBlockBudget.defaultMaxBytes(12288L << 20));
    }

    @Test
    @STTM("SNAP-4395")
    public void theConfiguredBudgetWins() {
        final String key = CopernicusBlockBudget.MAX_CACHE_MB_KEY;
        final String old = System.getProperty(key);
        System.setProperty(key, "64");
        try {
            assertEquals(64L << 20, CopernicusBlockBudget.fromPreferences().getMaxBytes());
        } finally {
            if (old == null) {
                System.clearProperty(key);
            } else {
                System.setProperty(key, old);
            }
        }
    }

    @Test
    @STTM("SNAP-4395")
    public void aTileOfAnotherModelKeepsItsBlocks() throws Exception {
        assertNull(CopernicusBlockBudget.of(null));
        final Source s = new Source(0);
        final CopernicusDirectElevationTile t = new CopernicusDirectElevationTile(null, s, W, H, 0, 0, ROWS, false);
        for (int y = 0; y < H; y += ROWS) {
            t.getSample(0, y);
        }
        assertEquals((long) W * H * Float.BYTES, t.getRetainedBytes());
    }

    private static CopernicusDirectElevationTile tile(Source source, CopernicusBlockBudget budget) {
        return new CopernicusDirectElevationTile(null, source, W, H, 0, 0, ROWS, false, budget);
    }

    /** W x H heights with internal tiles of ROWS rows; counts reads per block. */
    private static final class Source implements CopernicusTileSource {
        private final int tile;
        final AtomicIntegerArray reads = new AtomicIntegerArray(H / ROWS);
        volatile boolean closed;

        Source(int tile) {
            this.tile = tile;
        }

        @Override public int getWidth() { return W; }
        @Override public int getHeight() { return H; }
        @Override public int getPreferredBlockHeight() { return ROWS; }

        @Override
        public float[] readRows(int y, int rowCount) {
            reads.incrementAndGet(y / ROWS);
            final float[] data = new float[W * rowCount];
            for (int r = 0; r < rowCount; r++) {
                for (int x = 0; x < W; x++) {
                    data[r * W + x] = value(tile, x, y + r);
                }
            }
            return data;
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}
