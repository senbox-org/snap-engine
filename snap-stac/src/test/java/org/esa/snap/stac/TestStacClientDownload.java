/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package org.esa.snap.stac;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.NullProgressMonitor;
import com.bc.ceres.core.ProgressMonitor;
import eu.esa.snap.core.util.ProgressMonitorContext;
import com.sun.net.httpserver.HttpServer;
import org.esa.snap.stac.extensions.Assets;
import org.esa.snap.stac.internal.EstablishedModifiersAccess;
import org.json.simple.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** StacClient.downloadAsset against a local server */
public class TestStacClientDownload {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private HttpServer server;
    private String root;
    private File folder;

    @Before
    public void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        respond("/", 200, "{\"id\":\"test\"}");
        respond("/collections", 200, "{\"collections\":[]}");
        respond("/good.tif", 200, "0123456789");
        respond("/missing.tif", 404, "not found");
        server.start();
        root = "http://" + server.getAddress().getAddress().getHostAddress() + ":" + server.getAddress().getPort();
        folder = new File(tmp.getRoot(), "new/folder");
    }

    @After
    public void tearDown() {
        server.stop(0);
    }

    private void respond(final String path, final int code, final String body) {
        server.createContext(path, exchange -> {
            final byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static Assets.Asset asset(final String url) {
        final JSONObject json = new JSONObject();
        json.put("href", url);
        return new Assets.Asset("data", json);
    }

    private void assertDownloadFails(final StacClient client, final String url, final String message) {
        try {
            client.downloadAsset(asset(url), folder);
        } catch (IOException e) {
            if (message != null) {
                assertTrue(e.getMessage(), e.getMessage().contains(message));
            }
            assertEquals("nothing is left behind", 0, folder.list() == null ? 0 : folder.list().length);
            return;
        }
        fail("IOException expected");
    }

    @Test
    @STTM("SNAP-4411")
    public void testDownload() throws Exception {
        final StacClient client = new StacClient(root);
        for (int i = 0; i < 2; i++) {   // the second one replaces the file
            final File file = client.downloadAsset(asset(root + "/good.tif?sig=abc"), folder);
            assertEquals("good.tif", file.getName());
            assertEquals("0123456789", new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
            assertArrayEquals(new String[]{"good.tif"}, folder.list());
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testHttpErrorLeavesNoFile() {
        assertDownloadFails(new StacClient(root), root + "/missing.tif", "404");
    }

    @Test
    @STTM("SNAP-4411")
    public void testFailedSigningIsReported() {
        assertDownloadFails(new StacClient(root, url -> null), root + "/good.tif", "sign");
    }

    @Test
    @STTM("SNAP-4411")
    public void testServerErrorIsTriedAgainButNotFound() throws Exception {
        final AtomicInteger flaky = new AtomicInteger();
        server.createContext("/flaky.tif", exchange -> {
            final boolean fail = flaky.incrementAndGet() < 3;
            final byte[] bytes = (fail ? "busy" : "0123456789").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(fail ? 503 : 200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        final AtomicInteger notFound = new AtomicInteger();
        server.createContext("/gone.tif", exchange -> {
            notFound.incrementAndGet();
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        final StacClient client = new StacClient(root);
        client.setDownloadRetryDelay(0);
        final File file = client.downloadAsset(asset(root + "/flaky.tif"), folder);
        assertEquals("0123456789", new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        assertEquals("two 503 answers, then the file", 3, flaky.get());

        try {
            client.downloadAsset(asset(root + "/gone.tif"), folder);
            fail("IOException expected");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("404"));
        }
        assertEquals("a 404 is not tried again", 1, notFound.get());
    }

    @Test
    @STTM("SNAP-4411")
    public void testOpenFileIsReplacedOnlyByACompleteCopy() throws Exception {
        assumeTrue("only Windows refuses to replace an open file", File.separatorChar == '\\');
        folder.mkdirs();
        final File existing = new File(folder, "good.tif");
        final StacClient client = new StacClient(root);
        Files.write(existing.toPath(), "old".getBytes(StandardCharsets.UTF_8));
        try (InputStream open = new FileInputStream(existing)) {
            try {
                client.downloadAsset(asset(root + "/good.tif"), folder);
                fail("IOException expected: an older, different file can't stand in for the download");
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("replace"));
            }
        }
        assertEquals("old", new String(Files.readAllBytes(existing.toPath()), StandardCharsets.UTF_8));
        assertArrayEquals("no part file is left", new String[]{"good.tif"}, folder.list());

        // a complete copy (e.g. from a concurrent download) that is open is used
        Files.write(existing.toPath(), "0123456789".getBytes(StandardCharsets.UTF_8));
        try (InputStream open = new FileInputStream(existing)) {
            assertEquals(existing, client.downloadAsset(asset(root + "/good.tif"), folder));
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testTruncatedDownloadLeavesNoFile() throws Exception {
        // announces 100 bytes, sends 10 and closes the connection
        try (ServerSocket socket = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            final Thread thread = new Thread(() -> {
                try {
                    while (true) {
                        try (Socket s = socket.accept()) {
                            s.getInputStream().read(new byte[8192]);
                            s.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n" +
                                    "Connection: close\r\n\r\n0123456789").getBytes(StandardCharsets.US_ASCII));
                            s.getOutputStream().flush();
                        }
                    }
                } catch (IOException ignored) {
                    // the test is over
                }
            });
            thread.setDaemon(true);
            thread.start();
            final StacClient client = new StacClient(root);
            client.setDownloadRetryDelay(0);
            assertDownloadFails(client, "http://" + socket.getInetAddress().getHostAddress() + ":" +
                    socket.getLocalPort() + "/cut.tif", null);
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testSigningThatThrowsIsAnIOExceptionAndNotTriedAgain() {
        final AtomicInteger signings = new AtomicInteger();
        final StacClient client = new StacClient(root, url -> {
            signings.incrementAndGet();
            throw new RuntimeException("signing service down");
        });
        client.setDownloadRetryDelay(0);
        assertDownloadFails(client, root + "/good.tif", "signing service down");
        assertEquals(1, signings.get());
    }

    @Test
    @STTM("SNAP-4411")
    public void testEachAttemptSignsAgain() throws Exception {
        // a signature may expire between the attempts
        final AtomicInteger signings = new AtomicInteger();
        final StacClient client = new StacClient(root, url -> url + "?sig=" + signings.incrementAndGet());
        client.setDownloadRetryDelay(0);
        final StringBuffer queries = new StringBuffer();
        server.createContext("/busy.tif", exchange -> {
            queries.append(exchange.getRequestURI().getQuery()).append(' ');
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        assertDownloadFails(client, root + "/busy.tif", "503");
        assertEquals("sig=1 sig=2 sig=3 ", queries.toString());
    }

    @Test(timeout = 60000)
    @STTM("SNAP-4411")
    public void testCancelStopsWithinAFile() throws Exception {
        // 64 MB: far more than is received before the cancellation is noticed
        final CountDownLatch over = new CountDownLatch(1);
        final AtomicInteger requests = new AtomicInteger();
        final boolean[] canceled = {false};
        server.createContext("/long.tif", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream out = exchange.getResponseBody()) {
                for (int i = 0; i < 1000 && over.getCount() > 0; i++) {
                    out.write(new byte[65536]);
                    out.flush();
                    canceled[0] = true;
                }
            }
        });
        final ProgressMonitor pm = new NullProgressMonitor() {
            @Override
            public boolean isCanceled() {
                return canceled[0];
            }
        };
        try (ProgressMonitorContext.Scope ignored = ProgressMonitorContext.use(pm)) {
            new StacClient(root).downloadAsset(asset(root + "/long.tif"), folder);
            fail("CancellationException expected");
        } catch (CancellationException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("cancelled"));
        } finally {
            over.countDown();
        }
        assertEquals("not tried again", 1, requests.get());
        assertEquals("no part file is left", 0, folder.list().length);
    }

    /** a monitor that is cancelled a moment after the first request to a path that always answers 503 */
    private ProgressMonitor cancelledAfterFirstRequest(final String path, final AtomicInteger requests) {
        final long[] first = {0};
        server.createContext(path, exchange -> {
            requests.incrementAndGet();
            first[0] = System.nanoTime();
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        return new NullProgressMonitor() {
            @Override
            public boolean isCanceled() {
                return first[0] != 0 && System.nanoTime() - first[0] > 100_000_000;
            }
        };
    }

    @Test(timeout = 60000)
    @STTM("SNAP-4411")
    public void testCancelEndsTheWaitForAnotherAttempt() {
        final AtomicInteger requests = new AtomicInteger();
        final ProgressMonitor pm = cancelledAfterFirstRequest("/busy.tif", requests);
        final StacClient client = new StacClient(root);
        client.setDownloadRetryDelay(600_000);
        try (ProgressMonitorContext.Scope ignored = ProgressMonitorContext.use(pm)) {
            client.downloadAsset(asset(root + "/busy.tif"), folder);
            fail("CancellationException expected");
        } catch (CancellationException e) {
            assertEquals(1, requests.get());
        } catch (IOException e) {
            fail(e.toString());
        }
    }

    @Test(timeout = 60000)
    @STTM("SNAP-4411")
    public void testCancelEndsTheSigning() throws Exception {
        final AtomicInteger requests = new AtomicInteger();
        final ProgressMonitor pm = cancelledAfterFirstRequest("/sign", requests);
        final StacClient client = new StacClient(root, EstablishedModifiersAccess.signer(root + "/sign?href="));
        try (ProgressMonitorContext.Scope ignored = ProgressMonitorContext.use(pm)) {
            client.downloadAsset(asset(root + "/good.tif"), folder);
            fail("CancellationException expected");
        } catch (CancellationException e) {
            assertEquals("not tried again", 1, requests.get());
        }
    }

    @Test(timeout = 60000)
    @STTM("SNAP-4411")
    public void testInterruptStopsTheAttempts() throws Exception {
        final AtomicInteger requests = new AtomicInteger();
        final CountDownLatch requested = new CountDownLatch(1);
        server.createContext("/busy.tif", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
            requested.countDown();
        });
        final StacClient client = new StacClient(root);
        client.setDownloadRetryDelay(600_000);
        final boolean[] result = new boolean[2];
        final Thread thread = new Thread(() -> {
            try {
                client.downloadAsset(asset(root + "/busy.tif"), folder);
            } catch (IOException e) {
                result[0] = true;
                result[1] = Thread.currentThread().isInterrupted();
            }
        });
        thread.start();
        requested.await();
        thread.interrupt();
        thread.join();
        assertTrue("an IOException", result[0]);
        assertTrue("the interrupt is kept for the caller", result[1]);
        assertEquals(1, requests.get());
    }
}
