package org.esa.snap.core.dataop.dem;

import com.bc.ceres.annotation.STTM;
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
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class ElevationFileDownloadRecoveryTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    @STTM("SNAP-4411")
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
    @STTM("SNAP-4411")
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
    @STTM("SNAP-4411")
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
    @STTM("SNAP-4411")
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
    @STTM("SNAP-4411")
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
            assertThrows(IOException.class, file::getTile);
        }
        assertEquals("one attempt per cycle (403 is not retried), then give up",
                     ElevationFile.MAX_FAILED_REMOTE_CYCLES, attempts.get());
    }

    @Test
    @STTM("SNAP-4411")
    public void connectivityFailureIsNotRetriedUnderTheLock() throws Exception {
        final AtomicInteger attempts = new AtomicInteger();
        final ElevationFile file = new ElevationFile(new File(temporaryFolder.getRoot(), "tile.dat"), null) {
            @Override
            protected Boolean getRemoteFile() throws IOException {
                attempts.incrementAndGet();
                throw new SocketTimeoutException("connect timed out");
            }
        };

        assertThrows(IOException.class, file::getTile);
        assertEquals(1, attempts.get());
    }

    @Test
    @STTM("SNAP-4411")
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

        assertThrows(IOException.class, file::getTile);
        assertEquals("the corrupt cached copy must be replaced in the same call, not after the backoff",
                     1, downloads.get());
    }

    @Test
    @STTM("SNAP-4411")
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
    @STTM("SNAP-4411")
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
    @STTM("SNAP-4411")
    public void unreachableHostIsTriedAgainWhenTheTimeIsOver() throws Exception {
        final URL url = new URL("https://dem.example.org/tiles/a.zip");
        RemoteDemAccess.hostUnavailableNanos = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(300);
        RemoteDemAccess.reportFailure(url, new UnknownHostException("dem.example.org"));
        assertThrows(IOException.class, () -> RemoteDemAccess.checkHostAvailable(url));
        Thread.sleep(400);
        RemoteDemAccess.checkHostAvailable(url);
    }

    @Test
    @STTM("SNAP-4411")
    public void failuresDuringTheBackoffAndAfterGivingUpAreErrorsWithTheirReason() throws Exception {
        for (boolean backoff : new boolean[]{true, false}) {
            final ElevationFile file = new ElevationFile(new File(temporaryFolder.getRoot(), "why.dat"), null) {
                @Override
                protected Boolean getRemoteFile() throws IOException {
                    throw new RemoteDemAccess.HttpStatusException(403, "HTTP 403");
                }

                @Override
                protected long getFailureBackoffNanos() {
                    return backoff ? Long.MAX_VALUE : 0L;
                }
            };
            for (int i = 0; i < 10; i++) {
                final IOException e = assertThrows(IOException.class, file::getTile);
                assertTrue(e.getMessage(), e.getMessage().contains("why.dat") && e.getMessage().contains("HTTP 403"));
            }
            file.dispose();
            assertNull("a disposed file has no tile", file.getTile());
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void unreadableDownloadIsReplacedByTheOldCopy() throws Exception {
        final File local = new File(temporaryFolder.getRoot(), "worse.dat");
        final boolean[] unreadable = {false};
        final ElevationFile file = setAsideAfterReadFailure(local, new CachedFile(local) {
            @Override
            protected void getLocalFile() {
                if (unreadable[0]) {
                    unreadable[0] = false;
                    throw new IllegalArgumentException("damaged download");
                }
                super.getLocalFile();
            }

            @Override
            protected Boolean getRemoteFile() throws IOException {
                Files.write(local.toPath(), new byte[]{0});
                unreadable[0] = true;
                return true;
            }
        });
        assertThrows(IOException.class, file::getTile);
        assertArrayEquals("the old copy, good but for one block, must win", new byte[]{42}, Files.readAllBytes(local.toPath()));
        assertNotNull(file.getTile());
    }

    @Test
    @STTM("SNAP-4411")
    public void disposeEndsARunningDownload() throws Exception {
        final java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
        final com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(200, 0);
            try (java.io.OutputStream os = exchange.getResponseBody()) {
                for (int i = 0; i < 600; i++) {   // one minute, unless the client leaves
                    os.write(new byte[1024]);
                    os.flush();
                    started.countDown();
                    Thread.sleep(100);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        final String url = "http://localhost:" + server.getAddress().getPort() + "/";
        final ElevationFile file = new NoBackoffFile(new File(temporaryFolder.getRoot(), "slow.dat")) {
            @Override
            protected Boolean getRemoteFile() throws IOException {
                return getRemoteHttpFile(url);
            }
        };
        final Thread loader = new Thread(() -> {
            try {
                file.getTile();
            } catch (IOException ignored) {
                // expected
            }
        });
        try {
            loader.start();
            assertTrue(started.await(20, java.util.concurrent.TimeUnit.SECONDS));
            final long start = System.nanoTime();
            file.dispose();
            assertTrue("dispose must not wait for the end of the download",
                       System.nanoTime() - start < java.util.concurrent.TimeUnit.SECONDS.toNanos(20));
            loader.join(20_000);
            assertFalse(loader.isAlive());
        } finally {
            server.stop(0);
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void serverErrorDoesNotMarkHostUnreachable() throws Exception {
        final URL url = new URL("https://dem.example.org/tiles/a.zip");
        RemoteDemAccess.reportFailure(url, new RemoteDemAccess.HttpStatusException(503, "HTTP 503"));
        RemoteDemAccess.checkHostAvailable(url);
    }

    @Test
    @STTM("SNAP-4411")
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
        assertSame("the blocks that can be read stay in use", current, file.getTile());
        assertFalse(current.isDisposed());
        assertTrue(local.exists());
        assertEquals("a file that stays unreadable must not be downloaded forever",
                     ElevationFile.MAX_DISCARDED_LOCAL_FILES, downloads.get());
    }

    @Test
    @STTM("SNAP-4411")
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
        assertThrows(IOException.class, file::getTile);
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
    @STTM("SNAP-4411")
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
    @STTM("SNAP-4411")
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
    @STTM("SNAP-4411")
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
    @STTM("SNAP-4411")
    public void restoredCopyIsReadAgainWithoutWaitingForTheBackoff() throws Exception {
        final File local = new File(temporaryFolder.getRoot(), "backoff.dat");
        // the real one-minute backoff, not NoBackoffFile
        final ElevationFile file = setAsideAfterReadFailure(local, new CachedFile(local) {
            @Override
            protected Boolean getRemoteFile() throws IOException {
                throw new java.net.UnknownHostException("offline");
            }
        });
        assertThrows("the re-download fails", IOException.class, file::getTile);
        assertNotNull("the restored copy must be read at once, not after the backoff", file.getTile());
    }

    @Test
    @STTM("SNAP-4411")
    public void notFoundOnRedownloadKeepsTheCachedCopy() throws Exception {
        final File local = new File(temporaryFolder.getRoot(), "notfound.dat");
        final ElevationTile noData = new StubTile();
        final ElevationFile file = setAsideAfterReadFailure(local, new CachedFile(local) {
            @Override
            protected Boolean getRemoteFile() {
                setMissingOnServer(noData); // as Copernicus does for a tile the server lacks
                return false;
            }
        });
        final ElevationTile served = file.getTile();
        assertNotNull(served);
        assertNotSame("one bad block must not turn the whole tile into no-data", noData, served);
        file.discardUnreadableLocalFile(served, new IOException("still damaged"));
        assertSame("there is nothing to download: the good blocks stay in use", served, file.getTile());
        assertTrue("an answer without a file (404) must not delete the cached copy", local.exists());
        assertFalse(badCopy(local).exists());
    }

    @Test
    @STTM("SNAP-4411")
    public void unreadableLocalFileThatTheServerLacksIsAnErrorNotNoData() throws Exception {
        final File local = temporaryFolder.newFile("own.dat");
        final ElevationFile file = new NoBackoffFile(local) {
            @Override
            protected void getLocalFile() throws IOException {
                throw new IOException("incomplete");
            }

            @Override
            protected Boolean getRemoteFile() {
                setMissingOnServer(new StubTile());
                return false;
            }
        };
        for (int i = 0; i < 3; i++) {
            final IOException e = assertThrows(IOException.class, file::getTile);
            assertTrue(e.getMessage(), e.getMessage().contains("incomplete"));
        }
        assertTrue(local.exists());
    }

    @Test
    @STTM("SNAP-4411")
    public void failedTransferWithoutAnExceptionIsNotTakenForNotFound() throws Exception {
        final File local = temporaryFolder.newFile("ftp.dat");
        final AtomicInteger downloads = new AtomicInteger();
        final ElevationFile file = new NoBackoffFile(local) {
            @Override
            protected void getLocalFile() throws IOException {
                if (downloads.get() < 2) {
                    throw new IOException("incomplete");
                }
                tile = new StubTile();
            }

            @Override
            protected Boolean getRemoteFile() {
                return downloads.incrementAndGet() == 2;   // as getRemoteFTPFile does
            }
        };
        assertThrows(IOException.class, file::getTile);
        assertNotNull("tried again", file.getTile());
        assertEquals(2, downloads.get());
    }

    @Test
    @STTM("SNAP-4411")
    public void damagedLocalFileIsNotForgottenAfterAFailedDownload() throws Exception {
        final File local = temporaryFolder.newFile("own2.dat");
        final AtomicInteger downloads = new AtomicInteger();
        final AtomicInteger repaired = new AtomicInteger();
        final ElevationFile file = new NoBackoffFile(local) {
            @Override
            protected void getLocalFile() throws IOException {
                if (repaired.get() == 0) {
                    throw new IOException("incomplete");
                }
                tile = new StubTile();
            }

            @Override
            protected Boolean getRemoteFile() throws IOException {
                if (downloads.incrementAndGet() == 1) {
                    throw new SocketTimeoutException("read timed out");
                }
                setMissingOnServer(new StubTile());
                return false;
            }
        };
        assertThrows(IOException.class, file::getTile);
        assertThrows("the server lacks the tile, but there is one", IOException.class, file::getTile);
        assertThrows(IOException.class, file::getTile);
        assertEquals(2, downloads.get());

        downloads.set(0);
        final ElevationFile other = new NoBackoffFile(local) {
            @Override
            protected void getLocalFile() throws IOException {
                if (repaired.get() == 0) {
                    throw new IOException("share not available");
                }
                tile = new StubTile();
            }

            @Override
            protected Boolean getRemoteFile() throws IOException {
                throw new SocketTimeoutException("read timed out");
            }
        };
        assertThrows(IOException.class, other::getTile);
        repaired.set(1);
        assertNotNull("a local file that can be read again is used", other.getTile());
    }

    @Test
    @STTM("SNAP-4411")
    public void tileLoadedByAnotherThreadAtTheEndOfTheBackoffIsNotMissing() throws Exception {
        final File local = temporaryFolder.newFile("race.dat");
        final AtomicInteger loads = new AtomicInteger();
        final java.util.concurrent.atomic.AtomicReference<Runnable> pause = new java.util.concurrent.atomic.AtomicReference<>();
        final java.util.concurrent.atomic.AtomicLong backoff = new java.util.concurrent.atomic.AtomicLong();
        final ElevationFile file = new ElevationFile(local, null) {
            @Override
            protected void getLocalFile() throws IOException {
                if (loads.incrementAndGet() == 1) {
                    throw new IOException("incomplete");
                }
                tile = new StubTile();
            }

            @Override
            protected Boolean getRemoteFile() throws IOException {
                throw new SocketTimeoutException("read timed out");
            }

            @Override
            protected long getFailureBackoffNanos() {
                final Runnable action = pause.getAndSet(null);
                if (action != null) {
                    action.run();   // this thread stops here, in the middle of its check
                    return Long.MAX_VALUE;
                }
                return backoff.get();
            }
        };
        assertThrows(IOException.class, file::getTile);
        pause.set(() -> {
            try {
                final Thread loader = new Thread(() -> {
                    try {
                        file.getTile();
                    } catch (IOException ignored) {
                        // seen below
                    }
                });
                loader.start();
                loader.join();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        assertThrows("not null, which means that there is no tile", IOException.class, file::getTile);
        assertEquals(2, loads.get());
        assertNotNull(file.getTile());
    }

    @Test
    @STTM("SNAP-4411")
    public void closingWhileTheNewCopyIsUnreadableKeepsTheOldOne() throws Exception {
        final File local = temporaryFolder.newFile("closing.dat");
        final java.util.concurrent.atomic.AtomicReference<ElevationFile> self = new java.util.concurrent.atomic.AtomicReference<>();
        final Thread closer = new Thread(() -> self.get().dispose());
        final ElevationFile file = new NoBackoffFile(local) {
            @Override
            protected void getLocalFile() throws IOException {
                if (Files.readAllBytes(local.toPath())[0] == 0) {
                    closer.start();
                    while (!isClosing()) {
                        Thread.onSpinWait();
                    }
                    throw new IOException("the new copy is unreadable");
                }
                tile = new StubTile();
            }

            @Override
            protected Boolean getRemoteFile() throws IOException {
                Files.write(local.toPath(), new byte[]{0});
                return true;
            }
        };
        self.set(file);
        setAsideAfterReadFailure(local, file);
        assertThrows(IOException.class, file::getTile);
        closer.join(20_000);
        assertArrayEquals(new byte[]{42}, Files.readAllBytes(local.toPath()));
        assertFalse(badCopy(local).exists());
    }

    @Test
    @STTM("SNAP-4411")
    public void damagedFileInUseElsewhereIsNotDownloadedAgainAndAgain() throws Exception {
        org.junit.Assume.assumeTrue(isWindows());   // elsewhere an open file can be renamed
        final File local = temporaryFolder.newFile("shared.dat");
        Files.write(local.toPath(), new byte[]{42});
        final AtomicInteger downloads = new AtomicInteger();
        final ElevationFile file = new CachedFile(local) {
            @Override
            protected Boolean getRemoteFile() {
                downloads.incrementAndGet();
                return true;   // kept the file in use, as moveIntoPlace does
            }

            @Override
            protected long getFailureBackoffNanos() {
                return 0L;
            }
        };
        try (RandomAccessFile ignored = new RandomAccessFile(local, "r")) {
            for (int i = 0; i < 25; i++) {
                file.discardUnreadableLocalFile(file.getTile(), new IOException("damaged block"));
            }
            assertNotNull(file.getTile());
        }
        assertEquals(0, downloads.get());
    }

    @Test
    @STTM("SNAP-4411")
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
            assertThrows(IOException.class, file::getTile);
        }
        assertEquals(1, reads.get());
        assertEquals("downloading again cannot fix a bug", 0, downloads.get());
    }

    private static File badCopy(final File f) {
        return new File(f.getParentFile(), f.getName() + ".bad");
    }

    @Test
    @STTM("SNAP-4411")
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
            assertThrows(IOException.class, file::getTile);
        }
        assertTrue("reads must stop after the file gives up, not repeat per sample: " + reads.get(),
                   reads.get() <= 2 * ElevationFile.MAX_FAILED_REMOTE_CYCLES);
    }

    @Test
    @STTM("SNAP-4411")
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
            assertThrows(IOException.class, file::getTile);
        }
        assertEquals(1, reads.get());
    }

    @Test
    @STTM("SNAP-4411")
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
            assertThrows(IOException.class, file::getTile);
        }
        assertEquals("a down host must not make the tile give up after " + ElevationFile.MAX_FAILED_REMOTE_CYCLES
                             + " skipped attempts", 10, calls.get());

        giveUpAfter[0] = 0L;
        assertThrows(IOException.class, file::getTile);
        final int atDeadline = calls.get();
        for (int i = 0; i < 10; i++) {
            assertThrows(IOException.class, file::getTile);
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
