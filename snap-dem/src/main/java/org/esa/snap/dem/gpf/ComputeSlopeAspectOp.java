/*
 * Copyright (C) 2020 by SkyWatch Space Applications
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
package org.esa.snap.dem.gpf;

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.snap.core.util.ProgressMonitorContext;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.core.datamodel.*;
import org.esa.snap.core.dataop.dem.ElevationModel;
import org.esa.snap.core.dataop.dem.ElevationModelDescriptor;
import org.esa.snap.core.dataop.dem.ElevationModelRegistry;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.core.dataop.resamp.ResamplingFactory;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.core.gpf.annotations.Parameter;
import org.esa.snap.core.gpf.annotations.SourceProduct;
import org.esa.snap.core.gpf.annotations.TargetProduct;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.dem.dataio.DEMFactory;
import org.esa.snap.dem.dataio.FileElevationModel;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.eo.Constants;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.gpf.TileGeoreferencing;
import org.esa.snap.engine_utilities.gpf.TileIndex;
import org.esa.snap.engine_utilities.eo.GeoUtils;

import java.awt.Rectangle;
import java.io.File;
import java.util.Map;
import java.util.concurrent.CancellationException;

/**
 * This operator computes slope and aspect from DEM for a given source product.
 */

@OperatorMetadata(alias = "Compute-Slope-Aspect",
        category = "Raster/DEM Tools",
        authors = "Jun Lu, Luis Veci",
        copyright = "Copyright (C)  2020 by SkyWatch Space Applications",
        description = "Compute Slope and Aspect from DEM")
public final class ComputeSlopeAspectOp extends Operator {

    @SourceProduct(alias = "source")
    private Product sourceProduct;

    @TargetProduct
    private Product targetProduct;

    @Parameter(description = "The digital elevation model.", defaultValue = "SRTM 1Sec HGT", label = "Digital Elevation Model")
    private String demName = "SRTM 1Sec HGT";

    @Parameter(defaultValue = ResamplingFactory.BILINEAR_INTERPOLATION_NAME, label = "DEM Resampling Method")
    private String demResamplingMethod = ResamplingFactory.BILINEAR_INTERPOLATION_NAME;

    @Parameter(label = "External DEM")
    private File externalDEMFile = null;

    @Parameter(label = "DEM No Data Value", defaultValue = "0")
    private double externalDEMNoDataValue = 0;

    @Parameter(label = "External DEM Apply EGM", defaultValue = "false")
    private Boolean externalDEMApplyEGM = false;

    @Parameter(label = "Elevation Band Name", defaultValue = "elevation")
    private String demBandName = "elevation";


    private volatile ElevationModel dem = null;
    private int sourceImageWidth = 0;
    private int sourceImageHeight = 0;
    private volatile boolean isElevationModelAvailable = false;
    private volatile boolean disposed = false;
    private boolean useExternalDEM = false;
    private volatile double demNoDataValue = 0.0; // no data value for DEM
    private volatile long demNoDataBits = Double.doubleToLongBits(0.0);
    private boolean demNoDataUsed = true;
    private static final float SLOPE_ASPECT_NO_DATA = Float.NaN;
    private double rangeSpacing = 0.0;
    private double azimuthSpacing = 0.0;
    private Band demBand = null; // source band
    private Band elevationBand = null; // target band
    private Band slopeBand = null; // target band
    private Band aspectBand = null; // target band

    /**
     * Initializes this operator and sets the one and only target product.
     * <p>The target product can be either defined by a field of type {@link Product} annotated with the
     * {@link TargetProduct TargetProduct} annotation or
     * by calling {@link #setTargetProduct} method.</p>
     * <p>The framework calls this method after it has created this operator.
     * Any client code that must be performed before computation of tile data
     * should be placed here.</p>
     *
     * @throws OperatorException If an error occurs during operator initialisation.
     * @see #getTargetProduct()
     */
    @Override
    public void initialize() throws OperatorException {
        try {
            // GraphProcessor computes the tile stacks of the first band's tiles only: with a smaller first band most
            // of slope and aspect would silently stay empty
            ensureSingleRasterSize(sourceProduct);

            getPixelSpacings();

            checkDEM();

            createTargetProduct();

            updateMetadata();

        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    @Override
    public void doExecute(ProgressMonitor pm) throws OperatorException {
        pm.beginTask("Initializing Elevation Model", 1);
        try {
            if (demBand == null) {
                getElevationModel();
                elevationBand.setNoDataValue(demNoDataValue);
                elevationBand.setNoDataValueUsed(demNoDataUsed);
            }
            pm.worked(1);
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        } finally {
            pm.done();
        }
    }

    @Override
    public synchronized void dispose() {
        disposed = true;
        if (dem != null) {
            dem.dispose();
            dem = null;
        }
        isElevationModelAvailable = false;
        super.dispose();
    }

    private void getPixelSpacings() {

        // The metadata give metres on the ground only for detected SAR images in ground range. For a map-projected
        // product they do not tell its x from its y spacing (degrees are not equally long), and slant range is no
        // ground distance: there the geocoding gives the spacing, at every place (see ImageAxes).
        final GeoCoding geoCoding = sourceProduct.getSceneGeoCoding();
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(sourceProduct);
        final boolean groundRange = absRoot != null && !(geoCoding instanceof CrsGeoCoding)
                && absRoot.getAttributeInt(AbstractMetadata.srgr_flag, 0) == 1 && !isMapProjected(absRoot);
        if (absRoot != null && (geoCoding == null || groundRange)) {
            rangeSpacing = absRoot.getAttributeDouble(AbstractMetadata.range_spacing, AbstractMetadata.NO_METADATA);
            azimuthSpacing = absRoot.getAttributeDouble(AbstractMetadata.azimuth_spacing, AbstractMetadata.NO_METADATA);
        }

        if (rangeSpacing == AbstractMetadata.NO_METADATA || azimuthSpacing == AbstractMetadata.NO_METADATA ||
                !(rangeSpacing > 0.0) || !(azimuthSpacing > 0.0)) {
            if (geoCoding == null) {
                throw new OperatorException("Unable to determine positive pixel spacing for source product.");
            }
            rangeSpacing = 0.0;
            azimuthSpacing = 0.0;
        }
    }

    private static boolean isMapProjected(final MetadataElement absRoot) {
        final String projection = absRoot.getAttributeString(AbstractMetadata.map_projection, "").trim();
        return !projection.isEmpty() && !projection.equals(AbstractMetadata.NO_METADATA_STRING.trim());
    }

    public static double getResolutionXAtCentre(final Product product) {
        final GeoCoding geoCoding = product.getSceneGeoCoding();
        if (geoCoding == null) {
            throw new OperatorException("Source product has no geocoding.");
        }
        final int width = product.getSceneRasterWidth();
        if (width < 2) {
            return 0.0;
        }
        final int centreX = width / 2;
        final int centreY = product.getSceneRasterHeight() / 2;
        final int halfX = Math.min(200, Math.min(centreX, width - 1 - centreX));
        final int x1 = halfX > 0 ? centreX - halfX : 0;
        final int x2 = halfX > 0 ? centreX + halfX : width - 1;

        final GeoPos geoPosX1 = geoCoding.getGeoPos(new PixelPos(x1, centreY), null);
        final GeoPos geoPosX2 = geoCoding.getGeoPos(new PixelPos(x2, centreY), null);
        final GeoUtils.DistanceHeading distX = GeoUtils.vincenty_inverse(geoPosX1, geoPosX2);

        return distX.distance / (x2 - x1);
    }

    public static double getResolutionYAtCentre(final Product product) {
        final GeoCoding geoCoding = product.getSceneGeoCoding();
        if (geoCoding == null) {
            throw new OperatorException("Source product has no geocoding.");
        }
        final int height = product.getSceneRasterHeight();
        if (height < 2) {
            return 0.0;
        }
        final int centreX = product.getSceneRasterWidth() / 2;
        final int centreY = height / 2;
        final int halfY = Math.min(200, Math.min(centreY, height - 1 - centreY));
        final int y1 = halfY > 0 ? centreY - halfY : 0;
        final int y2 = halfY > 0 ? centreY + halfY : height - 1;

        final GeoPos geoPosY1 = geoCoding.getGeoPos(new PixelPos(centreX, y1), null);
        final GeoPos geoPosY2 = geoCoding.getGeoPos(new PixelPos(centreX, y2), null);
        final GeoUtils.DistanceHeading distY = GeoUtils.vincenty_inverse(geoPosY1, geoPosY2);

        return distY.distance / (y2 - y1);
    }

    private void checkDEM() throws Exception {
        if (demName == null || demName.isEmpty()) {
            throw new OperatorException("DEM name is not specified.");
        }
        if (demBandName == null || demBandName.isEmpty()) {
            demBandName = "elevation";
        }
        if (externalDEMApplyEGM == null) {
            externalDEMApplyEGM = false;
        }

        if ("Band DEM".equals(demName)) {
            demBand = sourceProduct.getBand(demBandName);
            if (demBand == null) {
                throw new OperatorException("Source product does not have an elevation band named " + demBandName);
            }
            if (demBand.getRasterWidth() != sourceProduct.getSceneRasterWidth()
                    || demBand.getRasterHeight() != sourceProduct.getSceneRasterHeight()) {
                throw new OperatorException("The elevation band " + demBandName + " must have the size of the product");
            }
            demNoDataUsed = demBand.isNoDataValueUsed();
            demNoDataValue = demBand.getGeophysicalNoDataValue();
            demNoDataBits = Double.doubleToLongBits(demNoDataValue);
            return;
        }

        // As in AddElevationOp: the desktop UI never removes a file when the user switches back to another DEM
        useExternalDEM = demName.contains(AddElevationOp.externalDEMStr);
        if (useExternalDEM && externalDEMFile == null) {
            throw new OperatorException("External DEM file is not found");
        }
        if (!useExternalDEM && externalDEMFile != null) {
            SystemUtils.LOG.warning(getId() + ": using the DEM " + demName + ", not the file " + externalDEMFile
                                            + "; select \"" + AddElevationOp.externalDEMStr + "\" as DEM to use the file");
        }

        final Resampling selectedResampling = ResamplingFactory.createResampling(demResamplingMethod);
        if (selectedResampling == null) {
            throw new OperatorException("Resampling method " + demResamplingMethod + " is invalid");
        }

        if (useExternalDEM) {
            demNoDataUsed = true;
            demNoDataValue = externalDEMNoDataValue;
            demNoDataBits = Double.doubleToLongBits(demNoDataValue);
        } else {
            DEMFactory.checkIfDEMInstalled(demName);
            DEMFactory.validateDEM(demName, sourceProduct);
            final ElevationModelRegistry registry = ElevationModelRegistry.getInstance();
            ElevationModelDescriptor descriptor = registry.getDescriptor(demName);
            if (descriptor == null && demName.contains(DEMFactory.AUTODEM)) {
                descriptor = registry.getDescriptor(DEMFactory.getProperDEMName(demName));
            }
            if (descriptor != null) {
                demNoDataUsed = true;
                demNoDataValue = descriptor.getNoDataValue();
                demNoDataBits = Double.doubleToLongBits(demNoDataValue);
            }
        }
    }

    /**
     * Create target product.
     */
    private void createTargetProduct() {

        sourceImageWidth = sourceProduct.getSceneRasterWidth();
        sourceImageHeight = sourceProduct.getSceneRasterHeight();

        targetProduct = new Product(sourceProduct.getName(),
                sourceProduct.getProductType(),
                sourceImageWidth,
                sourceImageHeight);

        ProductUtils.copyProductNodes(sourceProduct, targetProduct);
        ProductUtils.copyPreferredTileSize(sourceProduct, targetProduct);

        addSelectedBands();
    }

    private void addSelectedBands() {

        for (Band band : sourceProduct.getBands()) {
            final String name = band.getName();
            if (name.equals(demBandName) || name.equals("slope") || name.equals("aspect")
                    || targetProduct.containsBand(name)) {   // copyProductNodes has copied the flag bands
                continue;
            }
            if (band instanceof VirtualBand) {
                ProductUtils.copyVirtualBand(targetProduct, (VirtualBand) band, name);
            } else {
                ProductUtils.copyBand(name, sourceProduct, targetProduct, true);
            }
        }

        slopeBand = new Band("slope", ProductData.TYPE_FLOAT32, sourceImageWidth, sourceImageHeight);
        slopeBand.setUnit(Unit.DEGREES);
        slopeBand.setNoDataValue(SLOPE_ASPECT_NO_DATA);
        slopeBand.setNoDataValueUsed(true);
        targetProduct.addBand(slopeBand);

        aspectBand = new Band("aspect", ProductData.TYPE_FLOAT32, sourceImageWidth, sourceImageHeight);
        aspectBand.setUnit(Unit.DEGREES);
        aspectBand.setNoDataValue(SLOPE_ASPECT_NO_DATA);
        aspectBand.setNoDataValueUsed(true);
        targetProduct.addBand(aspectBand);

        elevationBand = new Band(demBandName, ProductData.TYPE_FLOAT32, sourceImageWidth, sourceImageHeight);
        elevationBand.setUnit(Unit.METERS);
        elevationBand.setNoDataValue(demNoDataValue);
        elevationBand.setNoDataValueUsed(demNoDataUsed);
        targetProduct.addBand(elevationBand);
    }

    private void updateMetadata() {

        final MetadataElement absTgt = AbstractMetadata.getAbstractedMetadata(targetProduct);
        if (absTgt == null) {
            return;
        }

        if (demBand != null) {
            AbstractMetadata.setAttribute(absTgt, AbstractMetadata.DEM, demName);
        } else if (useExternalDEM) { // if external DEM file is specified by user
            AbstractMetadata.setAttribute(absTgt, AbstractMetadata.DEM, externalDEMFile.getPath());
            absTgt.setAttributeDouble("external DEM no data value", externalDEMNoDataValue);
        } else {
            AbstractMetadata.setAttribute(absTgt, AbstractMetadata.DEM, demName);
        }

        absTgt.setAttributeString("DEM resampling method", demResamplingMethod);
    }


    /**
     * Called by the framework in order to compute the stack of tiles for the given target bands.
     * <p>The default implementation throws a runtime exception with the message "not implemented".</p>
     *
     * @param targetTiles     The current tiles to be computed for each target band.
     * @param targetRectangle The area in pixel coordinates to be computed (same for all rasters in <code>targetRasters</code>).
     * @param pm              A progress monitor which should be used to determine computation cancelation requests.
     * @throws OperatorException if an error occurs during computation of the target rasters.
     */
    @Override
    public void computeTileStack(Map<Band, Tile> targetTiles, Rectangle targetRectangle, ProgressMonitor pm)
            throws OperatorException {

        final int x0 = targetRectangle.x;
        final int y0 = targetRectangle.y;
        final int w = targetRectangle.width;
        final int h = targetRectangle.height;

        try (ProgressMonitorContext.Scope ignored = ProgressMonitorContext.use(pm)) {
            if (!isElevationModelAvailable && demBand == null) {
                getElevationModel();
            }

            final int extTileHeight = h + 2;
            final int extTileWidth = w + 2;
            final double[][] localDEM = new double[extTileHeight][extTileWidth];
            final boolean valid;
            if (demBand == null) {
                final TileGeoreferencing tileGeoRef = new TileGeoreferencing(
                        targetProduct, x0 - 1, y0 - 1, extTileWidth, extTileHeight);
                valid = DEMFactory.getLocalDEM(dem, demNoDataValue, demResamplingMethod, tileGeoRef,
                        x0, y0, w, h, sourceProduct, true, localDEM, pm);
            } else {
                getLocalDEMFromBand(x0, y0, w, h, localDEM);
                valid = true;
            }

            final Tile slopeTile = targetTiles.get(slopeBand);
            final Tile aspectTile = targetTiles.get(aspectBand);
            final Tile elevationTile = targetTiles.get(elevationBand);
            final ProductData slopeData = slopeTile.getDataBuffer();
            final ProductData aspectData = aspectTile.getDataBuffer();
            final ProductData elevationData = elevationTile.getDataBuffer();
            final TileIndex slopeIndex = new TileIndex(slopeTile);
            final TileIndex aspectIndex = new TileIndex(aspectTile);
            final TileIndex elevationIndex = new TileIndex(elevationTile);

            final int ymax = y0 + h;
            final int xmax = x0 + w;

            if (!valid) {
                final float elevFill = (float) demNoDataValue;
                for (int y = y0; y < ymax; ++y) {
                    ProgressMonitorContext.checkCanceled(pm);
                    slopeIndex.calculateStride(y);
                    aspectIndex.calculateStride(y);
                    elevationIndex.calculateStride(y);
                    for (int x = x0; x < xmax; ++x) {
                        slopeData.setElemFloatAt(slopeIndex.getIndex(x), SLOPE_ASPECT_NO_DATA);
                        aspectData.setElemFloatAt(aspectIndex.getIndex(x), SLOPE_ASPECT_NO_DATA);
                        elevationData.setElemFloatAt(elevationIndex.getIndex(x), elevFill);
                    }
                }
                return;
            }

            final ImageAxes axes = demBand != null && targetProduct.getSceneGeoCoding() == null ? null
                    : new ImageAxes(targetProduct.getSceneGeoCoding(), sourceImageWidth, sourceImageHeight,
                                    rangeSpacing, azimuthSpacing, targetRectangle);
            // without a geocoding image up counts as north
            final double[] axis = {rangeSpacing, 0.0, 0.0, -azimuthSpacing};
            final long noDataBits = demNoDataBits;
            final boolean checkNoData = demNoDataUsed;

            for (int y = y0; y < ymax; ++y) {
                ProgressMonitorContext.checkCanceled(pm);
                slopeIndex.calculateStride(y);
                aspectIndex.calculateStride(y);
                elevationIndex.calculateStride(y);
                final int r0 = y - y0;
                final double[] row0 = localDEM[r0];
                final double[] row1 = localDEM[r0 + 1];
                final double[] row2 = localDEM[r0 + 2];

                for (int x = x0; x < xmax; ++x) {
                    final int c0 = x - x0;
                    final double z00 = row0[c0];
                    final double z01 = row0[c0 + 1];
                    final double z02 = row0[c0 + 2];
                    final double z10 = row1[c0];
                    final double z11 = row1[c0 + 1];
                    final double z12 = row1[c0 + 2];
                    final double z20 = row2[c0];
                    final double z21 = row2[c0 + 1];
                    final double z22 = row2[c0 + 2];

                    elevationData.setElemFloatAt(elevationIndex.getIndex(x), (float) z11);

                    if (isInvalid(z00, checkNoData, noDataBits) || isInvalid(z01, checkNoData, noDataBits)
                            || isInvalid(z02, checkNoData, noDataBits) || isInvalid(z10, checkNoData, noDataBits)
                            || isInvalid(z11, checkNoData, noDataBits) || isInvalid(z12, checkNoData, noDataBits)
                            || isInvalid(z20, checkNoData, noDataBits) || isInvalid(z21, checkNoData, noDataBits)
                            || isInvalid(z22, checkNoData, noDataBits)) {
                        slopeData.setElemFloatAt(slopeIndex.getIndex(x), SLOPE_ASPECT_NO_DATA);
                        aspectData.setElemFloatAt(aspectIndex.getIndex(x), SLOPE_ASPECT_NO_DATA);
                        continue;
                    }

                    // rise per pixel to the right and downwards in the image
                    final double right = (z02 + 2.0 * z12 + z22 - z00 - 2.0 * z10 - z20) / 8.0;
                    final double down = (z20 + 2.0 * z21 + z22 - z00 - 2.0 * z01 - z02) / 8.0;
                    if (axes != null) {
                        axes.get(x, y, axis);
                    }
                    // the gradient over ground whose components along the image axes are these; NaN if they are unknown
                    final double det = axis[0] * axis[3] - axis[1] * axis[2];
                    final double east = (right * axis[3] - down * axis[1]) / det;
                    final double north = (down * axis[0] - right * axis[2]) / det;
                    final double slope = Math.atan(Math.hypot(east, north)) * Constants.RTOD;

                    final float aspectVal;
                    if (!(slope > 0.0)) {
                        aspectVal = SLOPE_ASPECT_NO_DATA;
                    } else {
                        double aspect = Math.atan2(-east, -north) * Constants.RTOD;
                        if (aspect < 0.0) {
                            aspect += 360.0;
                        }
                        aspectVal = (float) aspect;
                    }

                    slopeData.setElemFloatAt(slopeIndex.getIndex(x), (float) slope);
                    aspectData.setElemFloatAt(aspectIndex.getIndex(x), aspectVal);
                }
            }
        } catch (CancellationException e) {
            throw e;
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        } finally {
            pm.done();
        }
    }

    private static boolean isInvalid(final double v, final boolean checkNoData, final long noDataBits) {
        return !Double.isFinite(v) || (checkNoData && Double.doubleToLongBits(v) == noDataBits);
    }

    /**
     * Get elevation model.
     */
    private synchronized void getElevationModel() throws Exception {
        if (isElevationModelAvailable) {
            return;
        }
        if (disposed) {
            throw new OperatorException("The operator has been disposed");
        }
        if (useExternalDEM) { // if external DEM file is specified by user
            dem = new FileElevationModel(externalDEMFile, demResamplingMethod, externalDEMNoDataValue,
                                         externalDEMApplyEGM != null && externalDEMApplyEGM);
            demNoDataValue = externalDEMNoDataValue;
            demNoDataBits = Double.doubleToLongBits(demNoDataValue);
            demNoDataUsed = true;
        } else {
            dem = DEMFactory.createElevationModel(demName, demResamplingMethod);
            demNoDataValue = dem.getDescriptor().getNoDataValue();
            demNoDataBits = Double.doubleToLongBits(demNoDataValue);
            demNoDataUsed = true;
        }
        isElevationModelAvailable = true;
    }

    private void getLocalDEMFromBand(final int x0, final int y0, final int w, final int h, final double[][] localDEM) {

        // Note: the localDEM covers current tile with 1 extra row above, 1 extra row below, 1 extra column to
        //       the left and 1 extra column to the right of the tile. Outside the image it is extrapolated linearly,
        //       which gives the one-sided slope there.

        final int maxY = y0 + h + 1;
        final int maxX = x0 + w + 1;
        final Rectangle sourceRectangle = getSourceRectangle(x0, y0, w, h);
        final Tile demTile = getSourceTile(demBand, sourceRectangle);
        final ProductData demData = demTile.getDataBuffer();
        final TileIndex srcIndex = new TileIndex(demTile);
        final double rawNoData = demBand.getNoDataValue();
        final boolean scaled = demBand.isScalingApplied();

        for (int y = y0 - 1; y < maxY; ++y) {
            final int yy = y - y0 + 1;
            if (y < 0 || y >= sourceImageHeight) {
                continue;
            }
            srcIndex.calculateStride(y);

            for (int x = x0 - 1; x < maxX; x++) {
                final int xx = x - x0 + 1;
                if (x >= 0 && x < sourceImageWidth) {
                    final double raw = demData.getElemDoubleAt(srcIndex.getIndex(x));
                    localDEM[yy][xx] = demNoDataUsed && raw == rawNoData ? demNoDataValue : scaled ? demBand.scale(raw) : raw;
                }
            }
            if (x0 == 0) {
                localDEM[yy][0] = extrapolate(localDEM[yy][1], sourceImageWidth > 1 ? localDEM[yy][2] : localDEM[yy][1]);
            }
            if (x0 + w == sourceImageWidth) {
                localDEM[yy][w + 1] = extrapolate(localDEM[yy][w], sourceImageWidth > 1 ? localDEM[yy][w - 1] : localDEM[yy][w]);
            }
        }
        for (int xx = 0; xx < w + 2; xx++) {
            if (y0 == 0) {
                localDEM[0][xx] = extrapolate(localDEM[1][xx], sourceImageHeight > 1 ? localDEM[2][xx] : localDEM[1][xx]);
            }
            if (y0 + h == sourceImageHeight) {
                localDEM[h + 1][xx] = extrapolate(localDEM[h][xx], sourceImageHeight > 1 ? localDEM[h - 1][xx] : localDEM[h][xx]);
            }
        }
    }

    private double extrapolate(final double edge, final double inner) {
        if (isInvalid(edge, demNoDataUsed, demNoDataBits) || isInvalid(inner, demNoDataUsed, demNoDataBits)) {
            return Double.NaN;
        }
        final double value = 2.0 * edge - inner;
        // a valid height that happens to equal the no-data value
        return isInvalid(value, demNoDataUsed, demNoDataBits) ? Math.nextUp(value) : value;
    }

    /**
     * One pixel to the right and one down, in metres east and north, from the geocoding: aspect is relative to north,
     * neither a SAR image nor every map projection has north up, and the pixels of a geographic grid get narrower
     * towards the poles. Taken at the nodes of a fixed grid and interpolated, so the result does not depend on the tiles.
     */
    static final class ImageAxes {
        private static final int STEP = 64;
        private static final int HALF_BASE = 5;
        // interpolate only between nodes that differ less than this (relative): near a pole directions turn quickly
        private static final double MAX_CHANGE = 0.25;
        // nor on coarse grids, where the nodes are far apart: on both sides of the equator they may look the same
        private static final double MAX_PIXEL_METRES = 10000.0;
        private static final double WGS84_A = 6378137.0;
        private static final double WGS84_E2 = 0.00669437999014;

        private final GeoCoding geoCoding;
        private final int width;
        private final int height;
        private final double rightSpacing;
        private final double downSpacing;
        private final int col0;
        private final int row0;
        private final double[][][] nodes;
        private final boolean[][] smooth;

        /** @param rightSpacing,downSpacing pixel spacing in metres if known better than from the geocoding, or 0 */
        ImageAxes(final GeoCoding geoCoding, final int width, final int height,
                  final double rightSpacing, final double downSpacing, final Rectangle rect) {
            this.geoCoding = geoCoding;
            this.width = width;
            this.height = height;
            this.rightSpacing = rightSpacing;
            this.downSpacing = downSpacing;
            col0 = rect.x / STEP;
            row0 = rect.y / STEP;
            final int cols = (rect.x + rect.width - 1) / STEP + 2 - col0;
            final int rows = (rect.y + rect.height - 1) / STEP + 2 - row0;
            nodes = new double[rows][cols][];
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < cols; c++) {
                    nodes[r][c] = compute(nodeAt(col0 + c, width), nodeAt(row0 + r, height), HALF_BASE);
                }
            }
            smooth = new boolean[rows - 1][cols - 1];
            for (int r = 0; r < rows - 1; r++) {
                for (int c = 0; c < cols - 1; c++) {
                    smooth[r][c] = isClose(nodes[r][c], nodes[r][c + 1]) && isClose(nodes[r][c], nodes[r + 1][c])
                            && isClose(nodes[r + 1][c + 1], nodes[r][c + 1]) && isClose(nodes[r + 1][c + 1], nodes[r + 1][c]);
                }
            }
        }

        /** the last node is at the edge of the image */
        private static int nodeAt(final int index, final int size) {
            return Math.min(index * STEP, size - 1);
        }

        private static double fraction(final int index, final int pos, final int size) {
            final int from = index * STEP;
            final int to = nodeAt(index + 1, size);
            return to > from ? (pos - from) / (double) (to - from) : 0.0;
        }

        private static boolean isClose(final double[] a, final double[] b) {
            if (a == null || b == null) {
                return false;
            }
            for (int i = 0; i < 4; i += 2) {
                final double length = Math.hypot(a[i], a[i + 1]);
                if (length > MAX_PIXEL_METRES
                        || !(Math.hypot(a[i] - b[i], a[i + 1] - b[i + 1]) <= MAX_CHANGE * length)) {
                    return false;
                }
            }
            return true;
        }

        /** @param axis receives east and north of the step to the right, then of the step down; NaN if not known */
        void get(final int x, final int y, final double[] axis) {
            final int c = x / STEP - col0;
            final int r = y / STEP - row0;
            if (!smooth[r][c]) {
                final double[] own = compute(x, y, 1);
                for (int i = 0; i < 4; i++) {
                    axis[i] = own == null ? Double.NaN : own[i];
                }
                return;
            }
            final double[] n00 = nodes[r][c], n01 = nodes[r][c + 1], n10 = nodes[r + 1][c], n11 = nodes[r + 1][c + 1];
            final double fx = fraction(c + col0, x, width);
            final double fy = fraction(r + row0, y, height);
            for (int i = 0; i < 4; i++) {
                axis[i] = (1 - fy) * ((1 - fx) * n00[i] + fx * n01[i]) + fy * ((1 - fx) * n10[i] + fx * n11[i]);
            }
        }

        private double[] compute(final int x, final int y, final int halfBase) {
            final double[] result = new double[4];
            final double[] xs = baseline(x, width, halfBase);
            final double[] ys = baseline(y, height, halfBase);
            return step(new PixelPos(xs[0], y + 0.5), new PixelPos(xs[1], y + 0.5), xs[1] - xs[0], rightSpacing, result, 0)
                    && step(new PixelPos(x + 0.5, ys[0]), new PixelPos(x + 0.5, ys[1]), ys[1] - ys[0], downSpacing, result, 2)
                    ? result : null;
        }

        /** two positions around the pixel centre, inside the image */
        private static double[] baseline(final int pos, final int size, final int half) {
            if (size == 1) {
                return new double[]{0.0, 1.0};
            }
            final int from = Math.max(0, Math.min(pos - half, size - 1 - 2 * half));
            return new double[]{from + 0.5, Math.min(from + 2 * half, size - 1) + 0.5};
        }

        private boolean step(final PixelPos from, final PixelPos to, final double pixels, final double spacing,
                             final double[] result, final int offset) {
            final GeoPos geo1 = geoCoding.getGeoPos(from, null);
            final GeoPos geo2 = geoCoding.getGeoPos(to, null);
            if (!geo1.isValid() || !geo2.isValid()) {
                return false;
            }
            double dLon = geo2.lon - geo1.lon;
            if (dLon > 180) {
                dLon -= 360;
            } else if (dLon < -180) {
                dLon += 360;
            }
            final double lat = Math.toRadians((geo1.lat + geo2.lat) / 2);
            final double sinLat = Math.sin(lat);
            final double w = 1 - WGS84_E2 * sinLat * sinLat;
            double east = Math.toRadians(dLon) * Math.cos(lat) * WGS84_A / Math.sqrt(w);
            double north = Math.toRadians(geo2.lat - geo1.lat) * WGS84_A * (1 - WGS84_E2) / (w * Math.sqrt(w));
            final double length = Math.hypot(east, north);
            if (!(length > 0)) {
                return false;
            }
            final double scale = spacing > 0 ? spacing / length : 1 / pixels;
            result[offset] = east * scale;
            result[offset + 1] = north * scale;
            return true;
        }
    }

    private Rectangle getSourceRectangle(final int x0, final int y0, final int w, final int h) {

        final int sx0 = Math.max(x0 - 1, 0);
        final int sy0 = Math.max(y0 - 1, 0);
        final int sxMax = Math.min(x0 + w, sourceImageWidth - 1);
        final int syMax = Math.min(y0 + h, sourceImageHeight - 1);
        final int sw = sxMax - sx0 + 1;
        final int sh = syMax - sy0 + 1;

        return new Rectangle(sx0, sy0, sw, sh);
    }

    /**
     * The SPI is used to register this operator in the graph processing framework
     * via the SPI configuration file
     * {@code META-INF/services/org.esa.snap.core.gpf.OperatorSpi}.
     * This class may also serve as a factory for new operator instances.
     *
     * @see OperatorSpi#createOperator()
     * @see OperatorSpi#createOperator(java.util.Map, java.util.Map)
     */
    public static class Spi extends OperatorSpi {
        public Spi() {
            super(ComputeSlopeAspectOp.class);
        }
    }
}
