/*
 * Copyright (C) 2017 by Array Systems Computing Inc. http://www.array.ca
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
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.VirtualBand;
import org.esa.snap.core.dataop.dem.ElevationModel;
import org.esa.snap.core.dataop.dem.ElevationModelDescriptor;
import org.esa.snap.core.dataop.dem.ElevationModelRegistry;
import org.esa.snap.core.dataop.resamp.ResamplingFactory;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.core.gpf.annotations.Parameter;
import org.esa.snap.core.gpf.annotations.SourceProduct;
import org.esa.snap.core.gpf.annotations.TargetProduct;
import eu.esa.snap.core.util.ProgressMonitorContext;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.dem.dataio.DEMFactory;
import org.esa.snap.dem.dataio.FileElevationModel;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.gpf.TileGeoreferencing;

import java.awt.Dimension;
import java.awt.Rectangle;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.CancellationException;

/**
 * CreateElevationBandOp adds an elevation band to a product
 */

@SuppressWarnings("FieldMayBeFinal")
@OperatorMetadata(alias = "AddElevation",
        category = "Raster/DEM Tools",
        authors = "Jun Lu, Luis Veci",
        version = "1.0",
        copyright = "Copyright (C) 2017 by Array Systems Computing Inc.",
        description = "Creates a DEM band")
public class AddElevationOp extends Operator {

    @SourceProduct(alias = "source")
    private Product sourceProduct;

    @TargetProduct
    private Product targetProduct;

    @Parameter(description = "The digital elevation model.",
            defaultValue = "SRTM 3Sec", label = "Digital Elevation Model")
    private String demName = "SRTM 3Sec";

    @Parameter(defaultValue = ResamplingFactory.BICUBIC_INTERPOLATION_NAME,
            label = "DEM Resampling Method")
    private String demResamplingMethod = ResamplingFactory.BICUBIC_INTERPOLATION_NAME;

    @Parameter(label = "External DEM")
    private File externalDEMFile = null;

    @Parameter(label = "DEM No Data Value", defaultValue = "0")
    private double externalDEMNoDataValue = 0;

    @Parameter(label = "External DEM Apply EGM", defaultValue = "true")
    private Boolean externalDEMApplyEGM = true;

    @Parameter(description = "The elevation band name.", defaultValue = "elevation", label = "Elevation Band Name")
    private String elevationBandName = "elevation";

    private volatile ElevationModel dem = null;
    private volatile boolean disposed = false;
    private double demNoDataValue = 0; // no data value for DEM
    private Band elevationBand = null;
    private Dimension chunkSize = null;

    public static final String externalDEMStr = "External DEM";

    public AddElevationOp() {
    }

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
            if (sourceProduct.getSceneGeoCoding() == null) {
                throw new OperatorException("Source product has no geocoding.");
            }
            if (elevationBandName == null || elevationBandName.isEmpty()) {
                throw new OperatorException("Elevation band name is not specified.");
            }
            if (demResamplingMethod == null || demResamplingMethod.isEmpty()) {
                throw new OperatorException("DEM resampling method is not specified.");
            }
            if (!DEMFactory.DELAUNAY_INTERPOLATION.equals(demResamplingMethod)
                    && ResamplingFactory.createResampling(demResamplingMethod) == null) {
                throw new OperatorException("Resampling method " + demResamplingMethod + " is invalid");
            }
            if (DEMFactory.DELAUNAY_INTERPOLATION.equals(demResamplingMethod) && demName != null
                    && demName.contains(externalDEMStr)) {
                throw new OperatorException(demResamplingMethod + " is not supported for an external DEM");
            }
            if (externalDEMApplyEGM == null) {
                externalDEMApplyEGM = true;
            }
            if (isExternalDEM()) {
                if (externalDEMFile == null) {
                    throw new OperatorException("External DEM file is not specified.");
                }
                demNoDataValue = externalDEMNoDataValue;
            } else {
                if (demName == null || demName.isEmpty()) {
                    throw new OperatorException("DEM name is not specified.");
                }
                DEMFactory.validateDEM(demName, sourceProduct);
                final ElevationModelDescriptor descriptor = resolveDescriptor(demName);
                if (descriptor != null) {
                    demNoDataValue = descriptor.getNoDataValue();
                }
            }
            chunkSize = DEMFactory.getAddElevationTileSize(sourceProduct);
            createTargetProduct();
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    @Override
    public void doExecute(ProgressMonitor pm) throws OperatorException {
        pm.beginTask("Initializing Elevation Model", 1);
        try {
            initElevationModel();
            elevationBand.setNoDataValue(demNoDataValue);
            elevationBand.setNoDataValueUsed(true);
            pm.worked(1);
        } catch (Exception e) {
            throw new OperatorException(e);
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
        super.dispose();
    }

    // As before this branch: the file is used only when "External DEM" is selected. A file left in the
    // parameters (the desktop UI never removes it when the user switches back) must not override the chosen DEM.
    private boolean isExternalDEM() {
        return demName != null && demName.contains(externalDEMStr);
    }

    private static ElevationModelDescriptor resolveDescriptor(final String name) {
        final ElevationModelRegistry registry = ElevationModelRegistry.getInstance();
        ElevationModelDescriptor descriptor = registry.getDescriptor(name);
        if (descriptor == null && name.contains(DEMFactory.AUTODEM)) {
            descriptor = registry.getDescriptor(DEMFactory.getProperDEMName(name));
        }
        return descriptor;
    }

    /**
     * Create target product.
     */
    private void createTargetProduct() {

        targetProduct = new Product(sourceProduct.getName(),
                                    sourceProduct.getProductType(),
                                    sourceProduct.getSceneRasterWidth(),
                                    sourceProduct.getSceneRasterHeight());

        ProductUtils.copyProductNodes(sourceProduct, targetProduct);
        ProductUtils.copyPreferredTileSize(sourceProduct, targetProduct);

        for (Band band : sourceProduct.getBands()) {
            if (band.getName().equalsIgnoreCase(elevationBandName))
                throw new OperatorException("Band " + elevationBandName + " already exists. Try another name.");

            if (band instanceof VirtualBand) {
                ProductUtils.copyVirtualBand(targetProduct, (VirtualBand) band, band.getName());
            } else {
                if (!targetProduct.containsBand((band.getName()))) {
                    final Band targetBand = ProductUtils.copyBand(band.getName(), sourceProduct, targetProduct, false);
                    targetBand.setSourceImage(band.getSourceImage());
                    ProductUtils.copyImageGeometry(band, targetBand, true);
                }
            }
        }

        elevationBand = targetProduct.addBand(elevationBandName, ProductData.TYPE_FLOAT32);
        elevationBand.setUnit(Unit.METERS);
        elevationBand.setDescription(isExternalDEM() ? externalDEMFile.getPath() : demName);
        elevationBand.setNoDataValue(demNoDataValue);
        elevationBand.setNoDataValueUsed(true);
    }

    /**
     * Called by the framework in order to compute a tile for the given target band.
     * <p>The default implementation throws a runtime exception with the message "not implemented".</p>
     *
     * @param targetBand The target band.
     * @param targetTile The current tile associated with the target band to be computed.
     * @param pm         A progress monitor which should be used to determine computation cancelation requests.
     * @throws OperatorException If an error occurs during computation of the target raster.
     */
    @Override
    public void computeTile(Band targetBand, Tile targetTile, ProgressMonitor pm) throws OperatorException {
        final Rectangle targetRectangle = targetTile.getRectangle();
        final Dimension tileChunkSize = chunkSize != null ? chunkSize : DEMFactory.getAddElevationTileSize(sourceProduct);
        final int tileCount = getChunkCount(targetRectangle, tileChunkSize);
        pm.beginTask("Writing tile", tileCount);
        try (ProgressMonitorContext.Scope ignored = ProgressMonitorContext.use(pm)) {
            final ElevationModel model = initElevationModel();
            forEachChunk(targetRectangle, tileChunkSize, computeRectangle -> {
                try {
                    final TileGeoreferencing chunkGeoRef = new TileGeoreferencing(
                            targetProduct, computeRectangle.x, computeRectangle.y,
                            computeRectangle.width, computeRectangle.height);
                    DEMFactory.fillElevationTile(model, demNoDataValue, chunkGeoRef, targetTile,
                                                 computeRectangle, true, pm);
                    pm.worked(1);
                } catch (CancellationException e) {
                    throw e;
                } catch (Exception e) {
                    throw new OperatorException(e);
                }
            });
        } catch (CancellationException e) {
            throw e;
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        } finally {
            pm.done();
        }
    }

    private static void forEachChunk(Rectangle rectangle, Dimension chunkSize, ChunkConsumer consumer) {
        final int maxY = rectangle.y + rectangle.height;
        final int maxX = rectangle.x + rectangle.width;
        for (int y = rectangle.y; y < maxY; y += chunkSize.height) {
            final int height = Math.min(chunkSize.height, maxY - y);
            for (int x = rectangle.x; x < maxX; x += chunkSize.width) {
                final int width = Math.min(chunkSize.width, maxX - x);
                consumer.accept(new Rectangle(x, y, width, height));
            }
        }
    }

    private static int getChunkCount(Rectangle rectangle, Dimension chunkSize) {
        final int xCount = (rectangle.width + chunkSize.width - 1) / chunkSize.width;
        final int yCount = (rectangle.height + chunkSize.height - 1) / chunkSize.height;
        return xCount * yCount;
    }

    @FunctionalInterface
    private interface ChunkConsumer {
        void accept(Rectangle rectangle);
    }

    private ElevationModel initElevationModel() throws IOException {
        final ElevationModel current = dem;
        return current != null ? current : openElevationModel();
    }

    private synchronized ElevationModel openElevationModel() throws IOException {
        if (disposed) {
            // a tile computed late must not open a model that nobody would close
            throw new OperatorException("The operator has been disposed");
        }
        if (dem != null) {
            return dem;
        }
        if (demResamplingMethod == null || demResamplingMethod.isEmpty()) {
            throw new OperatorException("DEM resampling method is not specified.");
        }
        if (isExternalDEM()) {
            if (externalDEMFile == null) {
                throw new OperatorException("External DEM file is not specified.");
            }
            dem = new FileElevationModel(externalDEMFile, demResamplingMethod, externalDEMNoDataValue,
                                         externalDEMApplyEGM == null || externalDEMApplyEGM);
            demNoDataValue = externalDEMNoDataValue;
        } else {
            if (demName == null || demName.isEmpty()) {
                throw new OperatorException("DEM name is not specified.");
            }
            dem = DEMFactory.createElevationModel(demName, demResamplingMethod);
            demNoDataValue = dem.getDescriptor().getNoDataValue();
        }
        return dem;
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
            super(AddElevationOp.class);
        }
    }
}
