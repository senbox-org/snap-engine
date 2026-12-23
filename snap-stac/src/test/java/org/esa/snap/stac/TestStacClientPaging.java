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
import com.sun.net.httpserver.HttpServer;
import org.esa.snap.stac.extensions.Assets;
import org.esa.snap.stac.internal.EstablishedModifiersAccess;
import org.json.simple.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.Assert.*;

/** searches with several pages, and the errors of a server, without network */
public class TestStacClientPaging {

    private HttpServer server;
    private String root;
    private final Map<String, String> answers = new HashMap<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();

    @Before
    public void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        root = "http://" + server.getAddress().getAddress().getHostAddress() + ":" + server.getAddress().getPort();
        answers.put("/", "{\"id\":\"test\"}");
        answers.put("/collections", "{\"collections\":[{\"id\":\"c\",\"links\":[]}]}");
        server.createContext("/", exchange -> {
            final String path = exchange.getRequestURI().getPath();
            requests.add(exchange.getRequestURI().toString());
            final String body = answers.get(path);
            final byte[] bytes = (body == null ? "nothing here" : body).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(body == null ? 404 : 200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
    }

    @After
    public void tearDown() {
        server.stop(0);
    }

    private String page(final String id, final String next) {
        return "{\"features\":[{\"id\":\"" + id + "\",\"links\":[],\"assets\":{}}]" +
                (next == null ? "" : ",\"links\":[{\"rel\":\"self\",\"href\":\"x\"},{\"rel\":\"next\",\"href\":\"" + root + next + "\"}]") + "}";
    }

    private StacItem[] search() throws Exception {
        return new StacClient(root).search(new String[]{"c"}, new double[]{0, 0, 1, 1}, null);
    }

    private Exception searchFails() {
        requests.clear();
        return assertThrows(Exception.class, this::search);
    }

    private long count(final String path) {
        return requests.stream().filter(r -> r.startsWith(path)).count();
    }

    @Test
    @STTM("SNAP-4411")
    public void testAllPagesAreRead() throws Exception {
        answers.put("/search", page("a", "/page2"));
        answers.put("/page2", page("b", "/page3"));
        answers.put("/page3", page("c", null));   // and no links at all
        final StacItem[] items = search();
        assertEquals(3, items.length);
        assertEquals("a", items[0].getId());
        assertEquals("c", items[2].getId());
    }

    @Test
    @STTM("SNAP-4411")
    public void testManyPagesNeedNoDeepStack() throws Exception {
        final int pages = 3000;
        answers.put("/search", page("0", "/p1"));
        for (int i = 1; i <= pages; i++) {
            answers.put("/p" + i, page("" + i, i == pages ? null : "/p" + (i + 1)));
        }
        assertEquals(pages + 1, search().length);
    }

    @Test
    @STTM("SNAP-4411")
    public void testAMissingPageIsAnErrorNotAShortResult() {
        answers.put("/search", page("a", "/missing"));
        final Exception e = searchFails();
        assertTrue(e.getMessage(), e.getMessage().contains("404"));
        assertEquals("a 404 is not tried again", 1, count("/missing"));
    }

    @Test
    @STTM("SNAP-4411")
    public void testRepeatedPagesEnd() {
        answers.put("/search", page("a", "/page2"));
        answers.put("/page2", page("b", "/page2"));
        final Exception e = searchFails();
        assertTrue(e.getMessage(), e.getMessage().contains("repeats"));
    }

    @Test
    @STTM("SNAP-4411")
    public void testAnAnswerWithoutFeaturesIsAnError() {
        answers.put("/search", "{\"code\":\"BadRequest\"}");
        final Exception e = searchFails();
        assertTrue(String.valueOf(e.getMessage()), String.valueOf(e.getMessage()).contains("without features"));
    }

    @Test
    @STTM("SNAP-4411")
    public void testPageNumberIsSent() throws Exception {
        answers.put("/search", page("a", null));
        new StacClient(root).search(new String[]{"c"}, Collections.singletonMap("k", "v"), 3, 50);
        final String request = requests.get(requests.size() - 1);
        assertTrue(request, request.contains("page=3&limit=50"));
    }

    @SuppressWarnings("unchecked")
    private static Assets.Asset asset(final String url) {
        final JSONObject json = new JSONObject();
        json.put("href", url);
        return new Assets.Asset("data", json);
    }

    @Test
    @STTM("SNAP-4411")
    public void testStreamErrorDoesNotTellTheSignedURL() throws Exception {
        answers.put("/data.tif", "0123456789");
        final StacClient client = new StacClient(root, url -> url + "?sig=secret");
        try (InputStream in = client.streamAsset(asset(root + "/data.tif"))) {
            assertEquals("0123456789", new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
        final IOException e = assertThrows(IOException.class, () -> client.streamAsset(asset(root + "/gone.tif")));
        assertTrue(e.getMessage(), e.getMessage().contains("404"));
        assertFalse(e.toString(), e.toString().contains("secret"));
    }

    @Test
    @STTM("SNAP-4411")
    public void testRefusedSigningIsNotTriedAgain() {
        assertThrows(RuntimeException.class,
                () -> EstablishedModifiersAccess.signer(root + "/sign?href=").signURL("https://example.invalid/a.tif"));
        assertEquals(1, count("/sign"));
    }
}
