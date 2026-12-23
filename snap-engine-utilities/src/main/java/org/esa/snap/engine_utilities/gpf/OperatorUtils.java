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
package org.esa.snap.engine_utilities.gpf;

import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GcpDescriptor;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Placemark;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.ProductNodeGroup;
import org.esa.snap.core.datamodel.TiePointGeoCoding;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.datamodel.VirtualBand;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.core.util.math.MathUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.eo.Constants;

import java.awt.Dimension;
import java.awt.Rectangle;
import java.text.DateFormat;
import java.util.*;

/**
 * Helper methods for working with Operators
 */
public final class OperatorUtils {

    public static final String TPG_SLANT_RANGE_TIME = "slant_range_time";
    public static final String TPG_INCIDENT_ANGLE = "incident_angle";
    public static final String TPG_ELEVATION_ANGLE = "elevation_angle";
    public static final String TPG_LATITUDE = "latitude";
    public static final String TPG_LONGITUDE = "longitude";

    public static String createProductName(final String productName, final String suffix) {
        if(!productName.endsWith(suffix)) {
            return productName + suffix;
        }
        return productName;
    }

    /**
     * Get incidence angle tie point grid.
     *
     * @param sourceProduct The source product.
     * @return srcTPG The incidence angle tie point grid.
     */
    public static TiePointGrid getIncidenceAngle(final Product sourceProduct) {

        return sourceProduct.getTiePointGrid(TPG_INCIDENT_ANGLE);
    }

    /**
     * Get slant range time tie point grid.
     *
     * @param sourceProduct The source product.
     * @return srcTPG The slant range time tie point grid.
     */
    public static TiePointGrid getSlantRangeTime(final Product sourceProduct) {

        return sourceProduct.getTiePointGrid(TPG_SLANT_RANGE_TIME);
    }

    /**
     * Get latitude tie point grid.
     *
     * @param sourceProduct The source product.
     * @return srcTPG The latitude tie point grid.
     */
    public static TiePointGrid getLatitude(final Product sourceProduct) {

        return sourceProduct.getTiePointGrid(TPG_LATITUDE);
    }

    /**
     * Get longitude tie point grid.
     *
     * @param sourceProduct The source product.
     * @return srcTPG The longitude tie point grid.
     */
    public static TiePointGrid getLongitude(final Product sourceProduct) {

        return sourceProduct.getTiePointGrid(TPG_LONGITUDE);
    }

    /**
     * @return the polarisations of the product's bands; bands whose names hold several polarisations (e.g. a ratio
     * band "Sigma0_VH_div_Sigma0_VV") are skipped
     */
    public static String[] getPolarisations(final Product product) {
        final Set<String> polarisationSet = new HashSet<>();
        for(Band band : product.getBands()) {
            final String pol;
            try {
                pol = OperatorUtils.getPolarizationFromBandName(band.getName());
            } catch (OperatorException e) {
                continue; // derived band combining polarisations
            }
            if(pol != null) {
                polarisationSet.add(pol);
            }
        }
        return polarisationSet.toArray(new String[polarisationSet.size()]);
    }

    public static String getBandPolarization(final String bandName, final MetadataElement absRoot) {
        final String pol = getPolarizationFromBandName(bandName);
        if (pol != null) {
            return pol;
        } else if(absRoot != null) {
            final String[] mdsPolar = getProductPolarization(absRoot);
            return mdsPolar[0];
        }
        return "";
    }

    public static String getPolarizationFromBandName(final String bandName) {

        // Account for possibilities like "x_HH_dB" or "x_HH_times_VV_conj"
        // where the last one will return an exception because it appears to contain
        // multiple polarizations
        String pol = "";
        final String bandNameLower = bandName.toLowerCase(java.util.Locale.ROOT);
        if (bandNameLower.contains("_hh")) {
            pol += "hh";
        }
        if (bandNameLower.contains("_vv")) {
            pol += "vv";
        }
        if (bandNameLower.contains("_hv")) {
            pol += "hv";
        }
        if (bandNameLower.contains("_vh")) {
            pol += "vh";
        }

        // compact pol ("_rh"/"_rv" must not be the start of a longer word such as "_rvi")
        if (containsToken(bandNameLower, "_rh")) {
            pol += "rh";
        }
        if (containsToken(bandNameLower, "_rv")) {
            pol += "rv";
        }
        if (bandNameLower.contains("_rch")) {
            pol += "rch";
        }
        if (bandNameLower.contains("_rcv")) {
            pol += "rcv";
        }

        if (pol.length() >= 2 && pol.length() <= 3) {
            return pol;
        } else if (pol.length() > 3) {
            throw new OperatorException("Band name contains multiple polarizations: " + pol);
        }
        return null;
    }

    /** true if {@code token} occurs in {@code name} and is not directly followed by a letter */
    private static boolean containsToken(final String name, final String token) {
        int i = name.indexOf(token);
        while (i >= 0) {
            final int end = i + token.length();
            if (end >= name.length() || !Character.isLetter(name.charAt(end))) {
                return true;
            }
            i = name.indexOf(token, i + 1);
        }
        return false;
    }

    /**
     * Get product polarizations for each band in the product.
     *
     * @param absRoot the AbstractMetadata
     * @return mdsPolar the string array to hold the polarization names
     */
    public static String[] getProductPolarization(final MetadataElement absRoot) {

        final String[] mdsPolar = new String[4];
        for (int i = 0; i < mdsPolar.length; ++i) {
            final String polarName = absRoot.getAttributeString(AbstractMetadata.polarTags[i], "").toLowerCase(java.util.Locale.ROOT);
            mdsPolar[i] = "";
            if (polarName.contains("hh") || polarName.contains("hv") || polarName.contains("vh") || polarName.contains("vv")) {
                mdsPolar[i] = polarName;
            }
        }
        return mdsPolar;
    }

    public static String getPrefixFromBandName(final String bandName) {

        final int idx1 = bandName.indexOf('_');
        if (idx1 != -1) {
            return bandName.substring(0, idx1);
        }
        final int idx2 = bandName.indexOf('-');
        if (idx2 != -1) {
            return bandName.substring(0, idx2);
        }
        final int idx3 = bandName.indexOf('.');
        if (idx3 != -1) {
            return bandName.substring(0, idx3);
        }
        return null;
    }

    public static String getSuffixFromBandName(final String bandName) {

        final int idx1 = bandName.indexOf('_');
        if (idx1 != -1) {
            return bandName.substring(idx1 + 1);
        }
        final int idx2 = bandName.indexOf('-');
        if (idx2 != -1) {
            return bandName.substring(idx2 + 1);
        }
        final int idx3 = bandName.indexOf('.');
        if (idx3 != -1) {
            return bandName.substring(idx3 + 1);
        }
        return null;
    }

    /**
     * Copy master GCPs to target product.
     *
     * @param group           input master GCP group
     * @param targetGCPGroup  output master GCP group
     * @param targetGeoCoding the geocoding of the target product
     */
    public static void copyGCPsToTarget(final ProductNodeGroup<Placemark> group,
                                        final ProductNodeGroup<Placemark> targetGCPGroup,
                                        final GeoCoding targetGeoCoding) {
        targetGCPGroup.removeAll();

        for (int i = 0; i < group.getNodeCount(); ++i) {
            final Placemark sPin = group.get(i);
            final Placemark tPin = Placemark.createPointPlacemark(GcpDescriptor.getInstance(),
                    sPin.getName(),
                    sPin.getLabel(),
                    sPin.getDescription(),
                    sPin.getPixelPos(),
                    sPin.getGeoPos(),
                    targetGeoCoding);

            targetGCPGroup.add(tPin);
        }
    }

    public static Product createDummyTargetProduct(final Product[] sourceProducts) {
        final Product targetProduct = new Product(sourceProducts[0].getName(),
                sourceProducts[0].getProductType(),
                sourceProducts[0].getSceneRasterWidth(),
                sourceProducts[0].getSceneRasterHeight());

        ProductUtils.copyProductNodes(sourceProducts[0], targetProduct);
        for (Product prod : sourceProducts) {
            for (Band band : prod.getBands()) {
                ProductUtils.copyBand(band.getName(), prod, band.getName(), targetProduct, false);
            }
        }
        return targetProduct;
    }

    public static String getAcquisitionDate(final MetadataElement root) {
        String dateString;
        try {
            final ProductData.UTC date = root.getAttributeUTC(AbstractMetadata.first_line_time);
            final DateFormat dateFormat = ProductData.UTC.createDateFormat("ddMMMyyyy");
            dateString = dateFormat.format(date.getAsDate());
        } catch (Exception e) {
            dateString = "";
        }
        return dateString;
    }

    public static String getAcquisitionTime(final MetadataElement root) {
        String dateString;
        try {
            final ProductData.UTC time = root.getAttributeUTC(AbstractMetadata.first_line_time);
            final DateFormat timeFormat = ProductData.UTC.createDateFormat("yyyyMMdd_HHmmss");
            dateString = timeFormat.format(time.getAsDate());
            dateString = dateString.replace('_', 'T').substring(0, dateString.length() - 2);
        } catch (Exception e) {
            dateString = "";
        }
        return dateString;
    }

    public static void createNewTiePointGridsAndGeoCoding(
            final Product sourceProduct, final Product targetProduct,
            final int gridWidth, final int gridHeight,
            final double subSamplingX, final double subSamplingY,
            final PixelPos[] newTiePointPos) {

        for(TiePointGrid tpg : sourceProduct.getTiePointGrids()) {

            final float[] newTiePointValues = new float[gridWidth * gridHeight];
            for (int k = 0; k < newTiePointPos.length; k++) {
                newTiePointValues[k] = (float)tpg.getPixelDouble(newTiePointPos[k].x, newTiePointPos[k].y);
            }

            final int disconnect = tpg.getName().equals(TPG_LONGITUDE) ? TiePointGrid.DISCONT_AT_180 : TiePointGrid.DISCONT_NONE;
            final TiePointGrid newTPG = new TiePointGrid(tpg.getName(),
                    gridWidth,
                    gridHeight,
                    0.0D,
                    0.0D,
                    subSamplingX,
                    subSamplingY,
                    newTiePointValues,
                    disconnect);

            if(targetProduct.containsTiePointGrid(tpg.getName())) {
                targetProduct.removeTiePointGrid(targetProduct.getTiePointGrid(tpg.getName()));
            }
            targetProduct.addTiePointGrid(newTPG);
        }

        TiePointGrid tgtLatTPG = targetProduct.getTiePointGrid(TPG_LATITUDE);
        TiePointGrid tgtLonTPG = targetProduct.getTiePointGrid(TPG_LONGITUDE);

        if(tgtLatTPG == null || tgtLonTPG == null) {
            final GeoCoding srcGeoCoding = sourceProduct.getSceneGeoCoding();

            final float[] latTiePoints = new float[gridWidth * gridHeight];
            final float[] lonTiePoints = new float[gridWidth * gridHeight];
            final GeoPos geoPos = new GeoPos();
            final PixelPos pixelPos = new PixelPos();
            for (int k = 0; k < newTiePointPos.length; k++) {
                pixelPos.setLocation(newTiePointPos[k].x, newTiePointPos[k].y);
                srcGeoCoding.getGeoPos(pixelPos, geoPos);
                latTiePoints[k] = (float)geoPos.lat;
                lonTiePoints[k] = (float)geoPos.lon;
            }

            tgtLatTPG = new TiePointGrid(TPG_LATITUDE,
                    gridWidth,
                    gridHeight,
                    0.0D,
                    0.0D,
                    subSamplingX,
                    subSamplingY,
                    latTiePoints,
                    TiePointGrid.DISCONT_NONE);

            tgtLonTPG = new TiePointGrid(TPG_LONGITUDE,
                    gridWidth,
                    gridHeight,
                    0.0f,
                    0.0f,
                    subSamplingX,
                    subSamplingY,
                    lonTiePoints,
                    TiePointGrid.DISCONT_AT_180);

            targetProduct.addTiePointGrid(tgtLatTPG);
            targetProduct.addTiePointGrid(tgtLonTPG);
        }

        final TiePointGeoCoding gc = new TiePointGeoCoding(tgtLatTPG, tgtLonTPG);

        targetProduct.setSceneGeoCoding(gc);
    }

    /**
     * get the selected bands
     *
     * @param sourceProduct   the input product
     * @param sourceBandNames the select band names
     * @param includeVirtualBands include virtual bands by default
     * @return the bands that exist; names that are not found are skipped and logged as a warning
     */
    public static Band[] getSourceBands(final Product sourceProduct, String[] sourceBandNames, final boolean includeVirtualBands) throws OperatorException {

        if (sourceBandNames == null || sourceBandNames.length == 0) {
            final Band[] bands = sourceProduct.getBands();
            final List<String> bandNameList = new ArrayList<>(sourceProduct.getNumBands());
            for (Band band : bands) {
                if (!(band instanceof VirtualBand) || includeVirtualBands)
                    bandNameList.add(band.getName());
            }
            sourceBandNames = bandNameList.toArray(new String[bandNameList.size()]);
        }

        final List<Band> sourceBandList = new ArrayList<>(sourceBandNames.length);
        for (final String sourceBandName : sourceBandNames) {
            final Band sourceBand = sourceProduct.getBand(sourceBandName);
            if (sourceBand != null) {
                sourceBandList.add(sourceBand);
            } else {
                SystemUtils.LOG.warning("Source band " + sourceBandName + " not found in " + sourceProduct.getName()
                                                + "; it is skipped");
            }
        }
        return sourceBandList.toArray(new Band[sourceBandList.size()]);
    }

    public static Band[] addBands(final Product targetProduct, final String[] targetBandNameList, final String suffix) {
        final List<Band> bandList = new ArrayList<>(targetBandNameList.length);
        for (String targetBandName : targetBandNameList) {

            final Band targetBand = new Band(targetBandName + suffix,
                    ProductData.TYPE_FLOAT32,
                    targetProduct.getSceneRasterWidth(),
                    targetProduct.getSceneRasterHeight());

            if (targetBandName.contains("_real")) {
                targetBand.setUnit(Unit.REAL);
            } else if (targetBandName.contains("_imag")) {
                targetBand.setUnit(Unit.IMAGINARY);
            } else {
                targetBand.setUnit(Unit.INTENSITY);
            }

            bandList.add(targetBand);
            targetProduct.addBand(targetBand);
        }
        return bandList.toArray(new Band[bandList.size()]);
    }

    public static void catchOperatorException(String opName, final Throwable e) throws OperatorException {
        String message = "";
        if (e.getMessage() != null) {
            message += e.getMessage();
        }
        if (e.getCause() != null && e.getCause().getMessage() != null && !e.getCause().getMessage().equals(e.getMessage())) {
            message += " due to " + e.getCause().getMessage();
        } else if (e.getMessage() == null || e.getMessage().isEmpty()) {
            message += e.toString();
            if (e.getCause() != null) {
                message += " due to " + e.getCause().toString();
            }
        }

        if (e instanceof Error) {
            throw (Error) e;   // OutOfMemoryError etc. must not become a catchable OperatorException
        }
        if (e instanceof InterruptedException) {
            Thread.currentThread().interrupt();
        }
        SystemUtils.LOG.severe(opName + ": " + message);
        throw new OperatorException(message, e);
    }

    /**
     * Compute source image geodetic boundary (minimum/maximum latitude/longitude) from the its corner
     * latitude/longitude.
     *
     * @param sourceProduct The input source product.
     * @return geoBoundary The object to pass back the max/min lat/lon.
     * @throws OperatorException for no geocoding
     */
    public static ImageGeoBoundary computeImageGeoBoundary(final Product sourceProduct) throws OperatorException {
        final ImageGeoBoundary geoBoundary = new ImageGeoBoundary();
        final GeoCoding geoCoding = sourceProduct.getSceneGeoCoding();
        if (geoCoding == null) {
            throw new OperatorException("Product does not contain a geocoding");
        }
        final GeoPos geoPosFirstNear = geoCoding.getGeoPos(new PixelPos(0.5f, 0.5f), null);
        final GeoPos geoPosFirstFar = geoCoding.getGeoPos(new PixelPos(sourceProduct.getSceneRasterWidth() - 0.5f, 0.5f), null);
        final GeoPos geoPosLastNear = geoCoding.getGeoPos(new PixelPos(0.5f, sourceProduct.getSceneRasterHeight() - 0.5f), null);
        final GeoPos geoPosLastFar = geoCoding.getGeoPos(new PixelPos(sourceProduct.getSceneRasterWidth() - 0.5f,
                sourceProduct.getSceneRasterHeight() - 0.5f), null);

        final double[] lats = {geoPosFirstNear.getLat(), geoPosFirstFar.getLat(), geoPosLastNear.getLat(), geoPosLastFar.getLat()};
        final double[] lons = {geoPosFirstNear.getLon(), geoPosFirstFar.getLon(), geoPosLastNear.getLon(), geoPosLastFar.getLon()};

        geoBoundary.latMin = 90.0;
        geoBoundary.latMax = -90.0;
        for (double lat : lats) {
            if (lat < geoBoundary.latMin) {
                geoBoundary.latMin = lat;
            }
            if (lat > geoBoundary.latMax) {
                geoBoundary.latMax = lat;
            }
        }

        geoBoundary.lonMin = 180.0;
        geoBoundary.lonMax = -180.0;
        for (double lon : lons) {
            if (lon < geoBoundary.lonMin) {
                geoBoundary.lonMin = lon;
            }
            if (lon > geoBoundary.lonMax) {
                geoBoundary.lonMax = lon;
            }
        }

        if (geoBoundary.lonMax - geoBoundary.lonMin >= 180) {
            geoBoundary.lonMin = 360.0;
            geoBoundary.lonMax = 0.0;
            for (double lon : lons) {
                if (lon < 0) {
                    lon += 360;
                }
                if (lon < geoBoundary.lonMin) {
                    geoBoundary.lonMin = lon;
                }
                if (lon > geoBoundary.lonMax) {
                    geoBoundary.lonMax = lon;
                }
            }
        }

        return geoBoundary;
    }

    public static class ImageGeoBoundary {
        public double latMin = 0.0, latMax = 0.0;
        public double lonMin = 0.0, lonMax = 0.0;
    }

    /**
     * Add the user selected bands to target product.
     *
     * @throws OperatorException The exceptions.
     */
    public static void addSelectedBands(final Product sourceProduct, final String[] sourceBandNames,
                                        final Product targetProduct,
                                        final Map<String, String[]> targetBandNameToSourceBandName,
                                        final boolean outputIntensity, final boolean outputFloat) throws OperatorException {

        final Band[] sourceBands = getSourceBands(sourceProduct, sourceBandNames, false);

        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(sourceProduct);
        final boolean isPolsar = absRoot != null && absRoot.getAttributeInt(AbstractMetadata.polsarData, 0) == 1;

        String targetBandName;
        for (int i = 0; i < sourceBands.length; i++) {

            final Band srcBand = sourceBands[i];
            final String srcUnit = srcBand.getUnit();
            final String unit = srcUnit == null ? "" : srcUnit;

            String targetUnit = "";

            if ((unit.contains(Unit.REAL) || unit.contains(Unit.IMAGINARY)) && outputIntensity && !isPolsar) {


                if (i == sourceBands.length - 1) {
                    throw new OperatorException("Real and imaginary bands should be selected in pairs");
                }
                final String nextUnit = sourceBands[i + 1].getUnit();
                if (nextUnit == null || !((unit.equals(Unit.REAL) && nextUnit.equals(Unit.IMAGINARY)) ||
                        (unit.equals(Unit.IMAGINARY) && nextUnit.equals(Unit.REAL)))) {
                    throw new OperatorException("Real and imaginary bands should be selected in pairs");
                }
                // keep the order i, q whichever comes first
                final Band realBand = unit.equals(Unit.REAL) ? srcBand : sourceBands[i + 1];
                final Band imagBand = unit.equals(Unit.REAL) ? sourceBands[i + 1] : srcBand;
                final String realSuffix = getSuffixFromBandName(realBand.getName());
                final String imagSuffix = getSuffixFromBandName(imagBand.getName());
                if (realSuffix != null && imagSuffix != null && !realSuffix.equals(imagSuffix)) {
                    throw new OperatorException("Real and imaginary bands should be selected in pairs: "
                                                        + realBand.getName() + " and " + imagBand.getName() + " do not match");
                }
                final String[] srcBandNames = {realBand.getName(), imagBand.getName()};
                targetBandName = "Intensity";
                if (realSuffix != null) {
                    targetBandName += '_' + realSuffix;
                }
                ++i;
                if (targetProduct.getBand(targetBandName) == null) {
                    targetBandNameToSourceBandName.put(targetBandName, srcBandNames);
                    targetUnit = Unit.INTENSITY;
                }

            } else {

                final String[] srcBandNames = {srcBand.getName()};
                targetBandName = srcBand.getName();
                if (targetProduct.getBand(targetBandName) == null) {
                    targetBandNameToSourceBandName.put(targetBandName, srcBandNames);
                    targetUnit = srcUnit == null ? Unit.AMPLITUDE : srcUnit;  // no unit: assumed amplitude, as before
                }
            }

            Dimension targetDim = getTargetDimensions(sourceProduct.getSceneRasterWidth(), sourceProduct.getSceneRasterHeight(),
                    targetProduct.getSceneRasterWidth(), targetProduct.getSceneRasterHeight(),
                    srcBand.getRasterWidth(), srcBand.getRasterHeight());

            if (targetProduct.getBand(targetBandName) == null) {
                int dataType = srcBand.getDataType();
                if (outputFloat)
                    dataType = ProductData.TYPE_FLOAT32;
                // I*I + Q*Q of int16 data reaches 2 * 32768^2, beyond INT32: use float for intensities of integers
                if (outputIntensity && Unit.INTENSITY.equals(targetUnit) && !ProductData.isFloatingPointType(dataType))
                    dataType = ProductData.TYPE_FLOAT32;
                else if (outputIntensity && (dataType == ProductData.TYPE_INT8 || dataType == ProductData.TYPE_INT16))
                    dataType = ProductData.TYPE_INT32;
                else if (outputIntensity && (dataType == ProductData.TYPE_UINT8 || dataType == ProductData.TYPE_UINT16))
                    dataType = ProductData.TYPE_UINT32;

                final Band targetBand = new Band(targetBandName, dataType, targetDim.width, targetDim.height);

                targetBand.setUnit(targetUnit);
                targetBand.setDescription(srcBand.getDescription());
                targetBand.setNoDataValue(srcBand.getNoDataValue());
                targetBand.setNoDataValueUsed(srcBand.isNoDataValueUsed());

                targetProduct.addBand(targetBand);

                if(srcBand.hasGeoCoding()) {
                    // copy band geocoding after target band added to target product
                    ProductUtils.copyGeoCoding(srcBand, targetBand);
                }
            }
        }

        if(targetProduct.getNumBands() == 0) {
            throw new OperatorException("Target product has no bands");
        }
    }

    static Dimension getTargetDimensions(int srcProductWidth, int srcProductHeight,
                                                int trgProductWidth, int trgProductHeight,
                                                int srcBandWidth, int srcBandHeight) {
        if (srcProductWidth == srcBandWidth && srcProductHeight == srcBandHeight) {
            return new Dimension(trgProductWidth, trgProductHeight);
        } else {
            double ratioW = srcProductWidth / (double) trgProductWidth;
            double ratioH = srcProductHeight / (double) trgProductHeight;
            int targetWidth = (int) (srcBandWidth / ratioW);
            int targetHeight = (int) (srcBandHeight / ratioH);
            return new Dimension(targetWidth, targetHeight);
        }
    }

    /**
     * Get an array of rectangles for all source tiles of the image
     *
     * @param sourceProduct the input
     * @param tileSize      the rect
     * @param margin        feathered area
     * @return Array of rectangles
     */
    public static Rectangle[] getAllTileRectangles(final Product sourceProduct, final Dimension tileSize,
                                                   final int margin) {

        final int width = sourceProduct.getSceneRasterWidth();
        final int height = sourceProduct.getSceneRasterHeight();
        // an image smaller than one tile is used whole, margins included (as always: statistics such as the
        // polarimetric span min/max of small images and subsets depend on it)
        if (tileSize.getHeight() > height || tileSize.getWidth() > width) {
            return new Rectangle[]{new Rectangle(0, 0, width, height)};
        }
        final int rasterHeight = height - margin - margin;
        final int rasterWidth = width - margin - margin;
        if (rasterWidth <= 0 || rasterHeight <= 0) {
            // the margins cover the whole image: one tile with all of it (used to be an empty or negative boundary)
            return new Rectangle[]{new Rectangle(0, 0, width, height)};
        }

        final Rectangle boundary = new Rectangle(margin, margin, rasterWidth, rasterHeight);

        final int tileCountX = MathUtils.ceilInt(boundary.width / (double) tileSize.width);
        final int tileCountY = MathUtils.ceilInt(boundary.height / (double) tileSize.height);

        final Rectangle[] rectangles = new Rectangle[tileCountX * tileCountY];
        int index = 0;
        for (int tileY = 0; tileY < tileCountY; tileY++) {
            for (int tileX = 0; tileX < tileCountX; tileX++) {
                final Rectangle tileRectangle = new Rectangle(tileX * tileSize.width + margin,
                        tileY * tileSize.height + margin,
                        tileSize.width,
                        tileSize.height);
                final Rectangle intersection = boundary.intersection(tileRectangle);
                rectangles[index] = intersection;
                index++;
            }
        }
        return rectangles;
    }


    /**
     * Compute source image geodetic boundary (minimum/maximum latitude/longitude) from the its corner
     * latitude/longitude. When a product crosses the antimeridian, or the products are closer to each other across it,
     * the longitudes run on beyond 180 degrees, both the boundary and the corner longitudes stored per product (see
     * {@link SourcePixelLocator} for the way back). A wide extent alone, such as that of a global product, is no
     * crossing. Corners without a geo-position (NaN) are ignored.
     *
     * @param sourceProducts the list of input products
     * @param scnProp        the output scene properties
     * @throws OperatorException if a product has no geocoding or no corner has a geo-position
     */
    public static void computeImageGeoBoundary(final Product[] sourceProducts, final SceneProperties scnProp) {

        scnProp.latMin = 90.0f;
        scnProp.latMax = -90.0f;
        scnProp.lonMin = 180.0f;
        scnProp.lonMax = -180.0f;
        scnProp.srcCornerLatitudeMap.clear();       // the object may have been used for other products
        scnProp.srcCornerLongitudeMap.clear();
        boolean anyCorner = false;

        for (final Product srcProd : sourceProducts) {
            final GeoCoding geoCoding = srcProd.getSceneGeoCoding();
            if (geoCoding == null) {
                throw new OperatorException("Product " + srcProd.getName() + " does not contain a geocoding");
            }
            final GeoPos geoPosFirstNear = geoCoding.getGeoPos(new PixelPos(0, 0), null);
            final GeoPos geoPosFirstFar = geoCoding.getGeoPos(new PixelPos(srcProd.getSceneRasterWidth() - 1, 0), null);
            final GeoPos geoPosLastNear = geoCoding.getGeoPos(new PixelPos(0, srcProd.getSceneRasterHeight() - 1), null);
            final GeoPos geoPosLastFar = geoCoding.getGeoPos(new PixelPos(srcProd.getSceneRasterWidth() - 1,
                    srcProd.getSceneRasterHeight() - 1), null);

            final double[] lats = {geoPosFirstNear.getLat(), geoPosFirstFar.getLat(), geoPosLastNear.getLat(), geoPosLastFar.getLat()};
            final double[] lons = {geoPosFirstNear.getLon(), geoPosFirstFar.getLon(), geoPosLastNear.getLon(), geoPosLastFar.getLon()};
            scnProp.srcCornerLatitudeMap.put(srcProd, lats);
            scnProp.srcCornerLongitudeMap.put(srcProd, lons);

            for (int i = 0; i < 4; i++) {
                if (Double.isNaN(lats[i]) || Double.isNaN(lons[i])) {
                    continue;
                }
                scnProp.latMin = Math.min(scnProp.latMin, lats[i]);
                scnProp.latMax = Math.max(scnProp.latMax, lats[i]);
                scnProp.lonMin = Math.min(scnProp.lonMin, lons[i]);
                scnProp.lonMax = Math.max(scnProp.lonMax, lons[i]);
                anyCorner = true;
            }
        }

        if (!anyCorner) {
            throw new OperatorException("None of the product corners has a geo-position");
        }

        if (scnProp.lonMax - scnProp.lonMin > 90) {
            // the corners of a product crossing the antimeridian, or of products on both sides of it, are far apart
            unwrapLongitudes(scnProp);
        }
    }

    /**
     * Replaces the longitude bounds and the corner longitudes by the shortest range of longitudes that holds every
     * product in one piece, if there is a shorter one or the present one tears a product apart.
     */
    private static void unwrapLongitudes(final SceneProperties scnProp) {
        final Map<Product, double[]> continuous = new HashMap<>();
        final List<double[]> ranges = new ArrayList<>();        // {west in -180..180, east}
        boolean torn = false;
        for (Map.Entry<Product, double[]> e : scnProp.srcCornerLongitudeMap.entrySet()) {
            final double[] lons = continuousCornerLongitudes(e.getKey(), e.getValue());
            double west = Double.POSITIVE_INFINITY;
            double east = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < 4; i++) {
                if (!Double.isNaN(lons[i])) {
                    west = Math.min(west, lons[i]);
                    east = Math.max(east, lons[i]);
                    torn |= Math.abs(lons[i] - e.getValue()[i]) > 1;
                }
            }
            continuous.put(e.getKey(), lons);
            if (west <= east) {
                final double shift = -360 * Math.floor((west + 180) / 360);
                ranges.add(new double[]{west + shift, east + shift});
            }
        }

        // the scene starts after the widest gap between the products
        ranges.sort(Comparator.comparingDouble(r -> r[0]));
        double covered = Double.NEGATIVE_INFINITY;
        for (double[] range : ranges) {
            covered = Math.max(covered, range[1] - 360);        // products reaching over the antimeridian
        }
        double start = -180;
        double gap = 0;
        for (double[] range : ranges) {
            if (range[0] - covered > gap) {
                gap = range[0] - covered;
                start = range[0];
            }
            covered = Math.max(covered, range[1]);
        }
        if (!torn && 360 - gap > scnProp.lonMax - scnProp.lonMin - 1) {
            return;
        }
        final boolean allAround = gap < 1;
        if (allAround) {
            start = -180;
        }
        scnProp.lonMin = start;
        scnProp.lonMax = start + 360 - (allAround ? 0 : gap);
        for (Map.Entry<Product, double[]> e : continuous.entrySet()) {
            final double[] lons = e.getValue();
            final double west = Arrays.stream(lons).filter(lon -> !Double.isNaN(lon)).min().orElse(Double.NaN);
            final double shift = -360 * Math.floor((west - start) / 360 + 1e-9);
            for (int i = 0; i < 4; i++) {
                lons[i] += shift;
            }
            if (Arrays.stream(lons).anyMatch(lon -> lon > scnProp.lonMax + 1e-6)) {
                // around the globe and beyond its end: at both ends of the scene
                lons[0] = lons[2] = scnProp.lonMin;
                lons[1] = lons[3] = scnProp.lonMax;
            }
            scnProp.srcCornerLongitudeMap.put(e.getKey(), lons);
        }
    }

    /**
     * The corner longitudes (first near, first far, last near, last far) of a product without the jump at the
     * antimeridian, found by following the longitude along the image border. They start with the first valid corner
     * and may lie outside -180..180. For a product around a pole there are none: the corners are returned as they are.
     */
    private static double[] continuousCornerLongitudes(final Product product, final double[] corners) {
        final int steps = 16;       // per side: 22.5 degrees each for a global product
        final GeoCoding geoCoding = product.getSceneGeoCoding();
        final double right = product.getSceneRasterWidth() - 1;
        final double bottom = product.getSceneRasterHeight() - 1;
        final double[][] path = {{0, 0}, {right, 0}, {right, bottom}, {0, bottom}, {0, 0}};
        final int[] cornerIndex = {0, 1, 3, 2};
        final double[] result = {Double.NaN, Double.NaN, Double.NaN, Double.NaN};
        final GeoPos geoPos = new GeoPos();
        double first = Double.NaN;
        double current = Double.NaN;
        for (int side = 0; side < 4; side++) {
            for (int i = 0; i < steps; i++) {
                final double lon;
                if (i == 0) {
                    lon = corners[cornerIndex[side]];
                } else {
                    final double t = i / (double) steps;
                    geoCoding.getGeoPos(new PixelPos(path[side][0] + t * (path[side + 1][0] - path[side][0]),
                            path[side][1] + t * (path[side + 1][1] - path[side][1])), geoPos);
                    lon = geoPos.isValid() ? geoPos.lon : Double.NaN;
                }
                if (Double.isNaN(lon)) {
                    continue;
                }
                current = Double.isNaN(current) ? lon : lon - 360 * Math.rint((lon - current) / 360);
                if (Double.isNaN(first)) {
                    first = current;
                }
                if (i == 0) {
                    result[cornerIndex[side]] = current;
                }
            }
        }
        final boolean aroundPole = Math.abs(first - current) > 180;     // did not come back to the first corner
        return aroundPole ? corners.clone() : result;
    }

    public static void getSceneDimensions(final double minSpacing, final SceneProperties scnProp) {
        double minAbsLat;
        if (scnProp.latMin * scnProp.latMax > 0) {
            minAbsLat = Math.min(Math.abs(scnProp.latMin), Math.abs(scnProp.latMax)) * Constants.DTOR;
        } else {
            minAbsLat = 0.0;
        }
        double delLat = minSpacing / Constants.MeanEarthRadius * Constants.RTOD;
        double delLon = minSpacing / (Constants.MeanEarthRadius * Math.cos(minAbsLat)) * Constants.RTOD;
        delLat = Math.min(delLat, delLon);
        delLon = delLat;

        scnProp.sceneWidth = (int) ((scnProp.lonMax - scnProp.lonMin) / delLon) + 1;
        scnProp.sceneHeight = (int) ((scnProp.latMax - scnProp.latMin) / delLat) + 1;
    }

    public static void addGeoCoding(final Product product, final SceneProperties scnProp) {

        final int sceneWidth = product.getSceneRasterWidth();
        final int sceneHeight = product.getSceneRasterHeight();
        // a one-pixel-wide (or -high) scene has no spacing in that direction: 0/0 made every tie point NaN
        final double delLon = scnProp.sceneWidth > 1 ? (scnProp.lonMax - scnProp.lonMin) / (scnProp.sceneWidth - 1) : 0;
        final double delLat = scnProp.sceneHeight > 1 ? (scnProp.latMax - scnProp.latMin) / (scnProp.sceneHeight - 1) : 0;

        final int gridWidth = 11;
        final int gridHeight = 11;
        // whole-pixel spacing as before (keeps existing outputs), but at least one pixel: it was 0 for scenes
        // narrower than 11 pixels, an invalid grid
        final int subSamplingX = Math.max(1, (sceneWidth - 1) / (gridWidth - 1));
        final int subSamplingY = Math.max(1, (sceneHeight - 1) / (gridHeight - 1));
        final float[] latTiePoints = new float[gridWidth*gridHeight];
        final float[] lonTiePoints = new float[gridWidth*gridHeight];

        for (int i = 0; i < gridHeight; ++i) {
            for (int j = 0; j < gridWidth; ++j) {
                latTiePoints[i*gridWidth + j] = (float)(scnProp.latMax - i*subSamplingY*delLat);
                lonTiePoints[i*gridWidth + j] = (float)(scnProp.lonMin + j*subSamplingX*delLon);
                //System.out.print(lonTiePoints[i*gridHeight + j]);
                //System.out.print(" ");
            }
            //System.out.println();
        }

        final TiePointGrid latGrid = new TiePointGrid("latitude", gridWidth, gridHeight, 0.5f, 0.5f,
                subSamplingX, subSamplingY, latTiePoints);
        latGrid.setUnit(Unit.DEGREES);

        final TiePointGrid lonGrid = new TiePointGrid("longitude", gridWidth, gridHeight, 0.5f, 0.5f,
                subSamplingX, subSamplingY, lonTiePoints, TiePointGrid.DISCONT_AT_180);
        lonGrid.setUnit(Unit.DEGREES);

        if (product.getTiePointGrid(latGrid.getName()) != null) {
            product.removeTiePointGrid(product.getTiePointGrid(latGrid.getName()));
        }

        if (product.getTiePointGrid(lonGrid.getName()) != null) {
            product.removeTiePointGrid(product.getTiePointGrid(lonGrid.getName()));
        }

        product.addTiePointGrid(latGrid);
        product.addTiePointGrid(lonGrid);
        product.setSceneGeoCoding(new TiePointGeoCoding(latGrid, lonGrid));
    }

    public static class SceneProperties {
        public int sceneWidth, sceneHeight;
        public double latMin, lonMin, latMax, lonMax;

        public final Map<Product, double[]> srcCornerLatitudeMap = new HashMap<>(10);
        public final Map<Product, double[]> srcCornerLongitudeMap = new HashMap<>(10);
    }

}
