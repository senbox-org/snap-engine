package org.esa.snap.dem.dataio.copernicus.copernicus90m;

import com.bc.ceres.core.ProgressMonitor;
import com.bc.ceres.multilevel.MultiLevelImage;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.dem.ElevationFile;

import java.awt.*;
import java.awt.geom.AffineTransform;
import java.awt.image.Raster;
import java.io.*;
import org.esa.snap.core.dataop.dem.ElevationTile;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.core.gpf.internal.TileImpl;
import eu.esa.snap.core.util.ProgressMonitorContext;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.dem.dataio.copernicus.CopernicusDownloader;
import org.esa.snap.dem.dataio.copernicus.CopernicusDirectElevationTile;
import org.esa.snap.dem.dataio.copernicus.CopernicusElevationModel;
import org.esa.snap.dem.dataio.copernicus.CopernicusElevationTile;
import org.esa.snap.dem.dataio.copernicus.GeoTiffCopernicusTileSource;
import org.esa.snap.dem.dataio.copernicus.CopernicusNoDataElevationTile;
import org.esa.snap.runtime.Config;

import java.util.concurrent.CancellationException;
import java.util.logging.Level;

public class Copernicus90mFile extends ElevationFile {

    private static final int TARGET_SIZE = 1200;
    private final CopernicusElevationModel demModel;

    public Copernicus90mFile(CopernicusElevationModel copernicusElevationModel, File localFile, ProductReader reader) {
        super(localFile, reader);
        demModel = copernicusElevationModel;
    }

    @Override
    protected void getLocalFile() throws IOException {
        if (localFile.exists()) {
            // a tile cut short (by an older, non-atomic downloader) opens, and both readers give zeros for the rest
            checkComplete(localFile);
        }
        if (Config.instance().preferences().getBoolean("snap.dem.copernicus.directReader", true) && localFile.exists()) {
            try {
                tile = createDirectTile(localFile);
                demModel.updateCache(tile);
                return;
            } catch (CancellationException e) {
                throw e;
            } catch (IOException | RuntimeException e) {
                final boolean bug = e instanceof NullPointerException || e instanceof ClassCastException;
                SystemUtils.LOG.log(bug ? Level.WARNING : Level.FINE,
                                    "Falling back to ProductReader for " + localFile.getName() + ": " + e.getMessage(), bug ? e : null);
            }
        }
        if (productReader != null) {
            super.getLocalFile();
            return;
        }
        final ProductReader lazyReader = CopernicusElevationModel.createGeoTiffReader();
        Product product = null;
        try {
            if (localFile.exists()) {
                product = lazyReader.readProductNodes(localFile, null);
            } else if (localZipFile.exists()) {
                product = lazyReader.readProductNodes(localZipFile, null);
            }
        } catch (CancellationException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IOException("Unable to read Copernicus tile " + localFile.getName() + ": " + e.getMessage(), e);
        }
        if (product != null) {
            try {
                tile = createTile(product);
            } catch (CancellationException e) {
                product.dispose();
                throw e;
            } catch (IOException | NullPointerException | ClassCastException e) {
                product.dispose();
                throw e;   // the last two are bugs, not bad files: ElevationFile reports them without a new download
            } catch (RuntimeException e) {
                product.dispose();
                throw new IOException("Unable to read Copernicus tile " + localFile.getName() + ": " + e.getMessage(), e);
            }
        }
    }

    private ElevationTile createDirectTile(final File file) throws IOException {
        final int[] tileIndices = getTileIndices(file);
        final GeoTiffCopernicusTileSource source = new GeoTiffCopernicusTileSource(file);
        try {
            final CopernicusDirectElevationTile directTile = new CopernicusDirectElevationTile(
                    demModel, source, TARGET_SIZE, TARGET_SIZE, tileIndices[0], tileIndices[1]);
            // damaged data shows only when a block is read
            directTile.setReadFailureHandler(e -> discardUnreadableLocalFile(directTile, e));
            return directTile;
        } catch (RuntimeException e) {
            source.close();
            throw e;
        }
    }

    private static int[] getTileIndices(final File file) {
        final String[] fileNameSplit = file.getName().split("_");
        final int minLat = parseSignedTileCoordinate(fileNameSplit[4]);
        final int minLon = parseSignedTileCoordinate(fileNameSplit[6]);
        return new int[]{minLon + 180, 89 - minLat};
    }

    private static int parseSignedTileCoordinate(final String token) {
        final int value = Integer.parseInt(token.substring(1));
        return token.startsWith("S") || token.startsWith("W") ? -value : value;
    }

    @Override
    protected ElevationTile createTile(final Product product) throws IOException {

        final int sourceWidth = product.getSceneRasterWidth();
        final int sourceHeight = product.getSceneRasterHeight();
        if (sourceWidth != TARGET_SIZE || sourceHeight != TARGET_SIZE) {
            final int targetWidth = TARGET_SIZE;
            final int targetHeight = TARGET_SIZE;
            final double upSamplingFactorX = (double) targetWidth / (double) sourceWidth;
            final double upSamplingFactorY = (double) targetHeight / (double) sourceHeight;
            final double noDataValue = demModel.getDescriptor().getNoDataValue();
            final float noDataFloat = (float) noDataValue;

            Product targetProduct = null;
            try {
                final Band sourceBand = product.getBandAt(0);
                final Rectangle sourceRectangle = new Rectangle(0, 0, sourceWidth, sourceHeight);
                final MultiLevelImage image = sourceBand.getSourceImage();
                final Raster awtRaster = image.getData(sourceRectangle);
                final Tile sourceTile = new TileImpl(sourceBand, awtRaster);
                final ProductData sourceData = sourceTile.getDataBuffer();

                targetProduct = new Product(product.getName(), product.getProductType(), targetWidth, targetHeight);
                final Band targetBand = new Band(sourceBand.getName(), ProductData.TYPE_FLOAT32, targetWidth, targetHeight);
                final ProductData data = targetBand.createCompatibleRasterData(targetWidth, targetHeight);
                targetBand.setRasterData(data);
                targetProduct.addBand(targetBand);
                ProductUtils.copyProductNodes(product, targetProduct);
                applyScaledGeoCoding(product, targetProduct, sourceWidth, sourceHeight, targetWidth, targetHeight);

                final float[] upSampledLine = new float[targetWidth];
                for (int ty = 0; ty < targetHeight; ++ty) {
                    final int sy = Math.min((int) (ty / upSamplingFactorY), sourceHeight - 1);
                    for (int tx = 0; tx < targetWidth; ++tx) {
                        final double sx = tx / upSamplingFactorX;
                        final int sx0 = Math.min((int) sx, sourceWidth - 1);
                        final int sx1 = Math.min(sx0 + 1, sourceWidth - 1);
                        final double mu = sx - sx0;
                        final float sv0 = sourceData.getElemFloatAt(sourceTile.getDataBufferIndex(sx0, sy));
                        if (mu == 0.0 || sx0 == sx1) {
                            upSampledLine[tx] = sv0;
                        } else {
                            final float sv1 = sourceData.getElemFloatAt(sourceTile.getDataBufferIndex(sx1, sy));
                            final boolean valid0 = !Float.isNaN(sv0) && sv0 != noDataValue;
                            final boolean valid1 = !Float.isNaN(sv1) && sv1 != noDataValue;
                            if (valid0 && valid1) {
                                upSampledLine[tx] = (float) ((1.0 - mu) * sv0 + mu * sv1);
                            } else if (!valid0 && !valid1) {
                                upSampledLine[tx] = Float.isNaN(sv0) ? Float.NaN : noDataFloat;
                            } else {
                                upSampledLine[tx] = mu < 0.5 ? sv0 : sv1;
                            }
                        }
                    }
                    targetBand.setPixels(0, ty, targetWidth, 1, upSampledLine);
                }

                tile = new CopernicusElevationTile(demModel, targetProduct);
                targetProduct = null;
            } finally {
                if (targetProduct != null) {
                    targetProduct.dispose();
                }
                product.dispose();
            }
        } else {
            tile = new CopernicusElevationTile(demModel, product);
        }
        demModel.updateCache(tile);
        return tile;
    }

    private static void applyScaledGeoCoding(final Product sourceProduct, final Product targetProduct,
                                             final int sourceWidth, final int sourceHeight,
                                             final int targetWidth, final int targetHeight) {
        final GeoCoding srcGc = sourceProduct.getSceneGeoCoding();
        if (srcGc instanceof CrsGeoCoding) {
            try {
                final CrsGeoCoding crsGc = (CrsGeoCoding) srcGc;
                final org.opengis.referencing.operation.MathTransform mt = crsGc.getImageToMapTransform();
                if (mt instanceof AffineTransform) {
                    final AffineTransform at = new AffineTransform((AffineTransform) mt);
                    at.scale((double) sourceWidth / (double) targetWidth, (double) sourceHeight / (double) targetHeight);
                    targetProduct.setSceneGeoCoding(
                            new CrsGeoCoding(crsGc.getMapCRS(), new Rectangle(targetWidth, targetHeight), at));
                }
            } catch (Exception e) {
                SystemUtils.LOG.warning("Failed to scale CrsGeoCoding for upsampled Copernicus tile: " + e.getMessage());
            }
        }
    }

    @Override
    protected Boolean getRemoteFile() throws IOException {
        return getRemoteFile(ProgressMonitorContext.getCurrentProgressMonitor());
    }

    @Override
    protected Boolean getRemoteFile(ProgressMonitor progressMonitor) throws IOException {
        try {
            String[] fileNameSplit = localFile.getName().split("_");
            String north = fileNameSplit[4];
            String east = fileNameSplit[6];
            if (Copernicus90mMissingTileIndex.isMissing(north, east)) {
                cacheNoDataTile();
                return false;
            }
            int lat = Integer.parseInt(north.substring(1));
            int lon = Integer.parseInt(east.substring(1));
            if (east.startsWith("W")) {
                lon *= -1;
            }
            if (north.startsWith("S")) {
                lat *= -1;
            }

            boolean downloaded = downloadTiles(lat, lon, 90, progressMonitor);
            if (!downloaded) {
                cacheNoDataTile();
            }
            return downloaded;
        } catch (CancellationException e) {
            throw e;
        } catch (FileNotFoundException e) {
            cacheNoDataTile();
            return false;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Failed to download Copernicus 90m tile " + localFile.getName() + ": " + e.getMessage(), e);
        }
    }

    protected boolean downloadTiles(int lat, int lon, int resolution, ProgressMonitor progressMonitor) throws Exception {
        CopernicusDownloader downloader = new CopernicusDownloader(localFile.getParentFile(), this::isClosing);
        return downloader.downloadTiles(lat, lon, resolution, progressMonitor);
    }

    protected ElevationTile createNoDataTile() {
        return new CopernicusNoDataElevationTile(demModel.getDescriptor().getNoDataValue());
    }

    private void cacheNoDataTile() {
        setMissingOnServer(createNoDataTile());
    }
}
