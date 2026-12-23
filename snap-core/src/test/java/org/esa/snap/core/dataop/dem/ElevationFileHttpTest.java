package org.esa.snap.core.dataop.dem;

import com.bc.ceres.annotation.STTM;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** How the answers of a DEM server are taken: only 404 and 410 mean that there is no tile. */
public class ElevationFileHttpTest {

    private static final byte[] CONTENT = new byte[100_000];

    static {
        for (int i = 0; i < CONTENT.length; i++) {
            CONTENT[i] = (byte) (i * 31);
        }
    }

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private final List<String> requests = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private String baseUrl;
    private volatile int truncatedAnswers;

    @Before
    public void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        baseUrl = "http://localhost:" + server.getAddress().getPort();
        server.createContext("/", exchange -> {
            final String path = exchange.getRequestURI().getPath();
            requests.add(path);
            if (path.startsWith("/status/")) {
                exchange.sendResponseHeaders(Integer.parseInt(path.split("/")[2]), -1);
            } else if (path.startsWith("/redirect/")) {
                exchange.getResponseHeaders().add("Location", "/good/tile.zip");
                exchange.sendResponseHeaders(302, -1);
            } else if (path.startsWith("/loop/")) {
                exchange.getResponseHeaders().add("Location", path);
                exchange.sendResponseHeaders(302, -1);
            } else {
                exchange.sendResponseHeaders(200, CONTENT.length);
                final OutputStream os = exchange.getResponseBody();
                if (truncatedAnswers-- > 0) {
                    os.write(CONTENT, 0, CONTENT.length / 2);
                    os.flush();
                } else {
                    os.write(CONTENT);
                }
            }
            exchange.close();
        });
        server.start();
    }

    @After
    public void stopServer() {
        server.stop(0);
        RemoteDemAccess.resetForTests();
    }

    private ElevationFile file(final String path) {
        final File zip = new File(folder.getRoot(), "tile.zip");
        return new ElevationFile(new File(folder.getRoot(), "tile.dat"), null) {
            @Override
            protected Boolean getRemoteFile() throws IOException {
                return getRemoteHttpFile(baseUrl + path);
            }

            @Override
            protected void getLocalFile() {
                if (zip.exists()) {
                    tile = new Tile();
                }
            }
        };
    }

    private void assertFolderContains(final int files) {
        assertEquals("no partial file may be left", files, folder.getRoot().list().length);
    }

    @Test
    @STTM("SNAP-4411")
    public void completeAnswerIsKept() throws Exception {
        assertNotNull(file("/good/").getTile());
        assertArrayEquals(CONTENT, Files.readAllBytes(new File(folder.getRoot(), "tile.zip").toPath()));
        assertFolderContains(1);
    }

    @Test
    @STTM("SNAP-4411")
    public void redirectIsFollowed() throws Exception {
        assertNotNull(file("/redirect/").getTile());
        assertArrayEquals(CONTENT, Files.readAllBytes(new File(folder.getRoot(), "tile.zip").toPath()));
    }

    @Test
    @STTM("SNAP-4411")
    public void redirectLoopIsAnError() {
        final IOException e = assertThrows(IOException.class, () -> file("/loop/").getTile());
        assertTrue(e.getMessage(), e.getMessage().contains("Too many redirects"));
    }

    @Test
    @STTM("SNAP-4411")
    public void truncatedAnswerIsDownloadedAgain() throws Exception {
        truncatedAnswers = 1;
        assertNotNull(file("/good/").getTile());
        assertEquals(2, requests.size());
        assertArrayEquals(CONTENT, Files.readAllBytes(new File(folder.getRoot(), "tile.zip").toPath()));
        assertFolderContains(1);
    }

    @Test
    @STTM("SNAP-4411")
    public void onlyNotFoundAndGoneMeanNoTile() throws Exception {
        for (int status : new int[]{404, 410}) {
            requests.clear();
            final ElevationFile file = file("/status/" + status + "/");
            assertNull(file.getTile());
            assertNull(file.getTile());
            assertEquals(1, requests.size());
        }
        for (int status : new int[]{400, 401, 403}) {
            requests.clear();
            final IOException e = assertThrows(IOException.class, () -> file("/status/" + status + "/").getTile());
            assertTrue(e.getMessage(), e.getMessage().contains("HTTP " + status));
            assertEquals("not retried", 1, requests.size());
        }
        assertFolderContains(0);
    }

    private static final class Tile implements ElevationTile {
        @Override
        public float getSample(final int x, final int y) {
            return 1f;
        }

        @Override
        public void dispose() {
        }

        @Override
        public void clearCache() {
        }

        @Override
        public boolean isDisposed() {
            return false;
        }
    }
}
