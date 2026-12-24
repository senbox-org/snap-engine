/*
 * Copyright (C) 2024 by SkyWatch Space Applications Inc. http://www.skywatch.com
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

import eu.esa.snap.core.util.ProgressMonitorContext;
import org.esa.snap.core.dataio.ProductReaderPlugIn;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.dataio.geotiff.GeoTiffProductReaderPlugIn;
import org.esa.snap.stac.StacClient;
import org.esa.snap.stac.StacItem;
import org.esa.snap.stac.extensions.Assets;
import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.operation.buffer.BufferOp;
import org.locationtech.jts.operation.buffer.BufferParameters;
import org.locationtech.jts.simplify.DouglasPeuckerSimplifier;

import java.awt.*;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;

/**
 * A land cover model whose files are found with a STAC search over the area of interest (see
 * {@link #setAOIGeoCoding}) and downloaded into the install folder.
 * <p>
 * The search runs once, in {@link #prepare} or else on first use. If it fails, every later call fails at once with the same error: no new search
 * per pixel. A position outside every file found is no-data. {@link #getLandCover} is thread-safe and not
 * synchronized.
 * <p>
 * The files found for an area are remembered in the install folder: when the catalog can't be reached, an area searched
 * before is read from its files, if they are all still there.
 * <p>
 * {@link #dispose} does not wait for a search or download that is running: that stops after the current file. Cancelling
 * the current {@link ProgressMonitorContext} stops it too, also within a file; it is then not a failure of the model.
 */
public class StacLandCoverModel implements LandCoverModel {

    /** points per side followed along the border; the longitudes of neighbours must be less than 180 degrees apart */
    private static final int BORDER_POINTS_PER_SIDE = 64;
    /** the search polygon is sent in the URL of the request: servers refuse a long one (HTTP 414) */
    private static final int MAX_POLYGON_POINTS = 40;
    /** coordinates are sent with 5 decimals (about 1 m) */
    private static final double COORDINATE_SCALE = 1e5;
    /** points per side of the grid used when the border has positions without geolocation */
    private static final int GRID_POINTS_PER_SIDE = 128;
    /** beyond this latitude a box is used: straight lines between the points of the border would cut off a part */
    private static final double POLAR_LATITUDE = 75;

    protected final Resampling resampling;
    private final ThreadLocal<Resampling.Index> threadIndex;
    private final ThreadLocal<PixelPos> threadPixelPos = ThreadLocal.withInitial(PixelPos::new);

    private StacClient client = null;
    protected final LandCoverModelDescriptor descriptor;
    protected volatile JSONObject aoiGeoJSON;
    private volatile boolean aoiSet = false;
    protected volatile List<FileLandCoverTile> tileList = null;
    private volatile Exception searchError = null;
    private volatile boolean disposed = false;
    /** guards the hand-over of the opened tiles to dispose; never held during a search or a download */
    private final Object tileLock = new Object();

    protected static final ProductReaderPlugIn productReaderPlugIn = new GeoTiffProductReaderPlugIn();

    public StacLandCoverModel(final LandCoverModelDescriptor descriptor, final Resampling resamplingMethod) {

        this.descriptor = descriptor;
        this.resampling = resamplingMethod != null ? resamplingMethod : Resampling.NEAREST_NEIGHBOUR;
        this.threadIndex = ThreadLocal.withInitial(resampling::createIndex);
    }

    /** closes the files; a search or download that is running closes its own files when it notices */
    public void dispose() {
        final List<FileLandCoverTile> tiles;
        synchronized (tileLock) {
            disposed = true;
            tiles = tileList;
            tileList = null;
        }
        if (tiles != null) {
            disposeAll(tiles);
        }
    }

    private static void disposeAll(final List<FileLandCoverTile> tiles) {
        for (FileLandCoverTile tile : tiles) {
            tile.dispose();
        }
    }

    private void checkNotDisposed() throws IOException {
        if (disposed) {
            throw new IOException("Land cover model " + descriptor.getName() + " has been disposed");
        }
    }

    /**
     * Inform landcover model of the target aoi
     *
     * @param geoCoding the target geocoding
     * @param rasterDim the target raster dimensions
     */
    @Override
    public void setAOIGeoCoding(final GeoCoding geoCoding, final Dimension rasterDim) {
        aoiGeoJSON = createAOI(geoCoding, rasterDim);
        aoiSet = true;
    }

    /**
     * The search geometry for a raster: a polygon of a few points around its border or, when the raster reaches the
     * antimeridian or a polar region or is wider than 180 degrees, its extent as one box or as two boxes meeting at the
     * antimeridian. If a part of the border has no geolocation (e.g. a geostationary disc), the extent is that of the
     * valid positions inside.
     *
     * @return the GeoJSON geometry, or null if the geocoding gives no valid position
     */
    static JSONObject createAOI(final GeoCoding geoCoding, final Dimension rasterDim) {
        final List<double[]> border = getBorder(geoCoding, rasterDim, BORDER_POINTS_PER_SIDE);
        if (border.size() < 4 * BORDER_POINTS_PER_SIDE) {
            return createAOIFromGrid(geoCoding, rasterDim);
        }

        // the longitude is followed along the border, without jumps at the antimeridian
        double lon = border.get(0)[0];
        double minLon = lon, maxLon = lon;
        double minLat = Double.MAX_VALUE, maxLat = -Double.MAX_VALUE;
        final Coordinate[] ring = new Coordinate[border.size() + 1];
        for (int i = 0; i < border.size(); i++) {
            final double[] p = border.get(i);
            minLat = Math.min(minLat, p[1]);
            maxLat = Math.max(maxLat, p[1]);
            minLon = Math.min(minLon, lon);
            maxLon = Math.max(maxLon, lon);
            ring[i] = new Coordinate(lon, p[1]);
            lon += lonDifference(p[0], border.get((i + 1) % border.size())[0]);
        }
        if (Math.abs(lon - border.get(0)[0]) > 180) {
            // once around the globe: a pole is inside
            minLon = -180;
            maxLon = 180;
            if (minLat > 0) {
                maxLat = 90;
            } else if (maxLat < 0) {
                minLat = -90;
            } else {
                minLat = -90;
                maxLat = 90;
            }
        }

        if (minLon < -180 || maxLon > 180 || maxLon - minLon > 180 || maxLat > POLAR_LATITUDE || minLat < -POLAR_LATITUDE) {
            return borderExtent(minLon, maxLon, minLat, maxLat);
        }
        ring[border.size()] = ring[0].copy();
        final Polygon outline = createOutline(ring, Math.max(maxLon - minLon, maxLat - minLat));
        if (outline == null) {
            return borderExtent(minLon, maxLon, minLat, maxLat);
        }

        final JSONArray points = new JSONArray();
        for (Coordinate c : outline.getExteriorRing().getCoordinates()) {
            points.add(point(Math.round(c.x * COORDINATE_SCALE) / COORDINATE_SCALE,
                    Math.round(c.y * COORDINATE_SCALE) / COORDINATE_SCALE));
        }
        final JSONArray coordinates = new JSONArray();
        coordinates.add(points);
        final JSONObject geometry = new JSONObject();
        geometry.put("type", "Polygon");
        geometry.put("coordinates", coordinates);
        return geometry;
    }

    /**
     * A polygon of few points that contains the ring: the ring is simplified, then widened by what that may have cut off.
     *
     * @return the polygon, or null if there is none, e.g. for a ring that crosses itself or one that reaches the
     * antimeridian
     */
    private static Polygon createOutline(final Coordinate[] ring, final double size) {
        final Polygon polygon = new GeometryFactory().createPolygon(ring);
        if (polygon.isEmpty() || !polygon.isValid()) {
            return null;
        }
        double tolerance = size / 1000;
        Geometry simplified = DouglasPeuckerSimplifier.simplify(polygon, tolerance);
        while (simplified.getNumPoints() > MAX_POLYGON_POINTS) {
            tolerance *= 2;
            simplified = DouglasPeuckerSimplifier.simplify(polygon, tolerance);
        }
        // (and by the rounding of the coordinates)
        final Geometry outline = BufferOp.bufferOp(simplified, 1.1 * tolerance + 1 / COORDINATE_SCALE,
                new BufferParameters(1, BufferParameters.CAP_FLAT, BufferParameters.JOIN_MITRE, 5));
        final Envelope envelope = outline.getEnvelopeInternal();
        if (!(outline instanceof Polygon) || outline.isEmpty() || envelope.getMinX() < -180 || envelope.getMaxX() > 180 ||
                !outline.covers(polygon)) {   // a strip thinner than the tolerance may lose a part
            return null;
        }
        return (Polygon) outline;
    }

    /** the extent of the valid positions of a raster, widened by what may lie between the last valid one and the next */
    private static JSONObject createAOIFromGrid(final GeoCoding geoCoding, final Dimension rasterDim) {
        final int n = GRID_POINTS_PER_SIDE;
        final List<Double> lons = new ArrayList<>();
        double minLat = Double.MAX_VALUE, maxLat = -Double.MAX_VALUE;
        double lonStep = 0, latStep = 0;
        double[][] previousRow = new double[n + 1][];
        for (int j = 0; j <= n; j++) {
            final double[][] row = new double[n + 1][];
            for (int i = 0; i <= n; i++) {
                final double[] p = getPos(geoCoding, rasterDim.width * (double) i / n, rasterDim.height * (double) j / n);
                row[i] = p;
                if (p == null) {
                    continue;
                }
                lons.add(p[0]);
                minLat = Math.min(minLat, p[1]);
                maxLat = Math.max(maxLat, p[1]);
                for (double[] neighbour : new double[][]{i > 0 ? row[i - 1] : null, previousRow[i]}) {
                    if (neighbour != null) {
                        lonStep = Math.max(lonStep, Math.abs(lonDifference(neighbour[0], p[0])));
                        latStep = Math.max(latStep, Math.abs(p[1] - neighbour[1]));
                    }
                }
            }
            previousRow = row;
        }
        if (lons.isEmpty()) {
            return null;
        }
        // the steps grow towards the edge of a disc: the last one may be more than twice the one before
        final double lonMargin = 3 * lonStep, latMargin = 3 * latStep;
        minLat = Math.max(-90, minLat - latMargin);
        maxLat = Math.min(90, maxLat + latMargin);

        // the raster lies outside the widest gap between the longitudes
        Collections.sort(lons);
        double west = lons.get(0);
        double gap = west + 360 - lons.get(lons.size() - 1);
        for (int i = 1; i < lons.size(); i++) {
            if (lons.get(i) - lons.get(i - 1) > gap) {
                gap = lons.get(i) - lons.get(i - 1);
                west = lons.get(i);
            }
        }
        if (gap <= 2 * lonMargin) {
            return extent(-180, 180, minLat, maxLat);
        }
        return extent(west - lonMargin, west + 360 - gap + lonMargin, minLat, maxLat);
    }

    /** the extent of a border, widened a little: it may bulge between the points; not across the antimeridian for that */
    private static JSONObject borderExtent(final double minLon, final double maxLon, final double minLat, final double maxLat) {
        final double lonMargin = (maxLon - minLon) / 200, latMargin = (maxLat - minLat) / 200;
        return extent(minLon >= -180 ? Math.max(-180, minLon - lonMargin) : minLon - lonMargin,
                maxLon <= 180 ? Math.min(180, maxLon + lonMargin) : maxLon + lonMargin,
                Math.max(-90, minLat - latMargin), Math.min(90, maxLat + latMargin));
    }

    /** one box, or two where the longitudes (within -540 to 540) go beyond the antimeridian */
    private static JSONObject extent(final double west, final double east, final double south, final double north) {
        if (east - west >= 360) {
            return boxes(box(-180, south, 180, north));
        }
        final double shift = west < -180 ? 360 : west >= 180 ? -360 : 0;
        final double minLon = west + shift, maxLon = east + shift;
        if (maxLon > 180) {
            return boxes(box(minLon, south, 180, north), box(-180, south, maxLon - 360, north));
        }
        return boxes(box(minLon, south, maxLon, north));
    }

    /** @return the valid positions (lon, lat) along the border of a raster, in order, n per side */
    private static List<double[]> getBorder(final GeoCoding geoCoding, final Dimension rasterDim, final int n) {
        final int w = rasterDim.width;
        final int h = rasterDim.height;
        final List<double[]> lonLats = new ArrayList<>(4 * n + 1);
        for (int i = 0; i < n; i++) addPos(geoCoding, w * (double) i / n, 0, lonLats);
        for (int i = 0; i < n; i++) addPos(geoCoding, w, h * (double) i / n, lonLats);
        for (int i = 0; i < n; i++) addPos(geoCoding, w - w * (double) i / n, h, lonLats);
        for (int i = 0; i < n; i++) addPos(geoCoding, 0, h - h * (double) i / n, lonLats);
        return lonLats;
    }

    /** the shorter way from one longitude to another, -180 to 180 degrees */
    private static double lonDifference(final double from, final double to) {
        final double d = to - from;
        return d > 180 ? d - 360 : d < -180 ? d + 360 : d;
    }

    private static JSONObject boxes(final JSONArray... boxes) {
        final JSONArray polygons = new JSONArray();
        Collections.addAll(polygons, boxes);
        final JSONObject geometry = new JSONObject();
        geometry.put("type", "MultiPolygon");
        geometry.put("coordinates", polygons);
        return geometry;
    }

    private static void addPos(final GeoCoding geoCoding, final double x, final double y, final List<double[]> out) {
        final double[] pos = getPos(geoCoding, x, y);
        if (pos != null) {
            out.add(pos);
        }
    }

    /** @return the position (lon from -180 to 180, lat), or null if it is not valid */
    private static double[] getPos(final GeoCoding geoCoding, final double x, final double y) {
        final GeoPos geoPos = geoCoding.getGeoPos(new PixelPos(x, y), null);
        if (geoPos == null || !geoPos.isValid()) {
            return null;
        }
        final double lon = geoPos.lon;
        return new double[]{lon >= -180 && lon <= 180 ? lon : lon - 360 * Math.floor((lon + 180) / 360), geoPos.lat};
    }

    private static JSONArray point(final double lon, final double lat) {
        final JSONArray p = new JSONArray();
        p.add(lon);
        p.add(lat);
        return p;
    }

    /** a polygon (list of rings) for a lon/lat box, rounded outwards */
    private static JSONArray box(final double west, final double south, final double east, final double north) {
        final double lon0 = Math.floor(west * COORDINATE_SCALE) / COORDINATE_SCALE;
        final double lat0 = Math.floor(south * COORDINATE_SCALE) / COORDINATE_SCALE;
        final double lon1 = Math.ceil(east * COORDINATE_SCALE) / COORDINATE_SCALE;
        final double lat1 = Math.ceil(north * COORDINATE_SCALE) / COORDINATE_SCALE;
        final JSONArray ring = new JSONArray();
        ring.add(point(lon0, lat0));
        ring.add(point(lon1, lat0));
        ring.add(point(lon1, lat1));
        ring.add(point(lon0, lat1));
        ring.add(point(lon0, lat0));
        final JSONArray polygon = new JSONArray();
        polygon.add(ring);
        return polygon;
    }

    @Override
    public LandCoverModelDescriptor getDescriptor() {
        return descriptor;
    }

    @Override
    public Resampling getResampling() {
        return resampling;
    }

    /**
     * The value of the first tile, in search order, with data at the position: where tiles overlap (e.g. a tile padded
     * with no-data beyond its UTM zone) the result does not depend on the thread or on the previous position.
     */
    @Override
    public double getLandCover(final GeoPos geoPos) throws Exception {
        final List<FileLandCoverTile> tiles = getTiles();
        final GeoPos pos = FileLandCoverModel.normalize(geoPos);
        final PixelPos pix = threadPixelPos.get();
        final double noData = descriptor.getNoDataValue();
        for (FileLandCoverTile tile : tiles) {
            if (tile.getPixelPos(pos, pix)) {
                final double value = sample(tile, pix);
                if (value != noData) {
                    return value;
                }
            }
        }
        checkNotDisposed();
        return noData;
    }

    private double sample(final FileLandCoverTile tile, final PixelPos pix) throws Exception {
        final Resampling.Index index = threadIndex.get();
        resampling.computeIndex(pix.x, pix.y, tile.getWidth(), tile.getHeight(), index);
        final double value = resampling.resample(tile, index);
        return Double.isNaN(value) ? descriptor.getNoDataValue() : value;
    }

    @Override
    public void prepare() throws IOException {
        getTiles();
    }

    private List<FileLandCoverTile> getTiles() throws IOException {
        final List<FileLandCoverTile> tiles = tileList;
        if (tiles != null) {
            return tiles;
        }
        return search();
    }

    private synchronized List<FileLandCoverTile> search() throws IOException {
        final List<FileLandCoverTile> current = tileList;
        if (current != null) {
            return current;
        }
        checkNotDisposed();
        if (searchError != null) {
            throw new IOException("Land cover " + descriptor.getName() + " is not available: " +
                    searchError.getMessage(), searchError);
        }
        try {
            final JSONObject aoi = aoiGeoJSON;
            if (aoi == null) {
                throw new IOException(aoiSet ? "The product has no valid geographical position" :
                        "No area of interest: setAOIGeoCoding must be called before the land cover is read");
            }
            final List<FileLandCoverTile> tiles = Collections.unmodifiableList(findTiles(aoi));
            synchronized (tileLock) {
                if (!disposed) {
                    tileList = tiles;
                    return tiles;
                }
            }
            disposeAll(tiles);
            throw new IOException("Land cover model " + descriptor.getName() + " has been disposed");
        } catch (CancellationException e) {
            throw e;   // not a failure: the next call may search again
        } catch (Exception e) {
            ProgressMonitorContext.checkCanceled();   // cancelled while it was failing
            searchError = e;
            throw new IOException("Land cover " + descriptor.getName() + " is not available: " + e.getMessage(), e);
        }
    }

    /** searches and downloads the files of an area; without the catalog, opens those found by an earlier search */
    private List<FileLandCoverTile> findTiles(final JSONObject aoi) throws Exception {
        final StacItem[] results;
        try {
            ProgressMonitorContext.checkCanceled();
            results = filterItems(searchItems(aoi));
        } catch (CancellationException e) {
            throw e;
        } catch (Exception e) {
            ProgressMonitorContext.checkCanceled();
            final List<FileLandCoverTile> tiles = disposed ? null : openRememberedFiles(aoi);
            if (tiles == null) {
                throw e;
            }
            SystemUtils.LOG.warning("Land cover " + descriptor.getName() + ": the search failed (" + e.getMessage() +
                    "); using the files found by an earlier search of the same area");
            return tiles;
        }
        final List<String> fileNames = new ArrayList<>();
        final List<FileLandCoverTile> tiles = downloadAssets(results, fileNames);
        if (tiles.isEmpty() && results.length > 0) {
            // no "nothing here": the catalog has files, but under names not known here
            throw new IOException("Land cover " + descriptor.getName() + ": none of the " + results.length +
                    " items found has a data file");
        }
        if (tiles.isEmpty()) {
            SystemUtils.LOG.warning("Land cover " + descriptor.getName() + " has no files in the area of the product: " +
                    "it is returned as no-data");
        } else {
            StacSearchMemory.save(descriptor.getInstallDir(), aoi, fileNames);
        }
        return tiles;
    }

    /** @return the tiles of an earlier search of the same area, or null if it is not known or a file can't be read */
    private List<FileLandCoverTile> openRememberedFiles(final JSONObject aoi) {
        final List<FileLandCoverTile> tiles = new ArrayList<>();
        for (String fileName : StacSearchMemory.load(descriptor.getInstallDir(), aoi)) {
            final File localFile = new File(descriptor.getInstallDir(), fileName);
            FileLandCoverTile tile = null;
            try {
                tile = localFile.isFile() ? openTile(localFile) : null;
            } catch (IOException e) {
                SystemUtils.LOG.warning(e.getMessage());
            }
            if (tile == null) {
                disposeAll(tiles);
                return null;   // a part of the area would be missing
            }
            tiles.add(tile);
        }
        limitCaches(tiles);
        return tiles.isEmpty() ? null : tiles;
    }

    /**
     * Searches the descriptor's collection for the items intersecting the area of interest.
     */
    protected StacItem[] searchItems(final JSONObject aoi) throws Exception {
        final StacClient client = getClient();
        final String collectionId = descriptor.getCollectionId();
        if (!client.getCatalog().containsCollection(collectionId)) {
            throw new IOException("Collection " + collectionId + " not found at " + descriptor.getArchiveUrl());
        }
        return client.search(new String[]{collectionId}, aoi, null);
    }

    private StacClient getClient() {
        if (client == null) {
            client = new StacClient(descriptor.getArchiveUrl().toString());
        }
        return client;
    }

    protected StacItem[] filterItems(final StacItem[] items) {
        final List<StacItem> filteredItems = new ArrayList<>();
        for(StacItem item : items) {
            final JSONObject properties = item.getProperties();
            final Object version = properties == null ? null : properties.get("esa_worldcover:product_version");
            if ("2.0.0".equals(version)) {
                filteredItems.add(item);
            }
        }
        if(filteredItems.isEmpty()) {
            return items;
        }
        return filteredItems.toArray(new StacItem[0]);
    }

    protected String[] filterAssets(final String[] assetsIds) {
        final List<String> filteredAssetsIds = new ArrayList<>();
        for(String assetID : assetsIds) {
            if(assetID.equals("data") || assetID.equals("map")) {
                filteredAssetsIds.add(assetID);
            }
        }
        return filteredAssetsIds.toArray(new String[0]);
    }

    /**
     * Opens the files of the assets, downloading those not in the install folder. A local file that cannot be read
     * (e.g. left damaged by an older version) is downloaded again, once.
     */
    private List<FileLandCoverTile> downloadAssets(final StacItem[] results, final List<String> fileNames) throws Exception {
        final List<FileLandCoverTile> tiles = new ArrayList<>();
        SystemUtils.LOG.info("Land cover " + descriptor.getName() + ": " + results.length + " files cover the area");
        try {
            for (StacItem item : results) {
                final String[] assetIds = filterAssets(item.listAssetIds());
                if (assetIds.length == 0) {
                    SystemUtils.LOG.warning("Land cover " + descriptor.getName() + ": item " + item.getId() +
                            " has no data file; its area is returned as no-data unless another file covers it");
                }
                for (String assetID : assetIds) {
                    checkNotDisposed();
                    ProgressMonitorContext.checkCanceled();
                    final Assets.Asset asset = item.getAsset(assetID);
                    String fileName = asset.getFileName();
                    if (fileName.contains("?")) {
                        fileName = fileName.substring(0, fileName.indexOf('?'));
                    }
                    final File localFile = new File(descriptor.getInstallDir(), fileName);
                    if (!localFile.exists()) {
                        downloadAsset(asset, descriptor.getInstallDir());
                    }
                    FileLandCoverTile tile = openTile(localFile);
                    if (tile == null) {
                        SystemUtils.LOG.warning("Unable to read " + localFile + ": downloading it again");
                        Files.deleteIfExists(localFile.toPath());
                        downloadAsset(asset, descriptor.getInstallDir());
                        tile = openTile(localFile);
                        if (tile == null) {
                            throw new IOException("Unable to read land cover file " + localFile);
                        }
                    }
                    tiles.add(tile);
                    fileNames.add(fileName);
                }
            }
        } catch (Exception e) {
            disposeAll(tiles);
            throw e;
        }
        limitCaches(tiles);
        return tiles;
    }

    private static void limitCaches(final List<FileLandCoverTile> tiles) {
        for (FileLandCoverTile tile : tiles) {
            tile.limitCache(CACHE_BYTES / tiles.size());
        }
    }

    /** cache budget of all files together */
    private static final long CACHE_BYTES = 512L * 1024 * 1024;

    /** @return the opened tile, or null if the file cannot be read to its end */
    private FileLandCoverTile openTile(final File localFile) throws IOException {
        final FileLandCoverTile tile = new FileLandCoverTile(this, localFile, null,
                productReaderPlugIn.createReaderInstance(), ".tif");
        try {
            if (tile.load()) {
                tile.checkReadable();
                return tile;
            }
        } catch (IOException e) {
            SystemUtils.LOG.warning(e.getMessage());
        }
        tile.dispose();
        return null;
    }

    protected File downloadAsset(final Assets.Asset asset, final File folder) throws IOException {
        return getClient().downloadAsset(asset, folder);
    }

    @Override
    public PixelPos getIndex(final GeoPos geoPos) {
        return null;
    }

    @Override
    public GeoPos getGeoPos(final PixelPos pixelPos) {
        return null;
    }

    /** not supported: this model has no single reference raster */
    @Override
    public float getSample(double pixelX, double pixelY) {
        throw new UnsupportedOperationException("getSample is not supported by " + getClass().getSimpleName());
    }

    /** not supported: this model has no single reference raster */
    @Override
    public boolean getSamples(final int[] x, final int[] y, final double[][] samples) {
        throw new UnsupportedOperationException("getSamples is not supported by " + getClass().getSimpleName());
    }
}
