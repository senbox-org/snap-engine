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
package org.esa.snap.dem.dataio.copernicus;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.ProgressMonitor;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class CopernicusDownloaderHardeningTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    @STTM("SNAP-4411")
    public void http404ThrowsFileNotFoundAndNegativeCoordsFloor() throws Exception {
        try (MockHttpServer server = new MockHttpServer("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n", new byte[0])) {
            final CopernicusDownloader d = new CopernicusDownloader(temporaryFolder.getRoot(), server.baseUrl(), server.baseUrl());
            assertThrows(FileNotFoundException.class, () -> d.downloadTiles(-0.5, -0.5, 30, ProgressMonitor.NULL));
            assertTrue("Expected S01_00_W001_00 request, got: " + server.requestLine.get(),
                       server.requestLine.get().contains("Copernicus_DSM_COG_10_S01_00_W001_00_DEM.tif"));
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void closingEndsTheDownload() throws Exception {
        final byte[] body = new byte[10];
        try (MockHttpServer server = new MockHttpServer("HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\n", body)) {
            final CopernicusDownloader d = new CopernicusDownloader(temporaryFolder.getRoot(), server.baseUrl(), server.baseUrl(),
                                                                    () -> true);
            final IOException e = assertThrows(IOException.class, () -> d.downloadTiles(10, 10, 30, ProgressMonitor.NULL));
            assertTrue(e.getMessage(), e.getMessage().contains("closed"));
            assertEquals(0, temporaryFolder.getRoot().list().length);
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void http503ThrowsIOExceptionNotFileNotFound() throws Exception {
        try (MockHttpServer server = new MockHttpServer("HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\n\r\n", new byte[0])) {
            final CopernicusDownloader d = new CopernicusDownloader(temporaryFolder.getRoot(), server.baseUrl(), server.baseUrl());
            final IOException ex = assertThrows(IOException.class, () -> d.downloadTiles(10, 10, 30, ProgressMonitor.NULL));
            assertFalse("503 must NOT be masked as FileNotFoundException", ex instanceof FileNotFoundException);
            assertFalse(new File(temporaryFolder.getRoot(), "Copernicus_DSM_COG_10_N10_00_E010_00_DEM.tif").exists());
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void truncatedBodyThrowsIOExceptionAndLeavesNoTargetOrPartFile() throws Exception {
        // Advertises Content-Length: 1000, sends only 10 bytes and closes socket
        try (MockHttpServer server = new MockHttpServer("HTTP/1.1 200 OK\r\nContent-Length: 1000\r\n\r\n", new byte[10])) {
            final CopernicusDownloader d = new CopernicusDownloader(temporaryFolder.getRoot(), server.baseUrl(), server.baseUrl());
            final IOException ex = assertThrows(IOException.class, () -> d.downloadTiles(10, 10, 30, ProgressMonitor.NULL));
            assertFalse("Truncated download must NOT be masked as FileNotFoundException", ex instanceof FileNotFoundException);
            final String[] remaining = temporaryFolder.getRoot().list();
            assertNotNull(remaining);
            assertEquals("No partial or target files may remain after truncated download", 0, remaining.length);
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void validDownloadPublishesAtomically() throws Exception {
        final byte[] payload = "TIFF_TEST_PAYLOAD".getBytes(StandardCharsets.US_ASCII);
        try (MockHttpServer server = new MockHttpServer(
                "HTTP/1.1 200 OK\r\nContent-Length: " + payload.length + "\r\n\r\n", payload)) {
            final CopernicusDownloader d = new CopernicusDownloader(temporaryFolder.getRoot(), server.baseUrl(), server.baseUrl());
            assertTrue(d.downloadTiles(10, 10, 90, ProgressMonitor.NULL));
            final File target = new File(temporaryFolder.getRoot(), "Copernicus_DSM_COG_30_N10_00_E010_00_DEM.tif");
            assertTrue(target.isFile());
            assertEquals(payload.length, target.length());
        }
    }

    private static final class MockHttpServer implements AutoCloseable {
        final ServerSocket server;
        final AtomicReference<String> requestLine = new AtomicReference<>("");
        final Thread thread;

        MockHttpServer(String headers, byte[] body) throws IOException {
            server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            thread = new Thread(() -> {
                try (Socket s = server.accept()) {
                    final BufferedReader br = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
                    requestLine.set(br.readLine());
                    String line;
                    while ((line = br.readLine()) != null && !line.isEmpty()) {
                        // drain headers
                    }
                    final OutputStream out = s.getOutputStream();
                    out.write(headers.getBytes(StandardCharsets.US_ASCII));
                    if (body.length > 0) {
                        out.write(body);
                    }
                    out.flush();
                } catch (IOException ignored) {
                }
            });
            thread.start();
        }

        String baseUrl() {
            return "http://" + server.getInetAddress().getHostAddress() + ":" + server.getLocalPort();
        }

        @Override
        public void close() throws IOException {
            server.close();
            try {
                thread.join(2000);
            } catch (InterruptedException ignored) {
            }
        }
    }
}
