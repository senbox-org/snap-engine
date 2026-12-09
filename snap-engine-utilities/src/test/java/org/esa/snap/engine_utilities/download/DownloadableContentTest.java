package org.esa.snap.engine_utilities.download;

import com.sun.net.httpserver.HttpServer;
import org.esa.snap.core.util.SystemUtils;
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
    }

    private static class Content extends DownloadableContentImpl {
        Content(final File localFile, final URL remote) {
            super(localFile, remote, ".zip");
        }

        @Override
        protected DownloadableFile createContentFile(final File dataFile) {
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
        final File dir = tmp.newFolder("auxdata1");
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
        final File dir = tmp.newFolder("aux404");
        tileStatus = 404;
        final Content content = new Content(new File(dir, "tile.dat"), new URL(base + "/data/"));
        assertNull(content.getContentFile());
        final int requests = tileRequests.get();
        assertNull(content.getContentFile());
        assertEquals(requests, tileRequests.get());
    }

    @Test
    public void testMissingZipEntryLeavesNoCacheFileAndKeepsTheZip() throws Exception {
        final File dir = tmp.newFolder("auxEntry");
        final File localZip = new File(dir, "other.zip");
        Files.write(localZip.toPath(), zip("something-else.dat", "X"));
        final File local = new File(dir, "other.dat");
        assertNull(new Content(local, null).getContentFile());
        assertTrue("a zip that was already there must not be deleted", localZip.isFile());
        assertFalse(new File(new File(SystemUtils.getCacheDir(), dir.getName()), "other.dat").exists());
    }

    @Test
    public void testUnreadableLocalZipIsRenamedNotDeleted() throws Exception {
        final File dir = tmp.newFolder("auxCorrupt");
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
        final File dir = tmp.newFolder("auxdata2");
        final File local = new File(dir, "tile.dat");
        tileStatus = 200;
        assertNotNull(new Content(local, new URL(base + "/data/")).getContentFile());
        // the archive goes away (discarded as unreadable, renamed, deleted) while contentVersion.txt still says 2
        assertTrue(new File(dir, "tile.zip").delete() || !new File(dir, "tile.zip").exists());
        assertTrue(local.delete() || !local.exists());
        new File(new File(SystemUtils.getCacheDir(), dir.getName()), "tile.dat").delete();
        final int before = tileRequests.get();
        assertNotNull("the file must be fetched again", new Content(local, new URL(base + "/data/")).getContentFile());
        assertEquals(before + 1, tileRequests.get());
    }
}
