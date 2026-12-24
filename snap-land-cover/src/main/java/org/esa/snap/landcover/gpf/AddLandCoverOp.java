/*
 * Copyright (C) 2015 by Array Systems Computing Inc. http://www.array.ca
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
package org.esa.snap.landcover.gpf;

import com.bc.ceres.core.ProgressMonitor;
import com.bc.ceres.multilevel.support.AbstractMultiLevelSource;
import com.bc.ceres.multilevel.support.DefaultMultiLevelImage;
import eu.esa.snap.core.util.ProgressMonitorContext;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.IndexCoding;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.core.dataop.resamp.ResamplingFactory;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorCancelException;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.core.gpf.annotations.Parameter;
import org.esa.snap.core.gpf.annotations.SourceProduct;
import org.esa.snap.core.gpf.annotations.TargetProduct;
import org.esa.snap.core.image.RasterDataNodeSampleOpImage;
import org.esa.snap.core.image.ResolutionLevel;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.landcover.dataio.FileLandCoverModelDescriptor;
import org.esa.snap.landcover.dataio.LandCoverFactory;
import org.esa.snap.landcover.dataio.LandCoverModel;
import org.esa.snap.landcover.dataio.LandCoverModelDescriptor;
import org.esa.snap.landcover.dataio.LandCoverModelRegistry;

import java.awt.Rectangle;
import java.awt.image.RenderedImage;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

/**
 * AddLandCover adds a land cover band to a product
 */

@SuppressWarnings("FieldCanBeLocal")
@OperatorMetadata(alias = "AddLandCover",
        category = "Raster/Masks",
        authors = "Jun Lu, Luis Veci",
        version = "1.0",
        copyright = "Copyright (C) 2015 by Array Systems Computing Inc.",
        description = "Creates a land cover band")
public final class AddLandCoverOp extends Operator {

    @SourceProduct(alias = "source")
    private Product sourceProduct;
    @TargetProduct
    private Product targetProduct;

    /** not set: {@link #DEFAULT_LAND_COVER}, unless external files are given */
    @Parameter(description = "The land cover models. When not set: " + DEFAULT_LAND_COVER +
            ", unless external files are given.", label = "Land Cover Model")
    private String[] landCoverNames = null;

    @Parameter(description = "The external landcover files.", defaultValue = "", label = "External Files")
    private File[] externalFiles = null;

    @Parameter(defaultValue = ResamplingFactory.NEAREST_NEIGHBOUR_NAME,
            label = "Resampling Method")
    private String resamplingMethod = ResamplingFactory.NEAREST_NEIGHBOUR_NAME;

    /** the land cover of a graph that names neither a land cover nor an external file */
    public static final String DEFAULT_LAND_COVER = "AAFC Canada Sand Pct";

    /** the first failure of the setup or a tile, or the cancellation of the setup: the following tiles fail with it, without reading again or logging it again */
    private volatile OperatorException failure = null;

    private final Map<Band, LandCoverSource> landCoverSources = new LinkedHashMap<>();

    public static final String DEFAULT_BAND_NAME = "land_cover";

    /**
     * Checks the parameters and creates the target product. The land cover models are created in {@link #doExecute}.
     *
     * @throws org.esa.snap.core.gpf.OperatorException If an error occurs during operator initialisation.
     * @see #getTargetProduct()
     */
    @Override
    public void initialize() throws OperatorException {
        try {
            createTargetProduct();

        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    /**
     * Create target product.
     */
    private void createTargetProduct() {
        ensureSingleRasterSize(sourceProduct);
        checkGeoCoding(sourceProduct);

        final List<LandCoverParameters> params = getLandCoverParameters();
        if (params.isEmpty()) {
            throw new OperatorException("No land cover model or external file given");
        }

        targetProduct = new Product(sourceProduct.getName(),
                sourceProduct.getProductType(),
                sourceProduct.getSceneRasterWidth(),
                sourceProduct.getSceneRasterHeight());
        ProductUtils.copyProductNodes(sourceProduct, targetProduct);

        for (Band srcBand : sourceProduct.getBands()) {
            if (!targetProduct.containsBand(srcBand.getName())) {
                ProductUtils.copyBand(srcBand.getName(), sourceProduct, targetProduct, true);
            }
        }

        for (LandCoverParameters param : params) {
            final LandCoverSource source = createSource(param);
            landCoverSources.put(addLandCoverBand(targetProduct, source), source);
        }
    }

    private List<LandCoverParameters> getLandCoverParameters() {
        final List<LandCoverParameters> params = new ArrayList<>();
        final boolean hasExternalFiles = externalFiles != null && externalFiles.length > 0;
        // the models named are always added; the default one only when nothing is named
        final String[] names = landCoverNames != null ? landCoverNames :
                hasExternalFiles ? new String[0] : new String[]{DEFAULT_LAND_COVER};
        for (String landCoverName : names) {
            if (landCoverName != null && !landCoverName.trim().isEmpty()) {
                params.add(new LandCoverParameters(landCoverName.trim(), resamplingMethod));
            }
        }
        if (hasExternalFiles) {
            for (File externalFile : externalFiles) {
                if (externalFile == null) {
                    throw new OperatorException("An external land cover file is not set");
                }
                params.add(new LandCoverParameters(externalFile.getName(), externalFile, resamplingMethod));
            }
        }
        return params;
    }

    private static void checkGeoCoding(final Product product) {
        final GeoCoding geoCoding = product.getSceneGeoCoding();
        if (geoCoding == null || !geoCoding.canGetGeoPos()) {
            throw new OperatorException("Product " + product.getName() + " has no geocoding: land cover cannot be added");
        }
    }

    /**
     * Adds a land cover band to an existing product (without an operator). The band reads the land cover when its
     * pixels are requested; the files are closed when the band's image is disposed.
     */
    public static void AddLandCover(final Product product, final AddLandCoverOp.LandCoverParameters param) throws IOException {
        checkGeoCoding(product);
        final LandCoverSource source = createSource(param);
        final Band band = addLandCoverBand(product, source);
        try {
            source.getModel(band);
        } catch (IOException | RuntimeException e) {
            product.removeBand(band);
            throw e;
        }
        band.setSourceImage(createLandCoverSourceImage(source, band));
    }

    /** checks the parameters of one land cover; throws an OperatorException if it cannot be used */
    private static LandCoverSource createSource(final LandCoverParameters param) {
        final LandCoverModelDescriptor descriptor;
        if (param.externalFile != null) {
            final FileLandCoverModelDescriptor fileDescriptor = new FileLandCoverModelDescriptor(param.externalFile);
            try {
                fileDescriptor.readFileProperties();
            } catch (IOException e) {
                throw new OperatorException(e.getMessage(), e);
            }
            descriptor = fileDescriptor;
        } else {
            final String name = LandCoverFactory.getProperName(param.name);
            descriptor = LandCoverModelRegistry.getInstance().getDescriptor(name);
            if (descriptor == null) {
                throw new OperatorException("The Land Cover '" + name + "' is not supported. Available: " +
                        String.join(", ", LandCoverFactory.getNameList()));
            }
        }
        return new LandCoverSource(param, descriptor,
                LandCoverFactory.createResampling(descriptor, param.resamplingMethod));
    }

    /**
     * Creates the land cover models. External files are also read at the centre of the scene, so that a damaged one
     * fails here, and those found by a search are downloaded (see {@link LandCoverModel#prepare}): only here does GPF give a progress monitor that
     * can be cancelled. A failure or cancellation is final, see {@link #failure}: SNAP Desktop ignores it here and goes
     * on to write the product, which must not start the download again.
     */
    @Override
    public void doExecute(ProgressMonitor pm) throws OperatorException {
        final OperatorException earlier = failure;
        if (earlier != null) {
            throw earlier;   // GPF calls this again for every tile as long as it fails
        }
        pm.beginTask("Initializing Land Cover", landCoverSources.size());
        try (ProgressMonitorContext.Scope ignored = ProgressMonitorContext.use(pm)) {
            for (Map.Entry<Band, LandCoverSource> entry : landCoverSources.entrySet()) {
                ProgressMonitorContext.checkCanceled();
                final Band band = entry.getKey();
                final LandCoverModel model = entry.getValue().getModel(band);
                if (entry.getValue().param.externalFile != null) {
                    readLandCover(model, band.getGeoCoding(), band.getRasterWidth() / 2, band.getRasterHeight() / 2,
                            new PixelPos(), new GeoPos(), band.getNoDataValue());
                } else {
                    model.prepare();
                }
                pm.worked(1);
            }
            ProgressMonitorContext.checkCanceled();   // during the last one, unnoticed
        } catch (Throwable e) {
            final OperatorException failed = fail(e);
            failure = failed;   // also a cancellation
            throw failed;
        } finally {
            pm.done();
        }
    }

    @Override
    public void computeTile(final Band targetBand, final Tile targetTile, final ProgressMonitor pm) throws OperatorException {
        final OperatorException earlier = failure;
        if (earlier != null) {
            throw earlier;
        }
        try {
            final LandCoverSource source = landCoverSources.get(targetBand);
            if (source == null) {
                return;
            }
            final LandCoverModel model = source.getModel(targetBand);
            final GeoCoding geoCoding = targetBand.getGeoCoding();
            final double noDataValue = targetBand.getNoDataValue();
            final Rectangle rect = targetTile.getRectangle();
            final ProductData data = targetTile.getDataBuffer();
            final PixelPos pixelPos = new PixelPos();
            final GeoPos geoPos = new GeoPos();

            for (int y = rect.y; y < rect.y + rect.height; y++) {
                checkForCancellation();
                for (int x = rect.x; x < rect.x + rect.width; x++) {
                    data.setElemDoubleAt(targetTile.getDataBufferIndex(x, y),
                            readLandCover(model, geoCoding, x, y, pixelPos, geoPos, noDataValue));
                }
            }
        } catch (Throwable e) {
            throw fail(e);
        }
    }

    /**
     * @return the exception to throw: a cancellation as it is; else the first failure of the operator, logged once
     */
    private OperatorException fail(final Throwable e) {
        if (e instanceof OperatorCancelException) {
            return (OperatorCancelException) e;
        }
        if (e instanceof CancellationException) {
            return new OperatorCancelException(getId() + ": reading the land cover was cancelled");
        }
        synchronized (this) {
            if (failure == null) {
                final String message = e.getMessage() != null ? e.getMessage() : e.toString();
                failure = new OperatorException(getId() + ": " + message, e);
                SystemUtils.LOG.severe(failure.getMessage());
            }
            return failure;
        }
    }

    /** the land cover at the centre of a pixel; no-data where the pixel has no geographical position */
    private static double readLandCover(final LandCoverModel model, final GeoCoding geoCoding, final int x, final int y,
                                        final PixelPos pixelPos, final GeoPos geoPos,
                                        final double noDataValue) throws Exception {
        pixelPos.setLocation(x + 0.5, y + 0.5);
        geoCoding.getGeoPos(pixelPos, geoPos);
        if (!geoPos.isValid()) {
            return noDataValue;
        }
        final double value = model.getLandCover(geoPos);
        return Double.isNaN(value) ? noDataValue : value;
    }

    @Override
    public void dispose() {
        for (LandCoverSource source : landCoverSources.values()) {
            source.close();
        }
        super.dispose();
    }

    private static Band addLandCoverBand(final Product product, final LandCoverSource source) {
        final LandCoverModelDescriptor descriptor = source.descriptor;
        final String bandName = getValidBandName(LandCoverFactory.getProperName(source.param.bandName), product);
        final Band band = product.addBand(bandName, descriptor.getDataType());
        band.setNoDataValueUsed(true);
        band.setNoDataValue(descriptor.getNoDataValue());
        band.setUnit(descriptor.getUnit());
        band.setDescription(descriptor.getName());

        IndexCoding indexCoding = descriptor.getIndexCoding();
        if (indexCoding != null) {
            // the same land cover added twice shares one coding
            final IndexCoding existing = product.getIndexCodingGroup().get(indexCoding.getName());
            if (existing != null) {
                indexCoding = existing;
            } else {
                product.getIndexCodingGroup().add(indexCoding);
            }
            band.setSampleCoding(indexCoding);
            band.setImageInfo(descriptor.getImageInfo());
        }
        return band;
    }

    private static RenderedImage createLandCoverSourceImage(final LandCoverSource source, final Band band) {
        final AbstractMultiLevelSource levels = new AbstractMultiLevelSource(band.createMultiLevelModel()) {
            @Override
            protected RenderedImage createImage(final int level) {
                return new LandCoverSourceImage(source, band, ResolutionLevel.create(getModel(), level));
            }
        };
        return new DefaultMultiLevelImage(levels) {
            @Override
            public void dispose() {
                super.dispose();
                source.release();
            }
        };
    }

    public static String getValidBandName(String bandName, Product product) {
        final String baseName = bandName.startsWith(DEFAULT_BAND_NAME) ? bandName : DEFAULT_BAND_NAME + '_' + bandName;
        String newBandName = baseName;
        for (int i = 2; product.containsBand(newBandName); i++) {
            newBandName = baseName + '_' + i;
        }
        return newBandName;
    }

    /** the land cover of one band; its model is created on first use and again if used after {@link #release()} */
    private static final class LandCoverSource {
        private final LandCoverParameters param;
        private final LandCoverModelDescriptor descriptor;
        private final Resampling resampling;
        private volatile LandCoverModel model = null;
        private volatile boolean closed = false;

        LandCoverSource(final LandCoverParameters param, final LandCoverModelDescriptor descriptor,
                        final Resampling resampling) {
            this.param = param;
            this.descriptor = descriptor;
            this.resampling = resampling;
        }

        LandCoverModel getModel(final Band band) throws IOException {
            final LandCoverModel current = model;
            return current != null ? current : createModel(band);
        }

        private synchronized LandCoverModel createModel(final Band band) throws IOException {
            if (closed) {
                throw new IOException("The operator using land cover " + descriptor.getName() + " has been disposed");
            }
            if (model == null) {
                if (!descriptor.isInstalled()) {
                    descriptor.installFiles();
                }
                final LandCoverModel newModel = descriptor.createLandCoverModel(resampling);
                if (newModel == null) {
                    throw new OperatorException("The land cover '" + descriptor.getName() + "' has not been installed.");
                }
                newModel.setAOIGeoCoding(band.getGeoCoding(), band.getRasterSize());
                model = newModel;
            }
            return model;
        }

        /** releases the model for good: the operator is disposed */
        synchronized void close() {
            closed = true;
            release();
        }

        synchronized void release() {
            final LandCoverModel current = model;
            model = null;
            if (current != null) {
                current.dispose();
            }
        }
    }

    private static class LandCoverSourceImage extends RasterDataNodeSampleOpImage {
        private final LandCoverSource source;
        private final Band band;
        private final ThreadLocal<PixelPos> pixelPos = ThreadLocal.withInitial(PixelPos::new);
        private final ThreadLocal<GeoPos> geoPos = ThreadLocal.withInitial(GeoPos::new);

        LandCoverSourceImage(final LandCoverSource source, final Band band, final ResolutionLevel level) {
            super(band, level);
            this.source = source;
            this.band = band;
        }

        @Override
        protected double computeSample(int sourceX, int sourceY) {
            try {
                return readLandCover(source.getModel(band), band.getGeoCoding(), sourceX, sourceY,
                        pixelPos.get(), geoPos.get(), band.getNoDataValue());
            } catch (CancellationException | OperatorCancelException e) {
                throw e;
            } catch (Exception e) {
                // not no-data: an unreadable land cover must not look like an area without land cover
                throw new OperatorException("Unable to read land cover " + source.descriptor.getName() + ": " +
                        e.getMessage(), e);
            }
        }
    }

    public static class LandCoverParameters {
        public String name;
        public String resamplingMethod;
        public String bandName;
        public File externalFile = null;

        public LandCoverParameters(final String name, final String resamplingMethod) {
            this.name = name;
            this.resamplingMethod = resamplingMethod;
            this.bandName = name;
        }

        public LandCoverParameters(final String name, final File externalFile, final String resamplingMethod) {
            this(name, resamplingMethod);
            this.name = externalFile.getName();
            this.externalFile = externalFile;
        }
    }

    /**
     * The SPI is used to register this operator in the graph processing framework
     * via the SPI configuration file
     * {@code META-INF/services/org.esa.snap.core.gpf.OperatorSpi}.
     * This class may also serve as a factory for new operator instances.
     *
     * @see org.esa.snap.core.gpf.OperatorSpi#createOperator()
     * @see org.esa.snap.core.gpf.OperatorSpi#createOperator(java.util.Map, java.util.Map)
     */
    public static class Spi extends OperatorSpi {
        public Spi() {
            super(AddLandCoverOp.class);
        }
    }
}