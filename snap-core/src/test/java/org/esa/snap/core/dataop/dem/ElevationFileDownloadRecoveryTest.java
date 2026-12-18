package org.esa.snap.core.dataop.dem;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.net.ConnectException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class ElevationFileDownloadRecoveryTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void transientDownloadFailureIsRetriedBeforeBackingOff() throws Exception {
        final AtomicInteger attempts = new AtomicInteger();
        final ElevationFile file = new ElevationFile(new File(temporaryFolder.getRoot(), "tile.dat"), null) {
            @Override
            protected Boolean getRemoteFile() throws IOException {
                if (attempts.incrementAndGet() == 1) {
                    throw new RemoteDemAccess.HttpStatusException(503, "HTTP 503");
                }
                remoteFileExists = false; // second attempt: definitive "not found"
                return false;
            }
        };

        assertNull(file.getTile());
        assertEquals("one transient failure must be retried once", 2, attempts.get());
        assertNull(file.getTile());
        assertEquals("a tile known to be absent must not be requested again", 2, attempts.get());
    }

    @Test
    public void notFoundIsNotRetried() throws Exception {
        final AtomicInteger attempts = new AtomicInteger();
        final ElevationFile file = new ElevationFile(new File(temporaryFolder.getRoot(), "tile.dat"), null) {
            @Override
            protected Boolean getRemoteFile() {
                attempts.incrementAndGet();
                remoteFileExists = false;
                return false;
            }
        };

        assertNull(file.getTile());
        assertEquals(1, attempts.get());
    }

    @Test
    public void moveIntoPlaceKeepsIdenticalTargetThatIsInUse() throws Exception {
        final byte[] content = {1, 2, 3, 4, 5};
        final Path target = temporaryFolder.getRoot().toPath().resolve("tile.zip");
        final Path temp = temporaryFolder.getRoot().toPath().resolve("tile.zip.123.part");
        Files.write(target, content);
        Files.write(temp, content);

        // On Windows the open handle makes the replace fail; elsewhere the move succeeds. Either way the
        // target must end up holding the complete tile and no exception may escape.
        final boolean moved;
        try (RandomAccessFile ignored = new RandomAccessFile(target.toFile(), "r")) {
            moved = RemoteDemAccess.moveIntoPlace(temp, target);
        }
        if (isWindows()) {
            assertFalse("the in-use identical target must be kept", moved);
            assertTrue("the caller deletes the temp file", Files.exists(temp));
        }
        assertArrayEquals(content, Files.readAllBytes(target));
    }

    @Test
    public void moveIntoPlaceFailsWhenInUseTargetDiffers() throws Exception {
        final Path target = temporaryFolder.getRoot().toPath().resolve("tile.zip");
        final Path temp = temporaryFolder.getRoot().toPath().resolve("tile.zip.123.part");
        Files.write(target, new byte[]{9});
        Files.write(temp, new byte[]{1, 2, 3});

        try (RandomAccessFile ignored = new RandomAccessFile(target.toFile(), "r")) {
            if (isWindows()) {
                assertThrows(IOException.class, () -> RemoteDemAccess.moveIntoPlace(temp, target));
            } else {
                RemoteDemAccess.moveIntoPlace(temp, target);
                assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(target));
            }
        }
    }

    @After
    public void resetHostState() {
        RemoteDemAccess.resetForTests();
    }

    @Test
    public void givesUpAfterMaxFailedCyclesInsteadOfRetryingForever() throws Exception {
        final AtomicInteger attempts = new AtomicInteger();
        final ElevationFile file = new NoBackoffFile(new File(temporaryFolder.getRoot(), "tile.dat")) {
            @Override
            protected Boolean getRemoteFile() throws IOException {
                attempts.incrementAndGet();
                throw new RemoteDemAccess.HttpStatusException(403, "HTTP 403");
            }
        };

        for (int i = 0; i < 20; i++) {
            assertNull(file.getTile());
        }
        assertEquals("one attempt per cycle (403 is not retried), then give up",
                     ElevationFile.MAX_FAILED_REMOTE_CYCLES, attempts.get());
    }

    @Test
    public void connectivityFailureIsNotRetriedUnderTheLock() throws Exception {
        final AtomicInteger attempts = new AtomicInteger();
        final ElevationFile file = new ElevationFile(new File(temporaryFolder.getRoot(), "tile.dat"), null) {
            @Override
            protected Boolean getRemoteFile() throws IOException {
                attempts.incrementAndGet();
                throw new SocketTimeoutException("connect timed out");
            }
        };

        assertNull(file.getTile());
        assertEquals(1, attempts.get());
    }

    @Test
    public void unreadableCachedFileIsDownloadedAgainImmediately() throws Exception {
        final File local = temporaryFolder.newFile("tile.dat");
        Files.write(local.toPath(), new byte[]{1, 2, 3});
        final AtomicInteger downloads = new AtomicInteger();
        final ElevationFile file = new ElevationFile(local, null) {
            @Override
            protected void getLocalFile() throws IOException {
                throw new IOException("truncated");
            }

            @Override
            protected Boolean getRemoteFile() {
                downloads.incrementAndGet();
                return false;
            }
        };

        assertNull(file.getTile());
        assertEquals("the corrupt cached copy must be replaced in the same call, not after the backoff",
                     1, downloads.get());
    }

    @Test
    public void failureClassification() {
        assertTrue(RemoteDemAccess.isRetryable(new RemoteDemAccess.HttpStatusException(503, "")));
        assertTrue(RemoteDemAccess.isRetryable(new RemoteDemAccess.HttpStatusException(429, "")));
        assertTrue(RemoteDemAccess.isRetryable(new EOFException("truncated")));
        assertTrue(RemoteDemAccess.isRetryable(new IOException(new SocketException("Connection reset"))));
        assertFalse(RemoteDemAccess.isRetryable(new RemoteDemAccess.HttpStatusException(403, "")));
        assertFalse(RemoteDemAccess.isRetryable(new SocketTimeoutException("connect timed out")));
        assertFalse(RemoteDemAccess.isRetryable(new UnknownHostException("no.such.host")));
        assertFalse(RemoteDemAccess.isRetryable(new ConnectException("refused")));
        assertFalse(RemoteDemAccess.isRetryable(new IOException("unknown")));

        // a slow answer from a server that is up must not mark the host down for every other tile
        assertFalse(RemoteDemAccess.isConnectivityFailure(new SocketTimeoutException("Read timed out")));
        assertTrue(RemoteDemAccess.isConnectivityFailure(new SocketTimeoutException("Connect timed out")));
        // "Network is unreachable" is a plain SocketException on Windows
        assertTrue(RemoteDemAccess.isConnectivityFailure(new SocketException("Network is unreachable: getsockopt")));
        assertFalse(RemoteDemAccess.isRetryable(new SocketException("Network is unreachable: getsockopt")));

        // a cause chain that loops back on itself must not hang the classification
        final IOException a = new IOException("a");
        final IOException b = new IOException("b", a);
        a.initCause(b);
        assertFalse(RemoteDemAccess.isRetryable(a));
        assertFalse(RemoteDemAccess.isConnectivityFailure(a));
        assertFalse(RemoteDemAccess.isHostUnavailable(a));
    }

    @Test
    public void unreachableHostIsSkippedUntilItAnswersAgain() throws Exception {
        final URL url = new URL("https://dem.example.org/tiles/a.zip");
        RemoteDemAccess.checkHostAvailable(url);

        RemoteDemAccess.reportFailure(url, new UnknownHostException("dem.example.org"));
        final IOException skipped = assertThrows(IOException.class,
                () -> RemoteDemAccess.checkHostAvailable(new URL("https://dem.example.org/tiles/b.zip")));
        assertFalse("a skipped host must not be retried immediately", RemoteDemAccess.isRetryable(skipped));
        RemoteDemAccess.checkHostAvailable(new URL("https://other.example.org/c.zip"));

        RemoteDemAccess.reportSuccess(url);
        RemoteDemAccess.checkHostAvailable(url);
    }

    @Test
    public void serverErrorDoesNotMarkHostUnreachable() throws Exception {
        final URL url = new URL("https://dem.example.org/tiles/a.zip");
        RemoteDemAccess.reportFailure(url, new RemoteDemAccess.HttpStatusException(503, "HTTP 503"));
        RemoteDemAccess.checkHostAvailable(url);
    }

    @Test
    public void unreadableTileDataDeletesCachedFileAndDownloadsAgainAtMostTwice() throws Exception {
        final File local = temporaryFolder.newFile("tile.dat");
        Files.write(local.toPath(), new byte[]{1});
        final AtomicInteger downloads = new AtomicInteger();
        final ElevationFile file = new NoBackoffFile(local) {
            @Override
            protected void getLocalFile() {
                if (local.exists()) {
                    tile = new StubTile(); // header readable: only block reads fail
                }
            }

            @Override
            protected Boolean getRemoteFile() throws IOException {
                downloads.incrementAndGet();
                Files.write(local.toPath(), new byte[]{1});
                return true;
            }
        };

        ElevationTile current = file.getTile();
        assertEquals(0, downloads.get());
        for (int round = 1; round <= ElevationFile.MAX_DISCARDED_LOCAL_FILES; round++) {
            final ElevationTile failed = current;
            file.discardUnreadableLocalFile(failed, new IOException("truncated block"));
            assertTrue(failed.isDisposed());
            assertFalse("the unreadable cached file must be moved out of the way", local.exists());
            assertTrue("... and kept until a new copy is in place", badCopy(local).exists());
            current = file.getTile();
            assertEquals(round, downloads.get());
            assertFalse("the old copy goes once the new one is in place", badCopy(local).exists());

            // a late report about the replaced tile must not discard the fresh download
            file.discardUnreadableLocalFile(failed, new IOException("truncated block"));
            assertTrue(local.exists());
            assertFalse(current.isDisposed());
        }
        file.discardUnreadableLocalFile(current, new IOException("truncated block"));
        assertNull(file.getTile());
        assertEquals("a file that stays unreadable must not be downloaded forever",
                     ElevationFile.MAX_DISCARDED_LOCAL_FILES, downloads.get());
    }

    @Test
    public void failedRedownloadPutsTheCachedCopyBack() throws Exception {
        final File local = temporaryFolder.newFile("kept.dat");
        Files.write(local.toPath(), new byte[]{42});
        final AtomicInteger reads = new AtomicInteger();
        final ElevationFile file = new NoBackoffFile(local) {
            @Override
            protected void getLocalFile() {
                if (local.exists()) {
                    reads.incrementAndGet();
                    tile = new StubTile();
                }
            }

            @Override
            protected Boolean getRemoteFile() throws IOException {
                throw new java.net.UnknownHostException("offline");
            }
        };

        final ElevationTile first = file.getTile();
        file.discardUnreadableLocalFile(first, new IOException("transient read error on a network share"));
        // the download fails: the cached copy must come back instead of being lost
        assertNull(file.getTile());
        assertTrue("an offline re-download must not cost the cached file", local.exists());
        assertArrayEquals(new byte[]{42}, Files.readAllBytes(local.toPath()));
        assertFalse(badCopy(local).exists());
        assertNotNull("the cached copy is read again", file.getTile());
        assertEquals(2, reads.get());
    }

    /** A file whose read failed once was set aside; its download then behaves as {@code download}. */
    private ElevationFile setAsideAfterReadFailure(final File local, final ElevationFile file) throws Exception {
        Files.write(local.toPath(), new byte[]{42});
        final ElevationTile first = file.getTile();
        assertNotNull(first);
        file.discardUnreadableLocalFile(first, new IOException("transient read error"));
        assertTrue(badCopy(local).exists());
        return file;
    }

    private abstract static class CachedFile extends ElevationFile {
        private final File local;

        CachedFile(final File local) {
            super(local, null);
            this.local = local;
        }

        @Override
        protected void getLocalFile() {
            if (local.exists()) {
                tile = new StubTile();
            }
        }
    }

    @Test
    public void cancelledRedownloadPutsTheCachedCopyBack() throws Exception {
        final File local = new File(temporaryFolder.getRoot(), "cancel.dat");
        final ElevationFile file = setAsideAfterReadFailure(local, new CachedFile(local) {
            @Override
            protected Boolean getRemoteFile() {
                throw new java.util.concurrent.CancellationException("user cancelled");
            }
        });
        assertThrows(java.util.concurrent.CancellationException.class, file::getTile);
        assertTrue("a cancelled re-download must not cost the cached copy", local.exists());
        assertFalse(badCopy(local).exists());
    }

    @Test
    public void disposeWhileSetAsidePutsTheCachedCopyBack() throws Exception {
        final File local = new File(temporaryFolder.getRoot(), "dispose.dat");
        final ElevationFile file = setAsideAfterReadFailure(local, new CachedFile(local) {
            @Override
            protected Boolean getRemoteFile() {
                return true;
            }
        });
        file.dispose();
        assertTrue(local.exists());
        assertFalse(badCopy(local).exists());
    }

    @Test
    public void copyStrandedByAnEarlierSessionIsRecovered() throws Exception {
        final File local = new File(temporaryFolder.getRoot(), "stranded.dat");
        Files.write(badCopy(local).toPath(), new byte[]{42});
        final AtomicInteger downloads = new AtomicInteger();
        final ElevationFile file = new CachedFile(local) {
            @Override
            protected Boolean getRemoteFile() {
                downloads.incrementAndGet();
                return false;
            }
        };
        assertNotNull(file.getTile());
        assertTrue(local.exists());
        assertFalse(badCopy(local).exists());
        assertEquals(0, downloads.get());
    }

    @Test
    public void restoredCopyIsReadAgainWithoutWaitingForTheBackoff() throws Exception {
        final File local = new File(temporaryFolder.getRoot(), "backoff.dat");
        // the real one-minute backoff, not NoBackoffFile
        final ElevationFile file = setAsideAfterReadFailure(local, new CachedFile(local) {
            @Override
            protected Boolean getRemoteFile() throws IOException {
                throw new java.net.UnknownHostException("offline");
            }
        });
        assertNull("the re-download fails", file.getTile());
        assertNotNull("the restored copy must be read at once, not after the backoff", file.getTile());
    }

    @Test
    public void notFoundOnRedownloadKeepsTheCachedCopy() throws Exception {
        final File local = new File(temporaryFolder.getRoot(), "notfound.dat");
        final ElevationFile file = setAsideAfterReadFailure(local, new CachedFile(local) {
            @Override
            protected Boolean getRemoteFile() {
                tile = new StubTile(); // as Copernicus serves a no-data tile for a tile the server lacks
                remoteFileExists = false;
                return false;
            }
        });
        assertNotNull(file.getTile());
        assertTrue("an answer without a file (404) must not delete the cached copy", local.exists());
        assertFalse(badCopy(local).exists());
    }

    @Test
    public void programmingErrorFailsOnceWithoutDownloading() throws Exception {
        final File local = temporaryFolder.newFile("bug.dat");
        final AtomicInteger reads = new AtomicInteger();
        final AtomicInteger downloads = new AtomicInteger();
        final ElevationFile file = new NoBackoffFile(local) {
            @Override
            protected void getLocalFile() {
                reads.incrementAndGet();
                throw new NullPointerException("bug in createTile");
            }

            @Override
            protected Boolean getRemoteFile() {
                downloads.incrementAndGet();
                return true;
            }
        };
        for (int i = 0; i < 100; i++) {
            assertNull(file.getTile());
        }
        assertEquals(1, reads.get());
        assertEquals("downloading again cannot fix a bug", 0, downloads.get());
    }

    private static File badCopy(final File f) {
        return new File(f.getParentFile(), f.getName() + ".bad");
    }

    @Test
    public void readerRuntimeExceptionCountsAsFailureInsteadOfRepeatingPerSample() throws Exception {
        final File local = temporaryFolder.newFile("corrupt.dat");
        final AtomicInteger reads = new AtomicInteger();
        final ElevationFile file = new NoBackoffFile(local) {
            @Override
            protected void getLocalFile() {
                reads.incrementAndGet();
                throw new IllegalArgumentException("corrupt header");
            }

            @Override
            protected Boolean getRemoteFile() {
                return true; // downloads the same corrupt copy
            }
        };
        for (int i = 0; i < 100; i++) {
            assertNull(file.getTile());
        }
        assertTrue("reads must stop after the file gives up, not repeat per sample: " + reads.get(),
                   reads.get() <= 2 * ElevationFile.MAX_FAILED_REMOTE_CYCLES);
    }

    @Test
    public void localOnlyFileThatCrashesTheReaderIsReadOnce() throws Exception {
        final File local = temporaryFolder.newFile("local-only.dat");
        final AtomicInteger reads = new AtomicInteger();
        final ElevationFile file = new NoBackoffFile(local) {
            @Override
            protected void getLocalFile() {
                reads.incrementAndGet();
                throw new ArrayIndexOutOfBoundsException("corrupt");
            }

            @Override
            protected Boolean getRemoteFile() {
                remoteFileExists = false; // as the local-only DEMs (Aster, CDEM, SRTM1 grid) do
                return false;
            }
        };
        for (int i = 0; i < 100; i++) {
            assertNull(file.getTile());
        }
        assertEquals(1, reads.get());
    }

    @Test
    public void skippedAttemptsForADownHostDoNotUseUpAttemptsButTheDeadlineEndsThem() throws Exception {
        final File local = new File(temporaryFolder.getRoot(), "skipped.dat");
        final AtomicInteger calls = new AtomicInteger();
        final long[] giveUpAfter = {Long.MAX_VALUE};
        final ElevationFile file = new NoBackoffFile(local) {
            @Override
            protected Boolean getRemoteFile() throws IOException {
                calls.incrementAndGet();
                throw new RemoteDemAccess.HostUnavailableException("host down");
            }

            @Override
            protected long getGiveUpAfterNanos() {
                return giveUpAfter[0];
            }
        };
        for (int i = 0; i < 10; i++) {
            assertNull(file.getTile());
        }
        assertEquals("a down host must not make the tile give up after " + ElevationFile.MAX_FAILED_REMOTE_CYCLES
                             + " skipped attempts", 10, calls.get());

        giveUpAfter[0] = 0L;
        assertNull(file.getTile());
        final int atDeadline = calls.get();
        for (int i = 0; i < 10; i++) {
            assertNull(file.getTile());
        }
        assertEquals("past the deadline the tile must stop trying", atDeadline, calls.get());
    }

    private static final class StubTile implements ElevationTile {
        private volatile boolean disposed;

        @Override
        public void dispose() {
            disposed = true;
        }

        @Override
        public float getSample(final int pixelX, final int pixelY) {
            return 0f;
        }

        @Override
        public void clearCache() {
        }

        @Override
        public boolean isDisposed() {
            return disposed;
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().startsWith("windows");
    }

    private abstract static class NoBackoffFile extends ElevationFile {
        NoBackoffFile(File localFile) {
            super(localFile, null);
        }

        @Override
        protected long getFailureBackoffNanos() {
            return 0L;
        }
    }
}
