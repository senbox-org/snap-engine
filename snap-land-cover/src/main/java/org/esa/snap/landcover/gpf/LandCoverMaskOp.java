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
import com.bc.ceres.multilevel.MultiLevelImage;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.barithm.BandArithmetic;
import org.esa.snap.core.dataop.barithm.ProductNamespacePrefixProvider;
import org.esa.snap.core.dataop.barithm.RasterDataEvalEnv;
import org.esa.snap.core.dataop.barithm.RasterDataSymbol;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.core.gpf.annotations.Parameter;
import org.esa.snap.core.gpf.annotations.SourceProduct;
import org.esa.snap.core.gpf.annotations.TargetProduct;
import org.esa.snap.core.jexp.ParseException;
import org.esa.snap.core.jexp.Parser;
import org.esa.snap.core.jexp.Term;
import org.esa.snap.core.jexp.WritableNamespace;
import org.esa.snap.core.jexp.impl.ParserImpl;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;

import java.awt.Rectangle;
import java.awt.image.Raster;
import java.util.HashMap;
import java.util.Map;

/**
 * Perform a masking based on land cover classes of a given product
 */

@OperatorMetadata(alias = "Land-Cover-Mask",
        category = "Raster/Masks",
        authors = "Jun Lu, Luis Veci",
        version = "1.0",
        copyright = "Copyright (C) 2015 by Array Systems Computing Inc.",
        description = "Perform a masking based on land cover classes")
public final class LandCoverMaskOp extends Operator {

    @SourceProduct(alias = "source")
    private Product sourceProduct;
    @TargetProduct
    private Product targetProduct;

    @Parameter(description = "The list of source bands.", alias = "sourceBands",
            rasterDataNodeType = Band.class, label = "Source Bands")
    private String[] sourceBandNames = null;

    @Parameter(description = "Land cover band", label = "Land Cover Band")
    private String landCoverBand = null;

    @Parameter(description = "Land cover classes to include", label = "Valid land cover classes")
    private int[] validLandCoverClasses = null;

    @Parameter(description = "A condition that is true for the pixels to keep, e.g. 'land_cover == 210'. " +
            "Only used when no land cover classes are given.", label = "Valid pixel expression")
    private String validPixelExpression = null;

    @Parameter(description = "Add other bands unmasked", defaultValue = "false", label = "Include all other bands")
    private boolean includeOtherBands = false;

    private Map<Band, Band> srcBandMap = new HashMap<>();
    private final java.util.Set<Band> bandsWithoutValidMask = new java.util.HashSet<>();
    private Map<Band, String> expressionMap = new HashMap<>();

    /**
     * Initializes this operator and sets the one and only target product.
     * <p>The target product can be either defined by a field of type {@link org.esa.snap.core.datamodel.Product} annotated with the
     * {@link org.esa.snap.core.gpf.annotations.TargetProduct TargetProduct} annotation or
     * by calling {@link #setTargetProduct} method.</p>
     * <p>The framework calls this method after it  has created this operator.
     * Any client code that must be performed before computation of tile data
     * should be placed here.</p>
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
        final boolean useClasses = validLandCoverClasses != null && validLandCoverClasses.length > 0;
        final boolean useExpression = validPixelExpression != null && !validPixelExpression.trim().isEmpty();
        if (!useClasses && !useExpression) {
            throw new OperatorException("Select land cover classes or give a valid pixel expression");
        }
        if (useClasses && (landCoverBand == null || !sourceProduct.containsBand(landCoverBand))) {
            throw new OperatorException("Land cover band '" + landCoverBand + "' not found in the source product");
        }
        if (!useClasses && !createTerm(validPixelExpression).isB()) {
            // it used to give the output value: such an expression would be true nearly everywhere
            throw new OperatorException("The valid pixel expression must be a condition that is true for the pixels to " +
                    "keep, e.g. \"land_cover == 210\" instead of \"land_cover == 210 ? band : -9999\". Given: " +
                    validPixelExpression);
        }

        targetProduct = new Product(sourceProduct.getName(),
                sourceProduct.getProductType(),
                sourceProduct.getSceneRasterWidth(),
                sourceProduct.getSceneRasterHeight());

        ProductUtils.copyProductNodes(sourceProduct, targetProduct);

        if (includeOtherBands) {
            for (String srcBandName : sourceProduct.getBandNames()) {
                ProductUtils.copyBand(srcBandName, sourceProduct, srcBandName, targetProduct, true);
            }
        }

        final Band[] sourceBands = OperatorUtils.getSourceBands(sourceProduct, sourceBandNames, false);
        final boolean bandsGiven = sourceBandNames != null && sourceBandNames.length > 0;
        for (Band srcBand : sourceBands) {
            // a band the user names is masked, whatever its name; else the land cover bands are left out
            if (srcBand.getName().equals(landCoverBand) ||
                    !bandsGiven && srcBand.getName().startsWith(AddLandCoverOp.DEFAULT_BAND_NAME)) {
                continue;
            }
            final String targetBandName = srcBand.getName() + "_masked";
            final Band targetBand = new Band(targetBandName,
                    srcBand.getDataType(),
                    srcBand.getRasterWidth(),
                    srcBand.getRasterHeight());

            targetBand.setUnit(srcBand.getUnit());
            // without a no-data value of the source, NaN where possible: its default 0 may be a valid value
            targetBand.setNoDataValue(!srcBand.isNoDataValueUsed() && ProductData.isFloatingPointType(srcBand.getDataType())
                    ? Double.NaN : srcBand.getNoDataValue());
            targetBand.setNoDataValueUsed(true);
            // the expression works on geophysical values: with the source scaling they are stored unchanged
            targetBand.setScalingFactor(srcBand.getScalingFactor());
            targetBand.setScalingOffset(srcBand.getScalingOffset());
            targetBand.setLog10Scaled(srcBand.isLog10Scaled());
            targetProduct.addBand(targetBand);

            final String validExpression = srcBand.getValidPixelExpression();
            if (validExpression != null && !validExpression.trim().isEmpty()
                    && !sourceProduct.isCompatibleBandArithmeticExpression(validExpression)) {
                // e.g. a subset without the flag band
                SystemUtils.LOG.warning(getId() + ": the valid-pixel expression '" + validExpression + "' of band " +
                        srcBand.getName() + " cannot be evaluated in the source product and is ignored");
                bandsWithoutValidMask.add(srcBand);
            }
            srcBandMap.put(targetBand, srcBand);
            expressionMap.put(targetBand, createExpression(srcBand));
        }
        if (srcBandMap.isEmpty()) {
            throw new OperatorException("No band to mask: select a band other than the land cover band");
        }
    }

    /** source value where the pixel is valid, else the (geophysical) no-data value of the source band */
    private String createExpression(final Band srcBand) {
        final String condition;
        if (validLandCoverClasses != null && validLandCoverClasses.length > 0) {
            final String landCover = BandArithmetic.createExternalName(landCoverBand);
            final StringBuilder str = new StringBuilder();
            for (int c : validLandCoverClasses) {
                if (str.length() > 0) {
                    str.append(" || ");
                }
                str.append(landCover).append(" == ").append(c);
            }
            condition = str.toString();
        } else {
            condition = validPixelExpression;
        }
        final String expression = "(" + condition + ") ? " + BandArithmetic.createExternalName(srcBand.getName()) + " : NaN";
        createTerm(expression);   // reports a wrong expression now, not for every tile
        return expression;
    }

    /**
     * Called by the framework in order to compute a tile for the given target band.
     * <p>The default implementation throws a runtime exception with the message "not implemented".</p>
     *
     * @param targetBand The target band.
     * @param targetTile The current tile associated with the target band to be computed.
     * @param pm         A progress monitor which should be used to determine computation cancelation requests.
     * @throws org.esa.snap.core.gpf.OperatorException If an error occurs during computation of the target raster.
     */
    @Override
    public void computeTile(Band targetBand, Tile targetTile, ProgressMonitor pm) throws OperatorException {

        try {
            final Rectangle rect = targetTile.getRectangle();
            final RasterDataEvalEnv env = new RasterDataEvalEnv(rect.x, rect.y, rect.width, rect.height);

            final String expression = expressionMap.get(targetBand);
            if (expression == null) {
                return;
            }
            final Term term = createTerm(expression);

            final RasterDataSymbol[] refRasterDataSymbols = BandArithmetic.getRefRasterDataSymbols(term);
            for (RasterDataSymbol symbol : refRasterDataSymbols) {
                final Tile tile = getSourceTile(symbol.getRaster(), rect);
                symbol.setData(symbol.getSource() == RasterDataSymbol.RAW ? tile.getRawSamples() : getGeophysicalSamples(tile));
            }

            // the samples do not tell the pixels that the source excludes by its valid-pixel expression
            final Band srcBand = srcBandMap.get(targetBand);
            final MultiLevelImage validMask = bandsWithoutValidMask.contains(srcBand) ? null : srcBand.getValidMaskImage();
            final Raster valid = validMask == null ? null : validMask.getData(rect);

            final ProductData targetData = targetTile.getDataBuffer();
            final double rawNoData = targetBand.getNoDataValue();
            final boolean isInteger = targetBand.getDataType() < ProductData.TYPE_FLOAT32;
            pm.beginTask("Evaluating expression", rect.height);
            int pixelIndex = 0;
            for (int y = rect.y; y < rect.y + rect.height; y++) {
                checkForCancellation();
                for (int x = rect.x; x < rect.x + rect.width; x++) {
                    env.setElemIndex(pixelIndex);

                    final double val = valid != null && valid.getSample(x, y, 0) == 0 ? Double.NaN : term.evalD(env);
                    double raw = rawNoData;
                    if (!Double.isNaN(val)) {
                        raw = targetBand.isScalingApplied() ? targetBand.scaleInverse(val) : val;
                        if (isInteger) {
                            raw = Math.rint(raw);   // scaling back and forth may give 2.9999...
                        }
                    }
                    targetData.setElemDoubleAt(targetTile.getDataBufferIndex(x, y), raw);
                    pixelIndex++;
                }
                pm.worked(1);
            }

        } catch (OperatorException e) {
            throw e;   // a cancellation, or a failure of a source operator that has reported it: not logged per tile
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        } finally {
            pm.done();
        }
    }

    private static ProductData getGeophysicalSamples(final Tile tile) {
        if (!tile.getRasterDataNode().isScalingApplied()) {
            return tile.getRawSamples();
        }
        return ProductData.createInstance(tile.getSamplesDouble());
    }

    private Term createTerm(String expression) {
        WritableNamespace namespace = BandArithmetic.createDefaultNamespace(new Product[]{sourceProduct}, 0,
                new SourceProductPrefixProvider());
        final Term term;
        try {
            Parser parser = new ParserImpl(namespace, false);
            term = parser.parse(expression);
        } catch (ParseException e) {
            throw new OperatorException("Could not parse expression: " + expression, e);
        }
        return term;
    }

    private static class SourceProductPrefixProvider implements ProductNamespacePrefixProvider {

        @Override
        public String getPrefix(Product product) {
            //return "$" + getSourceProductId(product) + ".";
            return BandArithmetic.getProductNodeNamePrefix(product);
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
            super(LandCoverMaskOp.class);
        }
    }
}