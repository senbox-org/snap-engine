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
package org.esa.snap.dem.dataio;

import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.dataop.dem.ElevationModel;
import org.esa.snap.core.dataop.dem.ElevationModelDescriptor;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.core.dataop.resamp.ResamplingFactory;
import org.esa.snap.engine_utilities.eo.Constants;
import org.esa.snap.engine_utilities.gpf.CommonReaders;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.CancellationException;

public class FileElevationModel implements ElevationModel, Resampling.Raster {

    private Resampling resampling;
    private ThreadLocal<Resampling.Index> threadIndex;
    private static final ThreadLocal<PixelPos> THREAD_PIXEL_POS = ThreadLocal.withInitial(PixelPos::new);
    private Resampling.Raster resamplingRaster;
    private GeoCoding tileGeocoding;

    private FileElevationTile fileElevationTile;

    private int RASTER_WIDTH;
    private int RASTER_HEIGHT;
    private double noDataValue = 0.0;
    private long noDataBits = Double.doubleToLongBits(0.0);
    private int noDataFloatBits = Float.floatToIntBits(0.0f);

    public FileElevationModel(final File file, final String resamplingMethodName, final Double demNoDataValue) throws IOException {
        this(file, resamplingMethodName, demNoDataValue, true);
    }

    /**
     * @param applyEGM whether EGM96 geoid heights are added to the DEM samples. When false the geoid is never
     *                 loaded, so an external DEM can be used offline.
     */
    public FileElevationModel(final File file, final String resamplingMethodName, final Double demNoDataValue,
                              final boolean applyEGM) throws IOException {
        if (resamplingMethodName == null || resamplingMethodName.isEmpty()) {
            throw new IOException("Resampling method is not specified");
        }
        if (resamplingMethodName.equals(DEMFactory.DELAUNAY_INTERPOLATION)) {
            throw new IOException("Delaunay interpolation for an external DEM file is currently not supported");
        }
        final Resampling resamplingMethod = ResamplingFactory.createResampling(resamplingMethodName);
        if (resamplingMethod == null) {
            throw new IOException("Resampling method '" + resamplingMethodName + "' is invalid");
        }
        init(file, resamplingMethod, demNoDataValue, applyEGM);
    }

    private void init(final File file, final Resampling resamplingMethod, Double demNoDataValue,
                      final boolean applyEGM) throws IOException {
        final Product product = CommonReaders.readProduct(file);
        if (product == null) {
            throw new IOException("No product reader found for " + file);
        }
        try {
            if (product.getNumBands() == 0) {
                throw new IOException(file + " contains no bands");
            }
            tileGeocoding = product.getSceneGeoCoding();
            if (tileGeocoding == null) {
                throw new IOException(file + " has an invalid or unsupported geocoding");
            }
            RASTER_WIDTH = product.getBandAt(0).getRasterWidth();
            RASTER_HEIGHT = product.getBandAt(0).getRasterHeight();
            if (demNoDataValue == null) {
                noDataValue = product.getBandAt(0).getGeophysicalNoDataValue();   // the samples are scaled too
            } else {
                noDataValue = demNoDataValue;
            }
            noDataBits = Double.doubleToLongBits(noDataValue);
            noDataFloatBits = Float.floatToIntBits((float) noDataValue);

            fileElevationTile = new FileElevationTile(product, noDataValue, applyEGM);
            resampling = resamplingMethod;
            threadIndex = ThreadLocal.withInitial(resamplingMethod::createIndex);
            resamplingRaster = this;
        } catch (IOException | RuntimeException e) {
            if (fileElevationTile != null) {
                fileElevationTile.dispose();
            } else {
                product.dispose();
            }
            throw e;
        }
    }

    public void dispose() {
        if (fileElevationTile != null) {
            fileElevationTile.dispose();
        }
    }

    public ElevationModelDescriptor getDescriptor() {
        return null;
    }

    public double getNoDataValue() {
        return noDataValue;
    }

    public Resampling getResampling() {
        return resampling;
    }

    public double getElevation(final GeoPos geoPos) throws Exception {
        try {
            if (!geoPos.isValid()) {
                return noDataValue;
            }
            // the reused PixelPos must not carry the previous position into a geocoding that leaves it unwritten
            final PixelPos pixelPos = THREAD_PIXEL_POS.get();
            pixelPos.setInvalid();
            PixelPos pix = tileGeocoding.getPixelPos(geoPos, pixelPos);
            if (!isInside(pix)) {
                // the raster may cross the antimeridian or run from 0 to 360: the geocoding does not wrap longitudes
                pixelPos.setInvalid();
                pix = tileGeocoding.getPixelPos(new GeoPos(geoPos.lat, geoPos.lon + (geoPos.lon < 0 ? 360 : -360)), pixelPos);
                if (!isInside(pix)) {
                    return noDataValue;
                }
            }

            final Resampling.Index resamplingIndex = threadIndex.get();
            resampling.computeIndex(pix.x, pix.y, RASTER_WIDTH, RASTER_HEIGHT, resamplingIndex);

            final double elevation = resampling.resample(resamplingRaster, resamplingIndex);
            if (Double.isNaN(elevation)) {
                return noDataValue;
            }
            return elevation;
        } catch (CancellationException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Problem reading DEM: " + e.getMessage(), e);
        }
    }

    private boolean isInside(final PixelPos pix) {
        return pix != null && pix.isValid() && pix.x >= 0 && pix.y >= 0 && pix.x < RASTER_WIDTH && pix.y < RASTER_HEIGHT;
    }

    public PixelPos getIndex(final GeoPos geoPos) {
        return tileGeocoding.getPixelPos(geoPos, null);
    }

    public GeoPos getGeoPos(final PixelPos pixelPos) {
        return tileGeocoding.getGeoPos(pixelPos, null);
    }

    // Per-sample hot path: no cancellation check here; FileElevationTile checks when a line has to be read.
    public double getSample(double pixelX, double pixelY) throws IOException {
        if (!Double.isFinite(pixelX) || !Double.isFinite(pixelY)) {
            return Double.NaN;
        }
        final int px = (int) Math.floor(pixelX);
        final int py = (int) Math.floor(pixelY);
        if (px < 0 || px >= RASTER_WIDTH || py < 0 || py >= RASTER_HEIGHT) {
            return Double.NaN;
        }
        final float sample = fileElevationTile.getSample(px, py);
        if (isNoData(sample)) {
            return Double.NaN;
        }
        return sample;
    }

    public int getWidth() {
        return RASTER_WIDTH;
    }

    public int getHeight() {
        return RASTER_HEIGHT;
    }

    public boolean getSamples(final int[] x, final int[] y, final double[][] samples) throws IOException {
        boolean allValid = true;
        for (int i = 0; i < y.length; i++) {
            final int py = y[i];
            if (py < 0 || py >= RASTER_HEIGHT) {
                for (int j = 0; j < x.length; j++) {
                    samples[i][j] = Double.NaN;
                }
                allValid = false;
                continue;
            }
            for (int j = 0; j < x.length; j++) {
                final int px = x[j];
                if (px < 0 || px >= RASTER_WIDTH) {
                    samples[i][j] = Double.NaN;
                    allValid = false;
                    continue;
                }
                final float sample = fileElevationTile.getSample(px, py);
                if (isNoData(sample)) {
                    samples[i][j] = Double.NaN;
                    allValid = false;
                } else {
                    samples[i][j] = sample;
                }
            }
        }
        return allValid;
    }

    private boolean isNoData(final float sample) {
        return Float.isNaN(sample)
                || sample == noDataValue   // also -0.0 for 0.0
                || Double.doubleToLongBits(sample) == noDataBits
                || Float.floatToIntBits(sample) == noDataFloatBits;
    }

    public void applyEarthGravitionalModel(boolean flag) {
        fileElevationTile.applyEarthGravitionalModel(flag);
    }

    public double getTileWidthInDegrees() {
        // Measure UL->mid and mid->UR separately: a single UL-UR difference cannot tell a global (~360 deg)
        // raster from a narrow one crossing the antimeridian, while each half is always shorter than 180 deg.
        final int last = Math.max(0, RASTER_WIDTH - 1);
        final GeoPos gpUL = getGeoPos(new PixelPos(0, 0));
        final GeoPos gpMid = getGeoPos(new PixelPos(last * 0.5, 0));
        final GeoPos gpUR = getGeoPos(new PixelPos(last, 0));
        return lonSpan(gpUL.lon, gpMid.lon, gpUR.lon);
    }

    static double lonSpan(final double ulLon, final double midLon, final double urLon) {
        return lonDistance(ulLon, midLon) + lonDistance(midLon, urLon);
    }

    private static double lonDistance(final double fromLon, final double toLon) {
        double d = Math.abs(toLon - fromLon) % 360.0;
        if (d > 180.0) {
            d = 360.0 - d;
        }
        return d;
    }

    public double getTileHeightInDegrees() {
        final GeoPos gpUL = getGeoPos(new PixelPos(0, 0));
        final GeoPos gpLL = getGeoPos(new PixelPos(0, Math.max(0, RASTER_HEIGHT - 1)));
        return Math.abs(gpUL.lat - gpLL.lat);
    }

    public double getPixelHeightInDegrees() {
        return RASTER_HEIGHT > 1 ? getTileHeightInDegrees() / (RASTER_HEIGHT - 1) : 0.0;
    }

    public double getPixelWidthInDegrees() {
        return RASTER_WIDTH > 1 ? getTileWidthInDegrees() / (RASTER_WIDTH - 1) : 0.0;
    }

    public double getPixelHeightInMeters() {
        return getPixelHeightInDegrees() * Constants.DTOR * Constants.semiMinorAxis;
    }

    /**
     * The pixel spacing in degrees converted to metres along a meridian (no cos(lat) factor). Callers such as
     * Terrain Flattening use the degree spacing for both axes and size their oversampling on this value, so it
     * must stay the north-south distance.
     */
    public double getPixelWidthInMeters() {
        return getPixelWidthInDegrees() * Constants.DTOR * Constants.semiMinorAxis;
    }
}
