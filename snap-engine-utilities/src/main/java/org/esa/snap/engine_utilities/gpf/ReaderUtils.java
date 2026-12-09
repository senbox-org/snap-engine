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
package org.esa.snap.engine_utilities.gpf;

import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.dataio.ProductWriter;
import org.esa.snap.core.datamodel.*;
import org.esa.snap.core.dataop.barithm.BandArithmetic;
import org.esa.snap.core.util.Guardian;
import org.esa.snap.core.util.StringUtils;
import org.esa.snap.core.util.math.MathUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.InvalidPathException;
import java.nio.file.Paths;
import java.text.DateFormat;
import java.util.Arrays;

/**
 * Common functions for readers
 */
public final class ReaderUtils {

    private static final String[] MONTHS = new String[]{"JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC"};

    public static Band createVirtualPhaseBand(final Product product, final Band bandI, final Band bandQ, final String countStr) {
        final String expression = "atan2(" + BandArithmetic.createExternalName(bandQ.getName()) + ','
                + BandArithmetic.createExternalName(bandI.getName()) + ')';

        final VirtualBand virtBand = new VirtualBand("Phase" + countStr,
                ProductData.TYPE_FLOAT32,
                bandI.getRasterWidth(),
                bandI.getRasterHeight(),
                expression);
        virtBand.setUnit(Unit.PHASE);
        virtBand.setDescription("Phase from complex data");
        if (bandI.isNoDataValueUsed()) {
            virtBand.setNoDataValueUsed(true);
            virtBand.setNoDataValue(bandI.getNoDataValue());
        }
        virtBand.setOwner(product);
        product.addBand(virtBand);

        return virtBand;
    }

    public static String createName(String origName, String newPrefix) {
        int sepPos = origName.indexOf("_");
        if (sepPos < 0) {
            sepPos = origName.length();
        }
        return newPrefix + origName.substring(sepPos);
    }

    public static Band createVirtualIntensityBand(final Product product, final Band bandI, final Band bandQ, final String suffix) {
        return createVirtualIntensityBand(product, bandI, bandQ, createName(bandI.getName(), "Intensity"), suffix);
    }

    public static Band createVirtualIntensityBand(final Product product, final Band bandI, final Band bandQ,
                                                  final String bandName, final String suffix) {
        final double nodatavalueI = bandI.getNoDataValue();
        final String expression = noDataCondition(bandI, bandQ) + " ? " + nodatavalueI + " : " + powerExpression(bandI, bandQ);

        String name = bandName;
        if (!name.endsWith(suffix)) {
            name += suffix;
        }
        final VirtualBand virtBand = new VirtualBand(name,
                ProductData.TYPE_FLOAT32,
                bandI.getRasterWidth(),
                bandI.getRasterHeight(),
                expression);
        virtBand.setUnit(Unit.INTENSITY);
        virtBand.setDescription("Intensity from complex data");
        virtBand.setNoDataValueUsed(true);
        virtBand.setNoDataValue(nodatavalueI);
        virtBand.setOwner(product);
        product.addBand(virtBand);

        if (bandI.getGeoCoding() != product.getSceneGeoCoding()) {
            virtBand.setGeoCoding(bandI.getGeoCoding());
        }
        // set as band to use for quicklook
        product.setQuicklookBandName(virtBand.getName());

        return virtBand;
    }

    public static Band createVirtualIntensityDBBand(final Product product, final Band bandI, final Band bandQ, final String suffix) {
        return createVirtualIntensityDBBand(product, bandI, bandQ, createName(bandI.getName(), "Intensity"), suffix);
    }

    public static Band createVirtualIntensityDBBand(final Product product, final Band bandI, final Band bandQ,
                                                    final String bandName, final String suffix) {
        final double nodatavalueI = bandI.getNoDataValue();
        final String expression = noDataCondition(bandI, bandQ) + " ? " + nodatavalueI + " : 10.0*log10(" +
                powerExpression(bandI, bandQ) + ")";

        String name = bandName;
        if (!name.endsWith(suffix)) {
            name += suffix;
        }
        final VirtualBand virtBand = new VirtualBand(name + "_db",
                ProductData.TYPE_FLOAT32,
                bandI.getRasterWidth(),
                bandI.getRasterHeight(),
                expression);
        virtBand.setUnit(Unit.INTENSITY_DB);
        virtBand.setDescription("Intensity in dB from complex data");
        virtBand.setNoDataValueUsed(true);
        virtBand.setNoDataValue(nodatavalueI);
        virtBand.setOwner(product);
        product.addBand(virtBand);

        if (bandI.getGeoCoding() != product.getSceneGeoCoding()) {
            virtBand.setGeoCoding(bandI.getGeoCoding());
        }
        // set as band to use for quicklook
        product.setQuicklookBandName(virtBand.getName());

        return virtBand;
    }

    /**
     * A complex sample is no-data only when both its I and its Q value are no-data (I == 0 with Q != 0 is a valid
     * sample).
     */
    static String noDataCondition(final Band bandI, final Band bandQ) {
        return "(" + BandArithmetic.createExternalName(bandI.getName()) + " == " + bandI.getNoDataValue() + " && "
                + BandArithmetic.createExternalName(bandQ.getName()) + " == " + bandQ.getNoDataValue() + ")";
    }

    static String powerExpression(final Band bandI, final Band bandQ) {
        final String i = BandArithmetic.createExternalName(bandI.getName());
        final String q = BandArithmetic.createExternalName(bandQ.getName());
        return i + " * " + i + " + " + q + " * " + q;
    }

    /**
     * Returns a <code>Path</code> if the given input is a <code>String</code>,a <code>File</code> or <code>Path</code>,
     * otherwise it returns null;
     *
     * @param input an input object of unknown type
     * @return a <code>Path</code> or <code>null</code> it the input can not be resolved to a <code>Path</code>.
     */
    public static Path getPathFromInput(final Object input) {
        if (input instanceof String) {
            try {
                return Paths.get((String) input);
            } catch (InvalidPathException e) {
                return null;
            }
        } else if (input instanceof File) {
            return ((File) input).toPath();
        } else if (input instanceof Path) {
            return (Path) input;
        }
        return null;
    }

    public static void addGeoCoding(final Product product, final float[] latCorners, final float[] lonCorners) {

        if (latCorners == null || lonCorners == null) return;

        final int gridWidth = Math.min(10, Math.max(2, product.getSceneRasterWidth()));
        final int gridHeight = Math.min(10, Math.max(2, product.getSceneRasterHeight()));

        final float[] fineLatTiePoints = new float[gridWidth * gridHeight];
        ReaderUtils.createFineTiePointGrid(2, 2, gridWidth, gridHeight, latCorners, fineLatTiePoints);

        // the corners are the centres of the first and last pixels: tie points span 0.5 .. W-0.5
        final double subSamplingX = cornerSubSampling(product.getSceneRasterWidth(), gridWidth);
        final double subSamplingY = cornerSubSampling(product.getSceneRasterHeight(), gridHeight);

        final TiePointGrid latGrid = new TiePointGrid(OperatorUtils.TPG_LATITUDE, gridWidth, gridHeight, 0.5f, 0.5f,
                subSamplingX, subSamplingY, fineLatTiePoints);
        latGrid.setUnit(Unit.DEGREES);

        final float[] fineLonTiePoints = new float[gridWidth * gridHeight];
        ReaderUtils.createFineTiePointGrid(2, 2, gridWidth, gridHeight, lonCorners, fineLonTiePoints);

        final TiePointGrid lonGrid = new TiePointGrid(OperatorUtils.TPG_LONGITUDE, gridWidth, gridHeight, 0.5f, 0.5f,
                subSamplingX, subSamplingY, fineLonTiePoints, TiePointGrid.DISCONT_AT_180);
        lonGrid.setUnit(Unit.DEGREES);

        final TiePointGeoCoding tpGeoCoding = new TiePointGeoCoding(latGrid, lonGrid);

        product.addTiePointGrid(latGrid);
        product.addTiePointGrid(lonGrid);
        product.setSceneGeoCoding(tpGeoCoding);
    }

    public static void addGeoCoding(final Product product, final double[] latCorners, final double[] lonCorners) {

        if (latCorners == null || lonCorners == null) return;

        final int gridWidth = Math.min(10, Math.max(2, product.getSceneRasterWidth()));
        final int gridHeight = Math.min(10, Math.max(2, product.getSceneRasterHeight()));

        final float[] fineLatTiePoints = new float[gridWidth * gridHeight];
        ReaderUtils.createFineTiePointGrid(2, 2, gridWidth, gridHeight, latCorners, fineLatTiePoints);

        // the corners are the centres of the first and last pixels: tie points span 0.5 .. W-0.5
        final double subSamplingX = cornerSubSampling(product.getSceneRasterWidth(), gridWidth);
        final double subSamplingY = cornerSubSampling(product.getSceneRasterHeight(), gridHeight);

        final TiePointGrid latGrid = new TiePointGrid(OperatorUtils.TPG_LATITUDE, gridWidth, gridHeight, 0.5f, 0.5f,
                subSamplingX, subSamplingY, fineLatTiePoints);
        latGrid.setUnit(Unit.DEGREES);

        final float[] fineLonTiePoints = new float[gridWidth * gridHeight];
        ReaderUtils.createFineTiePointGrid(2, 2, gridWidth, gridHeight, lonCorners, fineLonTiePoints);

        final TiePointGrid lonGrid = new TiePointGrid(OperatorUtils.TPG_LONGITUDE, gridWidth, gridHeight, 0.5f, 0.5f,
                subSamplingX, subSamplingY, fineLonTiePoints, TiePointGrid.DISCONT_AT_180);
        lonGrid.setUnit(Unit.DEGREES);

        final TiePointGeoCoding tpGeoCoding = new TiePointGeoCoding(latGrid, lonGrid);

        product.addTiePointGrid(latGrid);
        product.addTiePointGrid(lonGrid);
        product.setSceneGeoCoding(tpGeoCoding);
    }

    static double cornerSubSampling(final int rasterSize, final int gridSize) {
        final double s = (rasterSize - 1) / (double) (gridSize - 1);
        return s > 0 ? s : 1.0; // one-pixel raster: any spacing keeps the grid valid
    }

    public static void createFineTiePointGrid(final int coarseGridWidth,
                                              final int coarseGridHeight,
                                              final int fineGridWidth,
                                              final int fineGridHeight,
                                              final float[] coarseTiePoints,
                                              final float[] fineTiePoints) {

        if (coarseTiePoints == null || coarseTiePoints.length != coarseGridWidth * coarseGridHeight) {
            throw new IllegalArgumentException(
                    "coarse tie point array size does not match 'coarseGridWidth' x 'coarseGridHeight'");
        }

        if (fineTiePoints == null || fineTiePoints.length != fineGridWidth * fineGridHeight) {
            throw new IllegalArgumentException(
                    "fine tie point array size does not match 'fineGridWidth' x 'fineGridHeight'");
        }

        int k = 0;
        for (int r = 0; r < fineGridHeight; r++) {

            final double lambdaR = r / (double) (fineGridHeight - 1);
            final double betaR = lambdaR * (coarseGridHeight - 1);
            final int j0 = (int) (betaR);
            final int j1 = Math.min(j0 + 1, coarseGridHeight - 1);
            final double wj = betaR - j0;

            for (int c = 0; c < fineGridWidth; c++) {

                final double lambdaC = c / (double) (fineGridWidth - 1);
                final double betaC = lambdaC * (coarseGridWidth - 1);
                final int i0 = (int) (betaC);
                final int i1 = Math.min(i0 + 1, coarseGridWidth - 1);
                final double wi = betaC - i0;

                fineTiePoints[k++] = (float) MathUtils.interpolate2D(wi, wj,
                        coarseTiePoints[i0 + j0 * coarseGridWidth],
                        coarseTiePoints[i1 + j0 * coarseGridWidth],
                        coarseTiePoints[i0 + j1 * coarseGridWidth],
                        coarseTiePoints[i1 + j1 * coarseGridWidth]);
            }
        }
    }

    public static void createFineTiePointGrid(final int coarseGridWidth,
                                              final int coarseGridHeight,
                                              final int fineGridWidth,
                                              final int fineGridHeight,
                                              final double[] coarseTiePoints,
                                              final float[] fineTiePoints) {

        if (coarseTiePoints == null || coarseTiePoints.length != coarseGridWidth * coarseGridHeight) {
            throw new IllegalArgumentException(
                    "coarse tie point array size does not match 'coarseGridWidth' x 'coarseGridHeight'");
        }

        if (fineTiePoints == null || fineTiePoints.length != fineGridWidth * fineGridHeight) {
            throw new IllegalArgumentException(
                    "fine tie point array size does not match 'fineGridWidth' x 'fineGridHeight'");
        }

        int k = 0;
        for (int r = 0; r < fineGridHeight; r++) {

            final double lambdaR = r / (double) (fineGridHeight - 1);
            final double betaR = lambdaR * (coarseGridHeight - 1);
            final int j0 = (int) (betaR);
            final int j1 = Math.min(j0 + 1, coarseGridHeight - 1);
            final double wj = betaR - j0;

            for (int c = 0; c < fineGridWidth; c++) {

                final double lambdaC = c / (double) (fineGridWidth - 1);
                final double betaC = lambdaC * (coarseGridWidth - 1);
                final int i0 = (int) (betaC);
                final int i1 = Math.min(i0 + 1, coarseGridWidth - 1);
                final double wi = betaC - i0;

                fineTiePoints[k++] = (float) MathUtils.interpolate2D(wi, wj,
                        coarseTiePoints[i0 + j0 * coarseGridWidth],
                        coarseTiePoints[i1 + j0 * coarseGridWidth],
                        coarseTiePoints[i0 + j1 * coarseGridWidth],
                        coarseTiePoints[i1 + j1 * coarseGridWidth]);
            }
        }
    }

    public static double getLineTimeInterval(final ProductData.UTC startUTC, final ProductData.UTC endUTC, final int sceneHeight) {
        if (startUTC == null || endUTC == null || sceneHeight < 2)
            return 0;
        final double startTime = startUTC.getMJD() * 24.0 * 3600.0;
        final double stopTime = endUTC.getMJD() * 24.0 * 3600.0;
        return (stopTime - startTime) / (double) (sceneHeight - 1);
    }

    public static void addMetadataProductSize(final Product product) {
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        if (absRoot != null) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.TOT_SIZE, ReaderUtils.getTotalSize(product));
        }
    }

    public static int getTotalSize(final Product product) {
        return (int) (product.getRawStorageSize() / (1024.0f * 1024.0f));
    }

    public static void addMetadataIncidenceAngles(final Product product) {
        final TiePointGrid tpg = product.getTiePointGrid(OperatorUtils.TPG_INCIDENT_ANGLE);
        if (tpg == null)
            return;

        final int midAz = product.getSceneRasterHeight() / 2;
        final double inc1 = tpg.getPixelDouble(0, midAz);
        final double inc2 = tpg.getPixelDouble(product.getSceneRasterWidth(), midAz);

        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.incidence_near, Math.min(inc1, inc2));
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.incidence_far, Math.max(inc1, inc2));
    }

    public static ProductData.UTC getTime(final MetadataElement elem, final String tag, final DateFormat timeFormat) {
        if (elem == null)
            return AbstractMetadata.noMetadataUTC();
        final String timeStr = createValidUTCString(elem.getAttributeString(tag, " ").toUpperCase(java.util.Locale.ROOT),
                new char[]{':', '.', '-', '+'}, ' ').trim();   // '+': keep positive UTC offsets
        return AbstractMetadata.parseUTC(timeStr, timeFormat);
    }

    public static String createValidUTCString(final String name, final char[] validChars, final char replaceChar) {
        Guardian.assertNotNull("name", name);
        char[] sortedValidChars;
        if (validChars == null) {
            sortedValidChars = new char[5];
        } else {
            sortedValidChars = validChars.clone();
        }
        Arrays.sort(sortedValidChars);
        final StringBuilder validName = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            String month = name.substring(i, Math.min(name.length(), i + 3));
            if (StringUtils.contains(MONTHS, month)) {
                i += 2;
                validName.append(month);
                continue;
            }
            final char ch = name.charAt(i);
            if (Character.isDigit(ch)) {
                validName.append(ch);
            } else if (Arrays.binarySearch(sortedValidChars, ch) >= 0) {
                validName.append(ch);
            } else {
                validName.append(replaceChar);
            }
        }
        return validName.toString();
    }

    public static String findExtensionForFormat(final String formatName) {
        final ProductWriter writer = ProductIO.getProductWriter(formatName);
        if (writer == null) {
            throw new IllegalArgumentException("No product writer for format " + formatName);
        }
        return writer.getWriterPlugIn().getDefaultFileExtensions()[0];
    }
}
