/*
 * Copyright (C) 2014 by Array Systems Computing Inc. http://www.array.ca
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
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.core.gpf.annotations.Parameter;
import org.esa.snap.core.gpf.annotations.SourceProduct;
import org.esa.snap.core.gpf.annotations.TargetProduct;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.util.Maths;

import java.awt.Rectangle;
import java.util.concurrent.CancellationException;

/**
 * Fill hole pixels in source product with linear interpolations in both x and y directions.
 */

@OperatorMetadata(alias = "Fill-DEM-Hole",
        category = "Raster/DEM Tools",
        authors = "Jun Lu, Luis Veci",
        version = "1.0",
        copyright = "Copyright (C) 2014 by Array Systems Computing Inc.",
        description = "Fill holes in given DEM product file.")
public final class FillDEMHoleOp extends Operator {

    /** How far from a hole its data may be. Fixed, so that the result does not depend on the tile size. */
    static final int MAX_SEARCH_PIXELS = 128;

    @SourceProduct(alias = "source")
    private Product sourceProduct;
    @TargetProduct
    private Product targetProduct;

    @Parameter(description = "The list of source bands.", alias = "sourceBands",
            rasterDataNodeType = Band.class, label = "Source Bands")
    private String[] sourceBands;

    @Parameter(label = "No Data Value", defaultValue = "0.0")
    private Double NoDataValue = 0.0;

    private int sourceImageWidth;
    private int sourceImageHeight;
    private double noDataVal;
    private long noDataBits;
    private double noDataFloat;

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
        ensureSingleRasterSize(sourceProduct);

        try {
            noDataVal = NoDataValue != null ? NoDataValue : 0.0;
            noDataBits = Double.doubleToLongBits(noDataVal);
            noDataFloat = (float) noDataVal;

            getSourceImageDimension();

            createTargetProduct();

        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    /**
     * Get source image dimension.
     */
    private void getSourceImageDimension() {
        sourceImageWidth = sourceProduct.getSceneRasterWidth();
        sourceImageHeight = sourceProduct.getSceneRasterHeight();
    }

    /**
     * Create target product.
     */
    private void createTargetProduct() {

        targetProduct = new Product(sourceProduct.getName(),
                sourceProduct.getProductType(),
                sourceImageWidth,
                sourceImageHeight);

        addSelectedBands();

        ProductUtils.copyProductNodes(sourceProduct, targetProduct);
        ProductUtils.copyPreferredTileSize(sourceProduct, targetProduct);
    }

    /**
     * Add user select bands to the target product.
     *
     * @throws OperatorException The exception.
     */
    private void addSelectedBands() throws OperatorException {

        final Band[] srcBands = OperatorUtils.getSourceBands(sourceProduct, sourceBands, false);
        if (!ProductUtils.areRastersEqualInSize(srcBands)) {
            throw new OperatorException("Source bands must all be the same size");
        }
        for (Band srcBand : srcBands) {
            ProductUtils.copyBand(srcBand.getName(), sourceProduct, targetProduct, false);
        }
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

        try (ProgressMonitorContext.Scope ignored = ProgressMonitorContext.use(pm)) {
            final Rectangle targetTileRectangle = targetTile.getRectangle();
            final int x0 = targetTileRectangle.x;
            final int y0 = targetTileRectangle.y;
            final int w = targetTileRectangle.width;
            final int h = targetTileRectangle.height;

            final Rectangle sourceTileRectangle = getSourceRectangle(x0, y0, w, h);
            final Band sourceBand = sourceProduct.getBand(targetBand.getName());
            final Tile sourceTile = getSourceTile(sourceBand, sourceTileRectangle);
            final ProductData srcData = sourceTile.getDataBuffer();
            final ProductData trgData = targetTile.getDataBuffer();

            final int sx0 = sourceTileRectangle.x;
            final int sy0 = sourceTileRectangle.y;
            final int sxMax = sx0 + sourceTileRectangle.width;
            final int syMax = sy0 + sourceTileRectangle.height;
            final int maxX = x0 + w;
            final int maxY = y0 + h;

            // Precompute horizontal linear interpolations in O(h * sourceWidth)
            final double[] horizInterp = new double[w * h];
            final boolean[] hasHoriz = new boolean[w * h];
            final boolean[] isHoleMask = new boolean[w * h];
            final int[] leftX = new int[w];
            final double[] leftVal = new double[w];
            boolean anyHole = false;

            for (int y = y0; y < maxY; ++y) {
                ProgressMonitorContext.checkCanceled(pm);
                final int rowOff = (y - y0) * w;

                int lastValidX = -1;
                double lastValidV = 0.0;
                for (int x = sx0; x < maxX; ++x) {
                    final double v = srcData.getElemDoubleAt(sourceTile.getDataBufferIndex(x, y));
                    final boolean hole = isHole(v);
                    if (!hole) {
                        lastValidX = x;
                        lastValidV = v;
                    }
                    if (x >= x0) {
                        final int rx = x - x0;
                        if (hole) {
                            isHoleMask[rowOff + rx] = true;
                            anyHole = true;
                            leftX[rx] = lastValidX;
                            leftVal[rx] = lastValidV;
                        } else {
                            trgData.setElemDoubleAt(targetTile.getDataBufferIndex(x, y), v);
                        }
                    }
                }

                if (!anyHole) {
                    continue;
                }

                int nextValidX = -1;
                double nextValidV = 0.0;
                for (int x = sxMax - 1; x >= x0; --x) {
                    final double v = srcData.getElemDoubleAt(sourceTile.getDataBufferIndex(x, y));
                    if (!isHole(v)) {
                        nextValidX = x;
                        nextValidV = v;
                    } else if (x < maxX) {
                        final int rx = x - x0;
                        if (leftX[rx] >= 0 && nextValidX >= 0
                                && x - leftX[rx] <= MAX_SEARCH_PIXELS && nextValidX - x <= MAX_SEARCH_PIXELS) {
                            final double mu = (double) (x - leftX[rx]) / (double) (nextValidX - leftX[rx]);
                            horizInterp[rowOff + rx] = Maths.interpolationLinear(leftVal[rx], nextValidV, mu);
                            hasHoriz[rowOff + rx] = true;
                        }
                    }
                }
            }

            if (!anyHole) {
                return;
            }

            // Precompute vertical linear interpolations in O(w * sourceHeight) and write hole pixels
            final int[] upY = new int[h];
            final double[] upVal = new double[h];

            for (int x = x0; x < maxX; ++x) {
                if (((x - x0) & 31) == 0) {
                    ProgressMonitorContext.checkCanceled(pm);
                }
                final int rx = x - x0;
                boolean colHasHole = false;
                for (int ry = 0; ry < h; ++ry) {
                    if (isHoleMask[ry * w + rx]) {
                        colHasHole = true;
                        break;
                    }
                }
                if (!colHasHole) {
                    continue;
                }

                int lastValidY = -1;
                double lastValidV = 0.0;
                for (int y = sy0; y < maxY; ++y) {
                    final double v = srcData.getElemDoubleAt(sourceTile.getDataBufferIndex(x, y));
                    if (!isHole(v)) {
                        lastValidY = y;
                        lastValidV = v;
                    } else if (y >= y0) {
                        final int ry = y - y0;
                        upY[ry] = lastValidY;
                        upVal[ry] = lastValidV;
                    }
                }

                int nextValidY = -1;
                double nextValidV = 0.0;
                for (int y = syMax - 1; y >= y0; --y) {
                    final double v = srcData.getElemDoubleAt(sourceTile.getDataBufferIndex(x, y));
                    if (!isHole(v)) {
                        nextValidY = y;
                        nextValidV = v;
                    } else if (y < maxY) {
                        final int ry = y - y0;
                        final int idx = ry * w + rx;
                        final boolean hasVert = upY[ry] >= 0 && nextValidY >= 0
                                && y - upY[ry] <= MAX_SEARCH_PIXELS && nextValidY - y <= MAX_SEARCH_PIXELS;
                        double filled;
                        if (hasVert) {
                            final double mu = (double) (y - upY[ry]) / (double) (nextValidY - upY[ry]);
                            final double vVert = Maths.interpolationLinear(upVal[ry], nextValidV, mu);
                            filled = hasHoriz[idx] ? (vVert + horizInterp[idx]) * 0.5 : vVert;
                        } else if (hasHoriz[idx]) {
                            filled = horizInterp[idx];
                        } else {
                            // too far from any data: unchanged. The no-data value of the band may be another one than
                            // the parameter (e.g. NaN), so writing that could turn a void into a valid height
                            filled = v;
                        }
                        trgData.setElemDoubleAt(targetTile.getDataBufferIndex(x, y), filled);
                    }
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

    private boolean isHole(final double v) {
        return Double.isNaN(v) || Double.doubleToLongBits(v) == noDataBits
                // a float band can only hold the nearest float of e.g. -9999.9
                || v == noDataFloat;
    }

    /**
     * Get source tile rectangle.
     *
     * @param tx0 X coordinate for the upper left corner pixel in the target tile.
     * @param ty0 Y coordinate for the upper left corner pixel in the target tile.
     * @param tw  The target tile width.
     * @param th  The target tile height.
     * @return The source tile rectangle.
     */
    private Rectangle getSourceRectangle(final int tx0, final int ty0, final int tw, final int th) {
        final int marginX = MAX_SEARCH_PIXELS;
        final int marginY = MAX_SEARCH_PIXELS;
        final int x0 = Math.max(0, tx0 - marginX);
        final int y0 = Math.max(0, ty0 - marginY);
        final int xMax = Math.min(tx0 + tw - 1 + marginX, sourceImageWidth - 1);
        final int yMax = Math.min(ty0 + th - 1 + marginY, sourceImageHeight - 1);
        final int w = xMax - x0 + 1;
        final int h = yMax - y0 + 1;
        return new Rectangle(x0, y0, w, h);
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
            super(FillDEMHoleOp.class);
        }
    }
}
