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
package org.esa.snap.landcover.dataio;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.NullProgressMonitor;
import com.bc.ceres.core.ProgressMonitor;
import eu.esa.snap.core.util.ProgressMonitorContext;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.landcover.LandCoverTestFiles;
import org.esa.snap.landcover.dataio.ESRILULC.ESRILULC2020ModelDescriptor;
import org.esa.snap.stac.StacItem;
import org.esa.snap.stac.extensions.Assets;
import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.awt.Dimension;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/** the search logic of the STAC model, without network */
public class StacLandCoverModelOfflineTest {

    private static final class FakeModel extends StacLandCoverModel {
        final AtomicInteger searches = new AtomicInteger();
        private final Exception error;

        FakeModel(final Exception error) {
            super(new ESRILULC2020ModelDescriptor(), Resampling.NEAREST_NEIGHBOUR);
            this.error = error;
        }

        @Override
        protected StacItem[] searchItems(final JSONObject aoi) throws Exception {
            searches.incrementAndGet();
            if (error != null) {
                throw error;
            }
            Thread.sleep(50);
            return new StacItem[0];
        }
    }

    /** a model whose search returns items with one "map" asset each, and whose downloads copy local files */
    private static class LocalFilesModel extends StacLandCoverModel {
        final AtomicInteger downloads = new AtomicInteger();
        private final String[] fileNames;
        private final File sourceFolder;
        volatile Exception searchError = null;
        volatile BeforeDownload beforeDownload = () -> { };

        interface BeforeDownload {
            void run() throws IOException;
        }

        LocalFilesModel(final File testInstallDir, final File sourceFolder, final String... fileNames) {
            // (a parameter named installDir would be hidden by the descriptor's field in the initializer)
            super(new ESRILULC2020ModelDescriptor() {
                {
                    installDir = testInstallDir;
                }
            }, Resampling.NEAREST_NEIGHBOUR);
            assertEquals("never the user's auxdata folder", testInstallDir, getDescriptor().getInstallDir());
            this.fileNames = fileNames;
            this.sourceFolder = sourceFolder;
        }

        @Override
        @SuppressWarnings("unchecked")
        protected StacItem[] searchItems(final JSONObject aoi) throws Exception {
            if (searchError != null) {
                throw searchError;
            }
            final StacItem[] items = new StacItem[fileNames.length];
            for (int i = 0; i < fileNames.length; i++) {
                final JSONObject asset = new JSONObject();
                asset.put("href", "https://example.invalid/items/" + fileNames[i] + "?sig=secret");
                final JSONObject assets = new JSONObject();
                assets.put("map", asset);
                final JSONObject item = new JSONObject();
                item.put("id", "item" + i);
                item.put("assets", assets);
                items[i] = new StacItem(item);
            }
            return items;
        }

        @Override
        protected File downloadAsset(final Assets.Asset asset, final File folder) throws IOException {
            downloads.incrementAndGet();
            beforeDownload.run();
            final String name = asset.getFileName().replaceAll("\\?.*", "");
            return Files.copy(new File(sourceFolder, name).toPath(), new File(folder, name).toPath(),
                    StandardCopyOption.REPLACE_EXISTING).toFile();
        }
    }

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final GeoPos PIXEL_0 = new GeoPos(49.995, 10.005);
    private static final GeoPos PIXEL_1 = new GeoPos(49.995, 10.015);

    @Test
    @STTM("SNAP-4411")
    public void testCachedFilesAreUsedAndOverlapsFallThroughInSearchOrder() throws Exception {
        final File install = tmp.newFolder("install");
        // the first tile has no data (0) in pixel 0, the second has 8 everywhere
        LandCoverTestFiles.writeTiff(new File(install, "a.tif"), 4, 50, 10, ProductData.TYPE_UINT8, 0.0, 0, 5);
        LandCoverTestFiles.writeTiff(new File(install, "b.tif"), 4, 50, 10, ProductData.TYPE_UINT8, 0.0, 8);
        final LocalFilesModel model = new LocalFilesModel(install, tmp.newFolder("server"), "a.tif", "b.tif");
        setAOI(model);
        for (int i = 0; i < 2; i++) {
            assertEquals(8.0, model.getLandCover(PIXEL_0), 0.0);
            assertEquals(5.0, model.getLandCover(PIXEL_1), 0.0);
        }
        assertEquals("files in the install folder are not downloaded (nor signed)", 0, model.downloads.get());
        model.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testMissingOrDamagedFilesAreDownloaded() throws Exception {
        final File install = tmp.newFolder("install");
        final File server = tmp.newFolder("server");
        LandCoverTestFiles.writeTiff(new File(server, "a.tif"), 4, 50, 10, ProductData.TYPE_UINT8, 0.0, 6);
        LandCoverTestFiles.writeTiff(new File(server, "b.tif"), 4, 40, 10, ProductData.TYPE_UINT8, 0.0, 9);
        Files.write(new File(install, "b.tif").toPath(), new byte[]{1, 2, 3});   // left damaged by an older version
        final LocalFilesModel model = new LocalFilesModel(install, server, "a.tif", "b.tif");
        setAOI(model);
        assertEquals(6.0, model.getLandCover(PIXEL_0), 0.0);
        assertEquals(9.0, model.getLandCover(new GeoPos(39.995, 10.005)), 0.0);
        assertEquals(2, model.downloads.get());
        model.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testItemsWithoutAKnownFileAreAnError() throws Exception {
        final StacLandCoverModel model = new LocalFilesModel(tmp.newFolder("install"), tmp.newFolder("server"), "a.tif") {
            @Override
            protected String[] filterAssets(final String[] assetsIds) {
                return new String[0];   // e.g. the catalog renamed its assets
            }
        };
        setAOI(model);
        try {
            model.getLandCover(PIXEL_0);
            fail("IOException expected, not no-data");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("none of the 1 items"));
        }
        model.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    @SuppressWarnings("unchecked")
    public void testRememberedSearchesAreBounded() throws Exception {
        final File folder = tmp.newFolder("memory");
        Files.write(new File(folder, "there.tif").toPath(), new byte[]{1});
        final java.util.Properties many = new java.util.Properties();
        for (int i = 0; i < StacSearchMemory.MAX_SEARCHES; i++) {
            many.setProperty("k" + i, i % 2 == 0 ? "there.tif" : "gone.tif");
        }
        try (java.io.Writer writer = Files.newBufferedWriter(new File(folder, StacSearchMemory.FILE_NAME).toPath())) {
            many.store(writer, null);
        }
        final JSONObject aoi = new JSONObject();
        aoi.put("type", "Polygon");
        aoi.put("coordinates", new JSONArray());
        StacSearchMemory.save(folder, aoi, java.util.Collections.singletonList("new.tif"));
        assertEquals(java.util.Collections.singletonList("new.tif"), StacSearchMemory.load(folder, aoi));
        final java.util.Properties saved = new java.util.Properties();
        try (java.io.Reader reader = Files.newBufferedReader(new File(folder, StacSearchMemory.FILE_NAME).toPath())) {
            saved.load(reader);
        }
        assertEquals("those with files, and the new one", StacSearchMemory.MAX_SEARCHES / 2 + 1, saved.size());
    }

    private static void setAOI(final StacLandCoverModel model) throws Exception {
        final Product product = LandCoverTestFiles.createProduct(10, 50, 10);
        model.setAOIGeoCoding(product.getSceneGeoCoding(), new Dimension(10, 10));
    }

    @Test
    @STTM("SNAP-4411")
    public void testFailedSearchIsNotRepeatedPerPixel() throws Exception {
        final FakeModel model = new FakeModel(new IOException("server down"));
        setAOI(model);
        for (int i = 0; i < 100; i++) {
            try {
                model.getLandCover(new GeoPos(50, 10));
                fail("a failed search must not look like no-data");
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("server down"));
            }
        }
        assertEquals(1, model.searches.get());
        model.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testNoTilesIsNoDataAndSearchedOnceByAllThreads() throws Exception {
        final FakeModel model = new FakeModel(null);
        setAOI(model);
        final ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            final List<Future<Double>> futures = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                futures.add(pool.submit(() -> model.getLandCover(new GeoPos(50, 10))));
            }
            for (Future<Double> f : futures) {
                assertEquals(model.getDescriptor().getNoDataValue(), f.get(), 0.0);
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, model.searches.get());
        model.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testMissingAOIIsReported() throws Exception {
        final FakeModel model = new FakeModel(null);
        try {
            model.getLandCover(new GeoPos(50, 10));
            fail("IOException expected");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("setAOIGeoCoding"));
        }
        assertEquals(0, model.searches.get());
        model.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testAOI() throws Exception {
        JSONObject aoi = StacLandCoverModel.createAOI(
                LandCoverTestFiles.createProduct(10, 50, 10).getSceneGeoCoding(), new Dimension(10, 10));
        assertEquals("Polygon", aoi.get("type"));
        final JSONArray ring = (JSONArray) ((JSONArray) aoi.get("coordinates")).get(0);
        assertEquals("closed", ring.get(0), ring.get(ring.size() - 1));

        // 0.1 degrees across the antimeridian: two boxes, not a polygon around the globe
        aoi = StacLandCoverModel.createAOI(
                LandCoverTestFiles.createProduct(10, 50, 179.95).getSceneGeoCoding(), new Dimension(10, 10));
        assertEquals("MultiPolygon", aoi.get("type"));
        assertEquals(2, ((JSONArray) aoi.get("coordinates")).size());
    }

    /** a geocoding given by a function of the relative position (0..1, 0..1) that returns {lon, lat} */
    private static GeoCoding geoCoding(final java.util.function.BiFunction<Double, Double, double[]> f) {
        return (GeoCoding) java.lang.reflect.Proxy.newProxyInstance(GeoCoding.class.getClassLoader(),
                new Class<?>[]{GeoCoding.class}, (proxy, method, args) -> {
                    if (!method.getName().equals("getGeoPos")) {
                        throw new UnsupportedOperationException(method.getName());
                    }
                    final PixelPos p = (PixelPos) args[0];
                    final double[] lonLat = f.apply(p.x / 100, p.y / 100);
                    final double lon = lonLat[0];
                    if (Double.isNaN(lon)) {
                        final GeoPos invalid = new GeoPos();
                        invalid.setInvalid();
                        return invalid;
                    }
                    return new GeoPos(lonLat[1], lon > 180 ? lon - 360 : lon < -180 ? lon + 360 : lon);
                });
    }

    /** like geoCoding, but longitudes are not brought into -180..180 */
    private static GeoCoding geoCodingAsGiven(final java.util.function.BiFunction<Double, Double, double[]> f) {
        return (GeoCoding) java.lang.reflect.Proxy.newProxyInstance(GeoCoding.class.getClassLoader(),
                new Class<?>[]{GeoCoding.class}, (proxy, method, args) -> {
                    final PixelPos p = (PixelPos) args[0];
                    final double[] lonLat = f.apply(p.x / 100, p.y / 100);
                    return new GeoPos(lonLat[1], lonLat[0]);
                });
    }

    /** every position of the scene, not only its border, must be inside the search geometry */
    private static JSONObject assertCovered(final String scene, final GeoCoding geoCoding) {
        final JSONObject aoi = StacLandCoverModel.createAOI(geoCoding, new Dimension(100, 100));
        assertTrue(scene + ": servers refuse a long URL: " + aoi.toString().length(), aoi.toString().length() <= 1500);
        final java.util.regex.Matcher lon = java.util.regex.Pattern.compile("\\[(-?[0-9.E-]+),").matcher(aoi.toString());
        while (lon.find()) {
            assertTrue(scene + ": " + aoi, Math.abs(Double.parseDouble(lon.group(1))) <= 180);
        }
        for (double y = 0.5; y < 100; y += 1.5) {
            for (double x = 0.5; x < 100; x += 1.5) {
                final GeoPos pos = geoCoding.getGeoPos(new PixelPos(x, y), null);
                if (!pos.isValid()) {
                    continue;
                }
                pos.lon = pos.lon < -180 ? pos.lon + 360 : pos.lon;
                assertTrue(scene + ": " + pos.lon + ", " + pos.lat + " is not in " + aoi, contains(aoi, pos));
            }
        }
        return aoi;
    }

    private static boolean contains(final JSONObject aoi, final GeoPos geoPos) {
        // the antimeridian and the poles, on the edge of a box, count as inside
        final GeoPos pos = new GeoPos(Math.max(-89.9999, Math.min(89.9999, geoPos.lat)),
                Math.max(-179.9999, Math.min(179.9999, geoPos.lon)));
        final JSONArray coordinates = (JSONArray) aoi.get("coordinates");
        if ("Polygon".equals(aoi.get("type"))) {
            return inRing((JSONArray) coordinates.get(0), pos);
        }
        for (Object polygon : coordinates) {
            if (inRing((JSONArray) ((JSONArray) polygon).get(0), pos)) {
                return true;
            }
        }
        return false;
    }

    private static boolean inRing(final JSONArray ring, final GeoPos pos) {
        boolean inside = false;
        for (int i = 0; i + 1 < ring.size(); i++) {
            final double x0 = (Double) ((JSONArray) ring.get(i)).get(0), y0 = (Double) ((JSONArray) ring.get(i)).get(1);
            final double x1 = (Double) ((JSONArray) ring.get(i + 1)).get(0), y1 = (Double) ((JSONArray) ring.get(i + 1)).get(1);
            if ((y0 > pos.lat) != (y1 > pos.lat) && pos.lon < x0 + (pos.lat - y0) / (y1 - y0) * (x1 - x0)) {
                inside = !inside;
            }
        }
        return inside;
    }

    private static GeoCoding latLonScene(final double west, final double east, final double south, final double north) {
        return geoCoding((x, y) -> new double[]{west + x * (east - west), north - y * (north - south)});
    }

    /** a square around a point near a pole, in a polar projection; sizes in degrees from the pole */
    private static GeoCoding polarScene(final int hemisphere, final double centreX, final double centreY, final double size) {
        return geoCoding((x, y) -> {
            final double px = centreX + (x - 0.5) * size, py = centreY + (y - 0.5) * size;
            return new double[]{Math.toDegrees(Math.atan2(px, py)), hemisphere * (90 - Math.hypot(px, py))};
        });
    }

    @Test
    @STTM("SNAP-4411")
    public void testAOICoversWideAndPolarScenes() {
        assertCovered("wider than 180 degrees", latLonScene(-100, 100, -40, 60));
        assertCovered("wide, not around 0", latLonScene(-170, 30, 10, 60));
        assertCovered("wide, across the antimeridian", latLonScene(60, 300, -40, 60));
        assertCovered("global", latLonScene(-180, 180, -90, 90));
        assertCovered("global, 0 to 360", latLonScene(0, 360, -90, 90));
        assertCovered("more than once around", latLonScene(-190, 200, -40, 60));
        assertCovered("west to east flipped", latLonScene(100, -100, -40, 60));
        for (int hemisphere : new int[]{1, -1}) {
            assertCovered("pole in the centre", polarScene(hemisphere, 0, 0, 20));
            assertCovered("pole near a corner", polarScene(hemisphere, 8, -8, 20));
            assertCovered("near the pole, across the antimeridian", polarScene(hemisphere, 0, -15, 20));
        }

        for (int hemisphere : new int[]{1, -1}) {
            assertCovered("near the pole", polarScene(hemisphere, 0, 12, 20));
        }
        assertCovered("longitudes below -180", geoCodingAsGiven((x, y) -> new double[]{-200 + 10 * x, 50 - 10 * y}));

        // and not the whole globe where that is not needed
        final JSONArray boxes = (JSONArray) assertCovered("antimeridian", latLonScene(170, 190, 10, 20)).get("coordinates");
        assertEquals(2, boxes.size());
        assertEquals(170.0, (Double) ((JSONArray) ((JSONArray) ((JSONArray) boxes.get(0)).get(0)).get(0)).get(0), 0.11);
        assertEquals(-170.0, (Double) ((JSONArray) ((JSONArray) ((JSONArray) boxes.get(1)).get(0)).get(1)).get(0), 0.11);
        final JSONObject polar = assertCovered("pole", polarScene(1, 0, 0, 20));
        assertFalse("not the other latitudes", contains(polar, new GeoPos(60, 10)));
    }

    /** the edge of a scene at the antimeridian may be given as 180 or as -180 */
    @Test
    @STTM("SNAP-4411")
    public void testAOIOfScenesEndingAtTheAntimeridian() {
        for (double edge : new double[]{180, -180}) {
            final JSONObject west = assertCovered("ends at " + edge, geoCodingAsGiven((x, y) ->
                    new double[]{x == 1 ? edge : 170 + 10 * x, 50 - 10 * y}));
            assertFalse(contains(west, new GeoPos(45, 0)));
            final JSONObject east = assertCovered("starts at " + edge, geoCodingAsGiven((x, y) ->
                    new double[]{x == 0 ? edge : -180 + 10 * x, 50 - 10 * y}));
            assertFalse(contains(east, new GeoPos(45, 0)));
        }
        // the edge itself is inside, but the margin of the polygon would go beyond
        assertCovered("almost at 180", latLonScene(178, 179.9999, 40, 42));
        assertCovered("almost at -180", latLonScene(-179.9999, -178, 40, 42));
    }

    /** a tilted scene with curved edges; bend and size in degrees */
    private static GeoCoding tiltedScene(final double lon, final double lat, final double size, final double bend) {
        return geoCoding((x, y) -> {
            final double u = x - 0.5, v = y - 0.5;
            return new double[]{lon + size * (u + 0.2 * v) + bend * (1 - 4 * v * v),
                    lat + size * (0.2 * u - v) + bend * (1 - 4 * u * u)};
        });
    }

    @Test
    @STTM("SNAP-4411")
    public void testAOIIsShortAndCoversCurvedScenes() {
        for (double size : new double[]{1e-4, 0.01, 1, 3, 30, 60}) {
            for (double bend : new double[]{0, 0.001, 0.02, 0.2, -0.2}) {
                final JSONObject aoi = assertCovered("size " + size + ", bend " + bend,
                        tiltedScene(10, 5, size, bend * size));
                if (size >= 0.01) {
                    assertEquals("Polygon", aoi.get("type"));
                    assertFalse("not the box around it", contains(aoi, new GeoPos(5 + 0.59 * size, 10 - 0.59 * size)));
                }
            }
        }
        // strips of about one line: simplifying them may make them cross themselves
        final java.util.Random random = new java.util.Random(1);
        for (int i = 0; i < 300; i++) {
            final double a = random.nextDouble() - 0.5, b = random.nextDouble() - 0.5, c = 6 * random.nextDouble();
            assertCovered("strip " + i, geoCoding((x, y) ->
                    new double[]{10 + 19 * x, 20 + 8 * a * x + 4 * b * Math.sin(c * x) + 0.004 * y}));
        }
        // an irregular border, which needs many points
        final JSONObject waves = assertCovered("waves", geoCoding((x, y) -> new double[]{
                10 + 3 * x + 0.1 * Math.sin(Math.PI * y) * Math.sin(80 * y),
                50 - 3 * y + 0.1 * Math.sin(Math.PI * x) * Math.sin(80 * x)}));
        assertEquals("Polygon", waves.get("type"));
        // a border that crosses itself has no inside: the box
        assertEquals("MultiPolygon", assertCovered("bow tie", geoCoding((x, y) ->
                new double[]{10 + (x - 0.5) * (y - 0.5), 50 - y})).get("type"));
    }

    /** a geostationary disc (the part of it from y0 to y1, 0 to 1), without geolocation outside the Earth */
    private static GeoCoding disc(final double centreLon, final double y0, final double y1) {
        return geoCoding((x, y) -> {
            final double px = 2.1 * (x - 0.5), py = 2.1 * (0.5 - (y0 + y * (y1 - y0)));
            final double pz = 1 - px * px - py * py;
            return pz < 0 ? new double[]{Double.NaN, Double.NaN} :
                    new double[]{centreLon + Math.toDegrees(Math.atan2(px, Math.sqrt(pz))), Math.toDegrees(Math.asin(py))};
        });
    }

    @Test
    @STTM("SNAP-4411")
    public void testAOIOfScenesWithoutGeolocationOnTheBorder() {
        assertCovered("full disc", disc(0, 0, 1));
        assertCovered("across the antimeridian", disc(140, 0, 1));
        assertCovered("northern half", disc(0, 0, 0.5));
        assertCovered("southern part", disc(0, 0.6, 1));
        // a small scene with one corner missing is not widened much
        final JSONObject aoi = assertCovered("corner", geoCoding((x, y) ->
                x + y < 0.1 ? new double[]{Double.NaN, Double.NaN} : new double[]{10 + x, 50 - y}));
        assertFalse(contains(aoi, new GeoPos(49.5, 11.1)));
        assertNull(StacLandCoverModel.createAOI(geoCoding((x, y) -> new double[]{Double.NaN, Double.NaN}),
                new Dimension(100, 100)));
    }

    @Test
    @STTM("SNAP-4411")
    public void testCancelDuringAFailingSearchIsNotAFailure() throws Exception {
        final boolean[] canceled = {true};
        final LocalFilesModel model = new LocalFilesModel(tmp.newFolder("install"), tmp.newFolder("server")) {
            @Override
            protected StacItem[] searchItems(final JSONObject aoi) throws Exception {
                canceled[0] = true;
                return super.searchItems(aoi);
            }
        };
        model.searchError = new IOException("timeout");
        setAOI(model);
        canceled[0] = false;
        try (ProgressMonitorContext.Scope ignored = ProgressMonitorContext.use(new NullProgressMonitor() {
            @Override
            public boolean isCanceled() {
                return canceled[0];
            }
        })) {
            model.prepare();
            fail("CancellationException expected");
        } catch (CancellationException e) {
            // expected
        }
        model.searchError = null;
        model.prepare();   // not remembered as an error
        model.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testCancelStopsTheDownloadsAndIsNotAFailure() throws Exception {
        final File install = tmp.newFolder("install");
        final File server = tmp.newFolder("server");
        for (String name : new String[]{"a.tif", "b.tif", "c.tif"}) {
            LandCoverTestFiles.writeTiff(new File(server, name), 4, 50, 10, ProductData.TYPE_UINT8, 0.0, 6);
        }
        final boolean[] canceled = {false};
        final ProgressMonitor pm = new NullProgressMonitor() {
            @Override
            public boolean isCanceled() {
                return canceled[0];
            }
        };
        final LocalFilesModel model = new LocalFilesModel(install, server, "a.tif", "b.tif", "c.tif");
        model.beforeDownload = () -> canceled[0] = true;   // during the first download
        setAOI(model);
        try (ProgressMonitorContext.Scope ignored = ProgressMonitorContext.use(pm)) {
            for (int i = 0; i < 2; i++) {   // the second time it is cancelled before it starts
                try {
                    model.prepare();
                    fail("CancellationException expected");
                } catch (CancellationException e) {
                    // expected
                }
            }
        }
        assertEquals("the other files are not downloaded", 1, model.downloads.get());
        final File a = new File(install, "a.tif");
        assertTrue("closed", a.renameTo(new File(install, "x.tif")) && new File(install, "x.tif").renameTo(a));

        // the model is still usable, and the complete file is not downloaded again
        model.beforeDownload = () -> { };
        assertEquals(6.0, model.getLandCover(PIXEL_0), 0.0);
        assertEquals(3, model.downloads.get());
        model.dispose();
    }

    @Test(timeout = 60000)
    @STTM("SNAP-4411")
    public void testDisposeDoesNotWaitForDownloads() throws Exception {
        final File install = tmp.newFolder("install");
        final File server = tmp.newFolder("server");
        for (String name : new String[]{"a.tif", "b.tif", "c.tif"}) {
            LandCoverTestFiles.writeTiff(new File(server, name), 4, 50, 10, ProductData.TYPE_UINT8, 0.0, 6);
        }
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final LocalFilesModel model = new LocalFilesModel(install, server, "a.tif", "b.tif", "c.tif");
        model.beforeDownload = () -> {
            started.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
        };
        setAOI(model);
        final ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            final Future<Double> read = pool.submit(() -> model.getLandCover(PIXEL_0));
            started.await();
            model.dispose();   // used to wait for all three downloads: the test would time out here
            release.countDown();
            try {
                read.get();
                fail("a disposed model must not return a value");
            } catch (ExecutionException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("disposed"));
            }
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertEquals("the other files are not downloaded", 1, model.downloads.get());
        assertTrue("the file opened meanwhile is closed", new File(install, "a.tif").delete());
        assertDisposed(model);
    }

    private static void assertDisposed(final StacLandCoverModel model) throws Exception {
        try {
            model.getLandCover(PIXEL_0);
            fail("IOException expected");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("disposed"));
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testReadAfterDisposeFailsAndFilesAreClosed() throws Exception {
        final File install = tmp.newFolder("install");
        final File file = LandCoverTestFiles.writeTiff(new File(install, "a.tif"), 4, 50, 10, ProductData.TYPE_UINT8, 0.0, 6);
        final LocalFilesModel model = new LocalFilesModel(install, tmp.newFolder("server"), "a.tif");
        setAOI(model);
        assertEquals(6.0, model.getLandCover(PIXEL_0), 0.0);
        model.dispose();
        assertDisposed(model);
        assertTrue(file.delete());
    }

    @Test
    @STTM("SNAP-4411")
    public void testDamagedFileDownloadedAgainAndStillDamagedIsAnError() throws Exception {
        final File install = tmp.newFolder("install");
        final File server = tmp.newFolder("server");
        LandCoverTestFiles.writeTiff(new File(install, "a.tif"), 4, 50, 10, ProductData.TYPE_UINT8, 0.0, 6);
        Files.write(new File(install, "b.tif").toPath(), new byte[]{1, 2, 3});
        Files.write(new File(server, "b.tif").toPath(), new byte[]{1, 2, 3});
        final LocalFilesModel model = new LocalFilesModel(install, server, "a.tif", "b.tif");
        setAOI(model);
        for (int i = 0; i < 2; i++) {
            try {
                model.getLandCover(PIXEL_0);
                fail("IOException expected");
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("b.tif"));
            }
        }
        assertEquals("downloaded again once, not per pixel", 1, model.downloads.get());
        assertTrue("the readable file was closed", new File(install, "a.tif").delete());
        model.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testFileCutShortIsDownloadedAgain() throws Exception {
        final File install = tmp.newFolder("install");
        final File server = tmp.newFolder("server");
        final File good = LandCoverTestFiles.writeTiff(new File(server, "a.tif"), 600, 50, 10, ProductData.TYPE_UINT8, 0.0, 6);
        final byte[] bytes = Files.readAllBytes(good.toPath());
        Files.write(new File(install, "a.tif").toPath(), java.util.Arrays.copyOf(bytes, bytes.length / 2));
        final LocalFilesModel model = new LocalFilesModel(install, server, "a.tif");
        setAOI(model);
        assertEquals("the last pixel", 6.0, model.getLandCover(new GeoPos(50 - 5.995, 10 + 5.995)), 0.0);
        assertEquals(1, model.downloads.get());
        model.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testWithoutCatalogTheFilesOfAnEarlierSearchAreUsed() throws Exception {
        final File install = tmp.newFolder("install");
        final File server = tmp.newFolder("server");
        LandCoverTestFiles.writeTiff(new File(server, "a.tif"), 4, 50, 10, ProductData.TYPE_UINT8, 0.0, 6);
        LandCoverTestFiles.writeTiff(new File(server, "b.tif"), 4, 40, 10, ProductData.TYPE_UINT8, 0.0, 9);
        LocalFilesModel model = new LocalFilesModel(install, server, "a.tif", "b.tif");
        setAOI(model);
        assertEquals(6.0, model.getLandCover(PIXEL_0), 0.0);
        model.dispose();

        // offline, the same area
        model = new LocalFilesModel(install, server, "a.tif", "b.tif");
        model.searchError = new IOException("no network");
        setAOI(model);
        assertEquals(6.0, model.getLandCover(PIXEL_0), 0.0);
        assertEquals(9.0, model.getLandCover(new GeoPos(39.995, 10.005)), 0.0);
        assertEquals(0, model.downloads.get());
        model.dispose();

        // offline, another area: not known what files it needs
        model = new LocalFilesModel(install, server, "a.tif", "b.tif");
        model.searchError = new IOException("no network");
        model.setAOIGeoCoding(LandCoverTestFiles.createProduct(10, 50, 10.5).getSceneGeoCoding(), new Dimension(10, 10));
        assertOffline(model);

        // offline, one of the files is gone: not silently no-data in its area
        assertTrue(new File(install, "b.tif").delete());
        model = new LocalFilesModel(install, server, "a.tif", "b.tif");
        model.searchError = new IOException("no network");
        setAOI(model);
        assertOffline(model);
        assertTrue("closed again", new File(install, "a.tif").delete());
    }

    private static void assertOffline(final StacLandCoverModel model) throws Exception {
        try {
            model.getLandCover(PIXEL_0);
            fail("IOException expected");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("no network"));
        }
        model.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    @SuppressWarnings("unchecked")
    public void testItemsWithoutPropertiesAreKept() throws Exception {
        final LocalFilesModel model = new LocalFilesModel(tmp.newFolder("install"), tmp.newFolder("server"), "a.tif", "b.tif");
        final StacItem[] items = model.searchItems(null);
        assertArrayEquals("no version anywhere: all", items, model.filterItems(items));
        model.dispose();
    }
}
