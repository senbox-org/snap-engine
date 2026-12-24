package org.esa.snap.dem.dataio.copernicus;

import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.dataop.dem.BaseElevationModel;
import org.esa.snap.core.dataop.dem.ElevationFile;
import org.esa.snap.core.dataop.dem.ElevationModel;
import org.esa.snap.core.dataop.dem.ElevationModelDescriptor;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.dataio.geotiff.GeoTiffProductReaderPlugIn;
import org.esa.snap.dem.dataio.EarthGravitationalModel2008;
import org.esa.snap.dem.dataio.GeoidModel;
import org.esa.snap.runtime.Config;

import java.io.File;
import java.io.IOException;

public abstract class CopernicusElevationModel extends BaseElevationModel {

    private final static GeoTiffProductReaderPlugIn plugIn = new GeoTiffProductReaderPlugIn();

    // per-thread index for the nearest-neighbour lookups next to a resolution step (see getElevation)
    private static final ThreadLocal<Resampling.Index> NEAREST_INDEX =
            ThreadLocal.withInitial(Resampling.NEAREST_NEIGHBOUR::createIndex);
    private static final ThreadLocal<GeoPos> THREAD_GEO_POS = ThreadLocal.withInitial(GeoPos::new);

    private final int stepGuardPixels;

    // Chosen once per model, so all heights of one product (every tile and the sea fill) use the same geoid:
    // EGM2008, or EGM96 while the EGM2008 grid cannot be loaded. A later successful retry of the EGM2008
    // download then applies to DEMs created afterwards instead of switching geoids part-way through a product.
    private volatile GeoidModel geoid;

    // DEM memory: the row blocks of all this model's tiles, whichever tiles they belong to
    private final CopernicusBlockBudget blockBudget = CopernicusBlockBudget.fromPreferences();

    public CopernicusElevationModel(final ElevationModelDescriptor descriptor, final Resampling resamplingMethod) {
        super(descriptor, resamplingMethod);
        this.stepGuardPixels = Math.max(2, resampling.getKernelSize() / 2 + 1);
        // DEM memory is bounded by the block budget (snap.dem.copernicus.maxCacheMB), not by this
        // tile count: a tile retains only the blocks the budget lets it keep. The count still bounds
        // open GeoTIFF readers. The default matches BaseElevationModel and SNAP 13. Never below 1:
        // updateCache() evicts down to the bound immediately after inserting, so a bound of 0 would
        // dispose every tile at the moment it is handed out and fail every read.
        setMaxCacheSize(Math.max(1,
                Config.instance().preferences().getInt("snap.dem.copernicus.maxCachedTiles", 60)));
    }

    public static ProductReader createGeoTiffReader() {
        return plugIn.createReaderInstance();
    }

    /** The memory budget shared by the row blocks of all this model's Copernicus tiles. */
    public CopernicusBlockBudget getBlockBudget() {
        return blockBudget;
    }

    /** The geoid this DEM's heights are converted with; see {@link #geoid}. */
    public GeoidModel getGeoidModel() throws IOException {
        GeoidModel g = geoid;
        if (g == null) {
            synchronized (this) {
                if (geoid == null) {
                    geoid = EarthGravitationalModel2008.instanceOrEGM96();
                    if (!(geoid instanceof EarthGravitationalModel2008)) {
                        // once per DEM model, so a session that fell back for good says so in every run's log
                        SystemUtils.LOG.warning(getDescriptor().getName() + ": heights are converted with EGM96, not "
                                                        + "EGM2008 (up to 12 m apart); see the earlier EGM2008 error");
                    }
                }
                g = geoid;
            }
        }
        return g;
    }

    /** The geoid of a Copernicus DEM model; EGM2008 (or its EGM96 fallback) for any other model. */
    public static GeoidModel geoidOf(final ElevationModel dem) throws IOException {
        return dem instanceof CopernicusElevationModel ? ((CopernicusElevationModel) dem).getGeoidModel()
                : EarthGravitationalModel2008.instanceOrEGM96();
    }

    @Override
    public double getIndexX(final GeoPos geoPos) {
        return ((geoPos.lon + 180.0) * DEGREE_RES_BY_NUM_PIXELS_PER_TILE_X_inv);
    }

    @Override
    public double getIndexY(final GeoPos geoPos) {
        return ((90.0 - geoPos.lat) * DEGREE_RES_BY_NUM_PIXELS_PER_TILE_Y_inv);
    }

    @Override
    public GeoPos getGeoPos(final PixelPos pixelPos) {
        final double pixelLat = (RASTER_HEIGHT - pixelPos.y) * DEGREE_RES_BY_NUM_PIXELS_PER_TILE_Y - 90.0;
        final double pixelLon = pixelPos.x * DEGREE_RES_BY_NUM_PIXELS_PER_TILE_X - 180.0;
        return new GeoPos(pixelLat, pixelLon);
    }

    @Override
    public double getElevation(final GeoPos geoPos) throws Exception {
        if (!Double.isFinite(geoPos.lat) || !Double.isFinite(geoPos.lon)
                || geoPos.lat > 90.0 || geoPos.lat < -90.0) {
            return NO_DATA_VALUE;
        }
        final GeoPos queryPos;
        if (geoPos.lon > 180.0 || geoPos.lon < -180.0) {
            double lon = ((geoPos.lon + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
            if (lon == -180.0 && geoPos.lon > 0.0) {
                lon = 180.0;
            }
            queryPos = THREAD_GEO_POS.get();
            queryPos.setLocation(geoPos.lat, lon);
        } else {
            queryPos = geoPos;
        }

        final double pixelY = getIndexY(queryPos);
        if (!Double.isFinite(pixelY) || pixelY < 0 || pixelY > RASTER_HEIGHT) {
            return NO_DATA_VALUE;
        }
        final double pixelX = getIndexX(queryPos);
        if (!Double.isFinite(pixelX) || pixelX < 0 || pixelX > RASTER_WIDTH) {
            return NO_DATA_VALUE;
        }

        // check whether we are close to a resolution step of the DEM (50, 60, 70, 80, 85 deg)
        final int pixelDistToEquator = Math.abs(((int) (pixelY + 0.5)) - 90 * NUM_PIXELS_PER_TILE_Y);
        final int guard = stepGuardPixels;
        final boolean closeTo50 = Math.abs(pixelDistToEquator - 50 * NUM_PIXELS_PER_TILE_Y) <= guard;
        final boolean closeTo60 = Math.abs(pixelDistToEquator - 60 * NUM_PIXELS_PER_TILE_Y) <= guard;
        final boolean closeTo70 = Math.abs(pixelDistToEquator - 70 * NUM_PIXELS_PER_TILE_Y) <= guard;
        final boolean closeTo80 = Math.abs(pixelDistToEquator - 80 * NUM_PIXELS_PER_TILE_Y) <= guard;
        final boolean closeTo85 = Math.abs(pixelDistToEquator - 85 * NUM_PIXELS_PER_TILE_Y) <= guard;

        final double elevation;
        // use nearest resampling if we are close to a resolution step
        if (closeTo50 || closeTo60 || closeTo70 || closeTo80 || closeTo85) {
            final Resampling.Index newIndex = NEAREST_INDEX.get();
            Resampling.NEAREST_NEIGHBOUR.computeCornerBasedIndex(pixelX, pixelY, RASTER_WIDTH, RASTER_HEIGHT, newIndex);
            elevation = Resampling.NEAREST_NEIGHBOUR.resample(resamplingRaster, newIndex);
        } else {
            final Resampling.Index newIndex = getThreadIndex();
            resampling.computeCornerBasedIndex(pixelX, pixelY, RASTER_WIDTH, RASTER_HEIGHT, newIndex);
            elevation = resampling.resample(resamplingRaster, newIndex);
        }

        return Double.isNaN(elevation) ? NO_DATA_VALUE : elevation;
    }

    @Override
    protected void createElevationFile(ElevationFile[][] elevationFiles, int x, int y, File demInstallDir) {

        final int minLon = x * DEGREE_RES - 180;
        final int minLat = y * DEGREE_RES - 90;

        final String fileName = createTileFilename(minLat, minLon);
        final File localFile = new File(demInstallDir, fileName);
        // Reader is created lazily only when the fallback ProductReader path is actually used.
        elevationFiles[x][NUM_Y_TILES - 1 - y] = createElevationFile(this, localFile, null);
    }

    protected abstract ElevationFile createElevationFile(final CopernicusElevationModel model,
                                                         final File localFile, final ProductReader reader);

    public String createTileFilename(double minLat, double minLon) {
        int lat = (int) Math.floor(minLat);
        int lon = (int) Math.floor(minLon);
        return createTileFilename(lat, lon);
    }

    protected abstract int getResolution();

    protected String getTileFileNamePrefix() {
        return "Copernicus_DSM_COG_"+getResolution()+"_";
    }

    private String createTileFilename(int minLat, int minLon) {
        final StringBuilder name = new StringBuilder(getTileFileNamePrefix());
        name.append(minLat < 0 ? "S" : "N");
        String latString = String.valueOf(Math.abs(minLat));
        while (latString.length() < 2) {
            latString = '0' + latString;
        }
        name.append(latString);

        name.append("_00_");

        name.append(minLon < 0 ? "W" : "E");
        String lonString = String.valueOf(Math.abs(minLon));
        while (lonString.length() < 3) {
            lonString = '0' + lonString;
        }
        name.append(lonString);
        name.append("_00_DEM.tif");

        return name.toString();
    }
}
