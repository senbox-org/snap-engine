package org.esa.snap.engine_utilities.download;

import com.bc.ceres.annotation.STTM;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

/**
 * DownloadableContentImpl against a local HTTP server: failed downloads must not be recorded as done, a missing zip
 * entry must not leave an empty cache file, redirects and error codes are handled.
 */
public class DownloadableContentTest {

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    private HttpServer server;
    private String base;
    private final AtomicInteger tileRequests = new AtomicInteger();
    private final AtomicInteger versionRequests = new AtomicInteger();
    private final AtomicInteger loopRequests = new AtomicInteger();
    /** the cache folders the tests extract into (inside the real SNAP cache): removed after each test */
    private final List<File> cacheFolders = new ArrayList<>();
    private volatile int tileStatus = 500;
    private byte[] tileZip;

    private static byte[] zip(final String entry, final String content) throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(bytes)) {
            out.putNextEntry(new ZipEntry(entry));
            out.write(content.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        return bytes.toByteArray();
    }

    @Before
    public void startServer() throws IOException {
        tileZip = zip("tile.dat", "TILE");
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/data/remote_contentVersion.txt", ex -> {
            versionRequests.incrementAndGet();
            final byte[] b = "tile.zip=2\n".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(b);
            }
        });
        server.createContext("/data/tile.zip", ex -> {
            tileRequests.incrementAndGet();
            if (tileStatus != 200) {
                ex.sendResponseHeaders(tileStatus, -1);
                ex.close();
                return;
            }
            ex.sendResponseHeaders(200, tileZip.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(tileZip);
            }
        });
        server.createContext("/loop/", ex -> {
            loopRequests.incrementAndGet();
            ex.getResponseHeaders().add("Location", ex.getRequestURI().getPath());
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.createContext("/tofile/", ex -> {
            ex.getResponseHeaders().add("Location", tmp.getRoot().toURI().toString() + "secret.txt");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.createContext("/old/", ex -> {
            ex.getResponseHeaders().add("Location", "/data/" + ex.getRequestURI().getPath().substring("/old/".length()));
            ex.sendResponseHeaders(301, -1);
            ex.close();
        });
        server.start();
        base = "http://" + server.getAddress().getHostString() + ':' + server.getAddress().getPort();
    }

    @After
    public void stopServer() {
        server.stop(0);
        for (File folder : cacheFolders) {
            final File[] files = folder.listFiles();
            if (files != null) {
                for (File f : files) {
                    f.delete();
                }
            }
            folder.delete();
        }
    }

    private File contentFolder(final String name) throws IOException {
        final File dir = tmp.newFolder(name);
        cacheFolders.add(DownloadableContentImpl.cacheFolderFor(new File(dir, "x")));
        return dir;
    }

    private static class Content extends DownloadableContentImpl {
        private final boolean readable;

        Content(final File localFile, final URL remote) {
            this(localFile, remote, true);
        }

        Content(final File localFile, final URL remote, final boolean readable) {
            super(localFile, remote, ".zip");
            this.readable = readable;
        }

        @Override
        protected DownloadableFile createContentFile(final File dataFile) {
            if (!readable) {
                return null;   // e.g. a tile the reader cannot open
            }
            return new DownloadableFile() {
                @Override
                public void dispose() {
                }

                @Override
                public String toString() {
                    return dataFile.getPath();
                }
            };
        }
    }

    @Test
    public void testFailedDownloadIsNotRecordedAndIsRetried() throws Exception {
        final File dir = contentFolder("auxdata1");
        final File local = new File(dir, "tile.dat");

        tileStatus = 500;
        assertNull(new Content(local, new URL(base + "/data/")).getContentFile());
        assertFalse("no version may be recorded for a failed download", new File(dir, "contentVersion.txt").exists());
        assertFalse(new File(dir, "tile.zip").exists());

        // the server recovers: a new instance downloads it
        tileStatus = 200;
        final DownloadableFile file = new Content(local, new URL(base + "/data/")).getContentFile();
        assertNotNull(file);
        assertTrue(new File(dir, "contentVersion.txt").exists());
        assertEquals("TILE", new String(Files.readAllBytes(new File(file.toString()).toPath()), StandardCharsets.UTF_8));
    }

    @Test
    public void testNotFoundIsNotRetriedByTheSameInstance() throws Exception {
        final File dir = contentFolder("aux404");
        tileStatus = 404;
        final Content content = new Content(new File(dir, "tile.dat"), new URL(base + "/data/"));
        assertNull(content.getContentFile());
        final int requests = tileRequests.get();
        assertNull(content.getContentFile());
        assertEquals(requests, tileRequests.get());
    }

    @Test
    @STTM("SNAP-4411")
    public void testFailedFtpConnectionIsNotAMissingFile() throws Exception {
        final File dir = contentFolder("auxFtp");
        // the host name can't be resolved
        final Content content = new Content(new File(dir, "tile.dat"), new URL("ftp://no-such-host.invalid/data/"));
        for (int i = 0; i < 2; i++) {
            assertNull(content.getContentFile());
            assertFalse("nobody said that the file does not exist", content.isRemoteFileMissing());
            content.forgetFailedAttempt();
        }
        tileStatus = 404;
        final Content missing = new Content(new File(dir, "tile.dat"), new URL(base + "/data/"));
        assertNull(missing.getContentFile());
        assertTrue(missing.isRemoteFileMissing());
    }

    @Test
    public void testMissingZipEntryLeavesNoCacheFileAndKeepsTheZip() throws Exception {
        final File dir = contentFolder("auxEntry");
        final File localZip = new File(dir, "other.zip");
        Files.write(localZip.toPath(), zip("something-else.dat", "X"));
        final File local = new File(dir, "other.dat");
        assertNull(new Content(local, null).getContentFile());
        assertTrue("a zip that was already there must not be deleted", localZip.isFile());
        assertFalse(new File(DownloadableContentImpl.cacheFolderFor(local), "other.dat").exists());
    }

    @Test
    public void testUnreadableLocalZipIsRenamedNotDeleted() throws Exception {
        final File dir = contentFolder("auxCorrupt");
        final File localZip = new File(dir, "bad.zip");
        Files.write(localZip.toPath(), new byte[]{1, 2, 3});
        assertNull(new Content(new File(dir, "bad.dat"), null).getContentFile());
        assertTrue(new File(dir, "bad.zip.corrupt").isFile());
    }

    @Test
    public void testRedirectIsFollowedAndErrorsAreReported() throws Exception {
        tileStatus = 200;
        final File dir = tmp.newFolder("redirect");
        final File f = DownloadableContentImpl.downloadFile(new URL(base + "/old/tile.zip"), new File(dir, "tile.zip"));
        assertArrayEquals("the redirect page used to be saved as the file", tileZip, Files.readAllBytes(f.toPath()));

        tileStatus = 404;
        try {
            DownloadableContentImpl.downloadFile(new URL(base + "/data/tile.zip"), new File(dir, "tile.zip"));
            fail();
        } catch (FileNotFoundException expected) {
            // ok
        }
        tileStatus = 503;
        try {
            DownloadableContentImpl.downloadFile(new URL(base + "/data/tile.zip"), new File(dir, "tile.zip"));
            fail();
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("503"));
        }
    }

    @Test
    public void testRecordedVersionWithoutArchiveIsDownloadedAgain() throws Exception {
        final File dir = contentFolder("auxdata2");
        final File local = new File(dir, "tile.dat");
        tileStatus = 200;
        assertNotNull(new Content(local, new URL(base + "/data/")).getContentFile());
        // the archive goes away (discarded as unreadable, renamed, deleted) while contentVersion.txt still says 2
        assertTrue(new File(dir, "tile.zip").delete() || !new File(dir, "tile.zip").exists());
        assertTrue(local.delete() || !local.exists());
        new File(DownloadableContentImpl.cacheFolderFor(local), "tile.dat").delete();
        final int before = tileRequests.get();
        assertNotNull("the file must be fetched again", new Content(local, new URL(base + "/data/")).getContentFile());
        assertEquals(before + 1, tileRequests.get());
    }
    @Test
    public void testUnusableArchiveIsNotDownloadedAgainForEveryCall() throws Exception {
        final File dir = contentFolder("auxBadRemote");
        tileStatus = 200;
        tileZip = new byte[]{1, 2, 3, 4};   // downloads fine, but is no zip
        final Content content = new Content(new File(dir, "tile.dat"), new URL(base + "/data/"));
        for (int i = 0; i < 20; i++) {
            assertNull(content.getContentFile());
        }
        assertEquals("one download, not one per call (per pixel for land cover)", 1, tileRequests.get());
        assertFalse("an archive this instance downloaded is deleted when unreadable", new File(dir, "tile.zip").exists());
        assertFalse(new File(dir, "tile.zip.corrupt").exists());
    }

    @Test
    public void testUnreadableContentIsNotCheckedAgainForEveryCall() throws Exception {
        final File dir = contentFolder("auxUnreadable");
        tileStatus = 200;
        final Content content = new Content(new File(dir, "tile.dat"), new URL(base + "/data/"), false);
        for (int i = 0; i < 20; i++) {
            assertNull(content.getContentFile());
        }
        assertEquals(1, tileRequests.get());
        assertEquals("the remote version is fetched once, not once per call", 1, versionRequests.get());
    }

    @Test
    public void testRemoteFolderWithoutTrailingSlash() throws Exception {
        // the shipped DORIS/PRARE paths had no trailing '/': ".../vor" + "2008.zip" asked for ".../vor2008.zip"
        assertEquals("https://h/a/vor/", DownloadableContentImpl.asFolderURL(new URL("https://h/a/vor")).toString());
        assertEquals("https://h/a/vor/", DownloadableContentImpl.asFolderURL(new URL("https://h/a/vor/")).toString());
        assertEquals("https://h/x?sig=1", DownloadableContentImpl.asFolderURL(new URL("https://h/x?sig=1")).toString());
        assertEquals("https://h/a/tile.tif", DownloadableContentImpl.asFolderURL(new URL("https://h/a/tile.tif")).toString());
        assertNull(DownloadableContentImpl.asFolderURL(null));

        final File dir = contentFolder("auxNoSlash");
        tileStatus = 200;
        assertNotNull(new Content(new File(dir, "tile.dat"), new URL(base + "/data")).getContentFile());
        assertEquals(1, tileRequests.get());
    }

    @Test
    public void testRetryAfterTheDelayDownloads() throws Exception {
        final File dir = contentFolder("auxRetry");
        tileStatus = 500;
        final Content content = new Content(new File(dir, "tile.dat"), new URL(base + "/data/"));
        assertNull(content.getContentFile());
        tileStatus = 200;
        final int before = tileRequests.get();
        assertNull("within the delay: no new request", content.getContentFile());
        assertEquals(before, tileRequests.get());
        content.forgetFailedAttempt();
        assertNotNull(content.getContentFile());
        assertEquals(before + 1, tileRequests.get());
    }

    @Test
    public void testFailedInstancePicksUpAFileDownloadedByAnother() throws Exception {
        final File dir = contentFolder("auxShared");
        final File local = new File(dir, "tile.dat");
        tileStatus = 500;
        final Content first = new Content(local, new URL(base + "/data/"));
        assertNull(first.getContentFile());

        tileStatus = 200;
        assertNotNull("another instance downloads the tile into the shared folder",
                      new Content(local, new URL(base + "/data/")).getContentFile());
        final int requests = tileRequests.get();
        first.forgetFailedAttempt();
        assertNotNull("used to stay null: the failed instance never looked at the folder again", first.getContentFile());
        assertEquals("taken from the folder, not downloaded again", requests, tileRequests.get());
    }

    @Test
    public void testOfflineInstancePicksUpAnInstalledArchive() throws Exception {
        final File dir = contentFolder("auxOffline");
        final File local = new File(dir, "tile.dat");
        final Content content = new Content(local, null);
        assertNull(content.getContentFile());
        Files.write(new File(dir, "tile.zip").toPath(), zip("tile.dat", "TILE"));   // the user installs it
        content.forgetFailedAttempt();
        assertNotNull(content.getContentFile());
    }

    @Test
    public void testExtractedFileIsRefreshedWhenTheArchiveIsNewer() throws Exception {
        final File dir = contentFolder("auxRefresh");
        final File local = new File(dir, "tile.dat");
        final File zip = new File(dir, "tile.zip");
        Files.write(zip.toPath(), zip("tile.dat", "OLD"));
        final DownloadableFile first = new Content(local, null).getContentFile();
        assertEquals("OLD", new String(Files.readAllBytes(new File(first.toString()).toPath()), StandardCharsets.UTF_8));

        Files.write(zip.toPath(), zip("tile.dat", "NEW"));
        assertTrue(zip.setLastModified(new File(first.toString()).lastModified() + 10_000));
        final DownloadableFile second = new Content(local, null).getContentFile();
        assertEquals("NEW", new String(Files.readAllBytes(new File(second.toString()).toPath()), StandardCharsets.UTF_8));
    }

    @Test
    public void testRedirectsAreLimitedToHttp() throws Exception {
        Files.write(new File(tmp.getRoot(), "secret.txt").toPath(), "SECRET".getBytes(StandardCharsets.UTF_8));
        final File dir = tmp.newFolder("redirect2");
        try {
            DownloadableContentImpl.downloadFile(new URL(base + "/tofile/x.zip"), new File(dir, "x.zip"));
            fail("a redirect to file: must be refused");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Refusing redirect"));
        }
        assertFalse(new File(dir, "x.zip").exists());

        try {
            DownloadableContentImpl.downloadFile(new URL(base + "/loop/x.zip"), new File(dir, "x.zip"));
            fail("endless redirects");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Too many redirects"));
        }
        assertEquals("one request plus the allowed redirects", 6, loopRequests.get());
    }

    @Test
    @STTM("SNAP-4407")
    public void testDamagedArchiveOnDiskIsDownloadedAgain() throws Exception {
        final File dir = contentFolder("orbits");
        final File archive = new File(dir, "tile.zip");
        Files.write(archive.toPath(), "<html>please log in</html>".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(dir, "tile.zip.corrupt").toPath(), new byte[]{1});   // of an earlier time
        tileStatus = 200;
        new DownloadableArchive(archive, new URL(base + "/data/")).getContentFiles();
        assertEquals(1, tileRequests.get());
        assertEquals("TILE", new String(Files.readAllBytes(new File(dir, "tile.dat").toPath()), StandardCharsets.UTF_8));
        assertFalse(archive.exists());
    }

    @Test
    @STTM("SNAP-4407")
    public void testDamagedDownloadedArchiveIsNotKept() throws Exception {
        final File dir = contentFolder("orbits2");
        final File archive = new File(dir, "tile.zip");
        final byte[] good = tileZip;
        tileStatus = 200;
        tileZip = "<html>please log in</html>".getBytes(StandardCharsets.UTF_8);
        final DownloadableArchive content = new DownloadableArchive(archive, new URL(base + "/data/"));
        content.getContentFiles();
        content.getContentFiles();
        assertEquals("not again at once", 1, tileRequests.get());
        assertFalse("it would block every later download", archive.exists());

        tileZip = good;
        new DownloadableArchive(archive, new URL(base + "/data/")).getContentFiles();
        assertTrue(new File(dir, "tile.dat").isFile());
    }

    @Test
    @STTM("SNAP-4407")
    public void testLocalErrorKeepsTheGoodArchive() throws Exception {
        final File dir = contentFolder("auxDiskFull");
        final File local = new File(dir, "tile.dat");
        final File archive = new File(dir, "tile.zip");
        Files.write(archive.toPath(), tileZip);
        tileStatus = 200;
        // a file in place of the cache folder: nothing can be extracted
        final File cache = DownloadableContentImpl.cacheFolderFor(local);
        assertTrue(cache.getParentFile().isDirectory() || cache.getParentFile().mkdirs());
        Files.write(cache.toPath(), new byte[]{1});
        final Content content = new Content(local, new URL(base + "/data/"));
        assertNull(content.getContentFile());
        assertArrayEquals("the archive is good", tileZip, Files.readAllBytes(archive.toPath()));
        assertFalse(new File(dir, "tile.zip.corrupt").exists());
        assertEquals("and needs no download", 0, tileRequests.get());

        Files.delete(cache.toPath());
        content.forgetFailedAttempt();
        assertNotNull(content.getContentFile());
    }

    /** a zip whose second entry has a wrong checksum */
    private static byte[] damagedSecondEntry(final String first, final String second) throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(bytes)) {
            for (String name : new String[]{first, second}) {
                final byte[] data = ("content of " + name).getBytes(StandardCharsets.UTF_8);
                final java.util.zip.CRC32 crc = new java.util.zip.CRC32();
                crc.update(data);
                final ZipEntry entry = new ZipEntry(name);
                entry.setMethod(ZipEntry.STORED);
                entry.setSize(data.length);
                entry.setCrc(crc.getValue());
                out.putNextEntry(entry);
                out.write(data);
                out.closeEntry();
            }
        }
        final byte[] zip = bytes.toByteArray();
        zip[new String(zip, StandardCharsets.ISO_8859_1).indexOf("content of " + second)] = 'X';
        return zip;
    }

    @Test
    @STTM("SNAP-4407")
    public void testArchiveWithADamagedEntryLeavesNoPartOfItBehind() throws Exception {
        final File dir = contentFolder("xca");
        tileStatus = 200;
        tileZip = damagedSecondEntry("XCA_2005", "XCA_2010");
        final File archive = new File(dir, "tile.zip");
        new DownloadableArchive(archive, new URL(base + "/data/")).getContentFiles();
        assertFalse("the calibrators would use the older file", new File(dir, "XCA_2005").exists());
        assertFalse(new File(dir, "XCA_2010").exists());
        assertFalse("not kept: it would block later downloads", archive.exists());
    }

    @Test
    @STTM("SNAP-4407")
    public void testArchiveOnDiskWithADamagedEntryIsDownloadedAgain() throws Exception {
        final File dir = contentFolder("xca2");
        final File archive = new File(dir, "tile.zip");
        Files.write(archive.toPath(), damagedSecondEntry("XCA_2005", "XCA_2010"));
        tileStatus = 200;
        new DownloadableArchive(archive, new URL(base + "/data/")).getContentFiles();
        assertEquals(1, tileRequests.get());
        assertTrue(new File(dir, "tile.dat").isFile());
        assertFalse(new File(dir, "XCA_2005").exists());
    }

    @Test
    @STTM("SNAP-4407")
    public void testEmptyArchiveIsDiscarded() throws Exception {
        final File dir = contentFolder("emptyZip");
        final File archive = new File(dir, "tile.zip");
        final ByteArrayOutputStream empty = new ByteArrayOutputStream();
        new ZipOutputStream(empty).close();
        Files.write(archive.toPath(), empty.toByteArray());
        tileStatus = 200;
        new DownloadableArchive(archive, new URL(base + "/data/")).getContentFiles();
        assertEquals(1, tileRequests.get());
        assertTrue(new File(dir, "tile.dat").isFile());
    }

    @Test
    @STTM("SNAP-4407")
    public void testLocalErrorKeepsTheArchiveOfAnArchiveContent() throws Exception {
        final File dir = contentFolder("orbitsBlocked");
        final File archive = new File(dir, "tile.zip");
        Files.write(archive.toPath(), zip("sub/tile.dat", "TILE"));
        Files.write(new File(dir, "sub").toPath(), new byte[]{1});   // a file in place of the folder
        tileStatus = 200;
        try {
            new DownloadableArchive(archive, new URL(base + "/data/")).getContentFiles();
            fail("nothing could be extracted");
        } catch (IOException expected) {
            assertFalse(expected instanceof java.util.zip.ZipException);
        }
        assertTrue("the archive is good", archive.isFile());
        assertEquals(0, tileRequests.get());
    }

    @Test
    @STTM("SNAP-4407")
    public void testLockedArchiveIsKept() throws Exception {
        final File dir = contentFolder("auxLocked");
        final File archive = new File(dir, "tile.zip");
        Files.write(archive.toPath(), tileZip);
        tileStatus = 200;
        final Content content = new Content(new File(dir, "tile.dat"), new URL(base + "/data/"));
        // Windows: a mandatory lock on the bytes another process works on
        try (java.nio.channels.FileChannel channel = java.nio.channels.FileChannel.open(archive.toPath(),
                java.nio.file.StandardOpenOption.READ, java.nio.file.StandardOpenOption.WRITE);
             java.nio.channels.FileLock lock = channel.lock()) {
            org.junit.Assume.assumeTrue("locks are mandatory on Windows only", File.separatorChar == '\\');
            assertNull(content.getContentFile());
        }
        assertArrayEquals("a locked archive is not a damaged one", tileZip, Files.readAllBytes(archive.toPath()));
        assertEquals(0, tileRequests.get());
        content.forgetFailedAttempt();
        assertNotNull(content.getContentFile());
    }

    @Test
    @STTM("SNAP-4407")
    public void testTileArchiveWithADamagedEntryIsDownloadedAgain() throws Exception {
        final File dir = contentFolder("auxDamagedEntry");
        final File archive = new File(dir, "tile.zip");
        Files.write(archive.toPath(), damagedDeflate("tile.dat"));
        tileStatus = 200;
        final DownloadableFile file = new Content(new File(dir, "tile.dat"), new URL(base + "/data/")).getContentFile();
        assertNotNull(file);
        assertEquals("TILE", new String(Files.readAllBytes(new File(file.toString()).toPath()), StandardCharsets.UTF_8));
        assertTrue("it was not downloaded by this instance: renamed", new File(dir, "tile.zip.corrupt").isFile());
    }

    @Test
    @STTM("SNAP-4407")
    public void testTileArchiveWithAWrongChecksumIsDownloadedAgain() throws Exception {
        final File dir = contentFolder("auxDamagedCrc");
        Files.write(new File(dir, "tile.zip").toPath(), damagedSecondEntry("readme.txt", "tile.dat"));
        tileStatus = 200;
        final DownloadableFile file = new Content(new File(dir, "tile.dat"), new URL(base + "/data/")).getContentFile();
        assertNotNull(file);
        assertEquals("TILE", new String(Files.readAllBytes(new File(file.toString()).toPath()), StandardCharsets.UTF_8));
    }

    private static byte[] damagedDeflate(final String name) throws IOException {
        final byte[] zip = zip(name, "0123456789".repeat(100));
        final int data = new String(zip, StandardCharsets.ISO_8859_1).indexOf(name) + name.length();
        java.util.Arrays.fill(zip, data, data + 6, (byte) 0xff);   // no valid deflate block
        return zip;
    }
}
