/*
 *
 * Copyright (C) 2020 Brockmann Consult GmbH (info@brockmann-consult.de)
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
 *
 */

package org.esa.snap.core.dataio.geocoding.forward;

import org.esa.snap.core.dataio.geocoding.ForwardCoding;
import org.esa.snap.core.dataio.geocoding.GeoRaster;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.util.math.MathUtils;

public class PixelInterpolatingForward implements ForwardCoding {

    public static final String KEY = "FWD_PIXEL_INTERPOLATING";
    private static final double ANTIMERIDIAN_OFFSET = 360.0;
    private static final double ANTIMERIDIAN_THRESHOLD = 180.0;

    private int sceneWidth;
    private int sceneHeight;
    private double[] longitudes;
    private double[] latitudes;
    private LonInterpolator lonInterpolator;
    private NaNInterpolator nanInterpolator;

    @Override
    public GeoPos getGeoPos(PixelPos pixelPos, GeoPos geoPos) {
        if (geoPos == null) {
            geoPos = new GeoPos();
        }
        geoPos.setInvalid();
        if (!pixelPos.isValid()) {
            return geoPos;
        }

        double x = pixelPos.getX();
        double y = pixelPos.getY();
        if (x < 0 || x > sceneWidth || y < 0 || y > sceneHeight) {
            return geoPos;
        }

        int x0 = (int) Math.floor(x);
        if (x0 == sceneWidth) {
            x0 -= 1;
            x -= 1;
        }
        int y0 = (int) Math.floor(y);
        if (y == sceneHeight) {
            y0 -= 1;
            y -= 1;
        }

        double delta = x - x0;
        if (x0 > 0 && delta < 0.5 || x0 == sceneWidth - 1) {
            x0 -= 1;
        }

        delta = y - y0;
        if (y0 > 0 && delta < 0.5 || y0 == sceneHeight - 1) {
            y0 -= 1;
        }

        final double wx = x - (x0 + 0.5);
        final double wy = y - (y0 + 0.5);
        final InterpolationContext lonContext = getInterpolationContext(longitudes, x0, y0);
        final InterpolationContext latContext = getInterpolationContext(latitudes, x0, y0);

        if (nanInterpolator != null && nanInterpolator.containsNaN(lonContext, latContext)) {
            nanInterpolator.interpolate(wx, wy, lonContext, latContext, geoPos);
            return geoPos;
        }

        final double lon = lonInterpolator.interpolate(wx, wy, lonContext);
        final double lat = MathUtils.interpolate2D(wx, wy, latContext.d00, latContext.d10, latContext.d01, latContext.d11);

        geoPos.lon = lon;
        geoPos.lat = lat;

        return geoPos;
    }

    @Override
    public void initialize(GeoRaster geoRaster, boolean containsAntiMeridian, PixelPos[] poleLocations) {
        initialize(geoRaster, containsAntiMeridian, false, poleLocations);
    }

    @Override
    public void initialize(GeoRaster geoRaster, boolean containsAntiMeridian, boolean containsInvalidGeoPosAtBorder, PixelPos[] poleLocations) {
        sceneWidth = geoRaster.getSceneWidth();
        sceneHeight = geoRaster.getSceneHeight();
        longitudes = geoRaster.getLongitudes();
        latitudes = geoRaster.getLatitudes();

        if (containsAntiMeridian) {
            lonInterpolator = new AntiMeridianLonInterpolator();
        } else {
            lonInterpolator = new StandardLonInterpolator();
        }
        if (containsInvalidGeoPosAtBorder) {
            nanInterpolator = containsAntiMeridian ? new NaNAntiMeridianInterpolator() : new NaNInterpolator();
        } else {
            nanInterpolator = null;
        }
    }

    @Override
    public String getKey() {
        return KEY;
    }

    @Override
    public void dispose() {
        longitudes = null;
        latitudes = null;
        lonInterpolator = null;
        nanInterpolator = null;
    }

    @SuppressWarnings("MethodDoesntCallSuperMethod")
    @Override
    public ForwardCoding clone() {
        final PixelInterpolatingForward clone = new PixelInterpolatingForward();

        clone.longitudes = longitudes;
        clone.latitudes = latitudes;
        clone.sceneWidth = sceneWidth;
        clone.sceneHeight = sceneHeight;

        clone.lonInterpolator = lonInterpolator;
        clone.nanInterpolator = nanInterpolator;

        return clone;
    }

    private InterpolationContext getInterpolationContext(double[] data, int x0, int y0) {
        final InterpolationContext context = new InterpolationContext();

        context.d00 = data[(y0 * sceneWidth) + x0];
        context.d10 = data[(y0 * sceneWidth) + x0 + 1];
        context.d01 = data[((y0 + 1) * sceneWidth) + x0];
        context.d11 = data[((y0 + 1) * sceneWidth) + x0 + 1];

        return context;
    }

    static public class InterpolationContext {
        double d00;
        double d10;
        double d01;
        double d11;
    }

    private static double interpolateWithWeights(double w00, double w10, double w01, double w11, double d00, double d10, double d01, double d11, double weightSum) {
        return (w00 * d00 + w10 * d10 + w01 * d01 + w11 * d11) / weightSum;
    }

    private static boolean crossesAntiMeridian(double first, double second) {
        return Math.abs(first - second) > ANTIMERIDIAN_THRESHOLD;
    }

    private static boolean crossesAntiMeridian(boolean useFirst, double first, boolean useSecond, double second) {
        return useFirst && useSecond && crossesAntiMeridian(first, second);
    }

    private static double unwrapAntiMeridianLongitude(double longitude, boolean containsAntiMeridian) {
        return containsAntiMeridian && longitude < 0.0 ? longitude + ANTIMERIDIAN_OFFSET : longitude;
    }

    private static double normalizeAntiMeridianLongitude(double longitude) {
        return longitude > ANTIMERIDIAN_THRESHOLD ? longitude - ANTIMERIDIAN_OFFSET : longitude;
    }

    interface LonInterpolator {
        double interpolate(double wx, double wy, InterpolationContext context);
    }

    static class StandardLonInterpolator implements LonInterpolator {

        @Override
        public double interpolate(double wx, double wy, InterpolationContext context) {
            return MathUtils.interpolate2D(wx, wy, context.d00, context.d10, context.d01, context.d11);
        }
    }

    static class AntiMeridianLonInterpolator implements LonInterpolator {

        @Override
        public double interpolate(double wx, double wy, InterpolationContext context) {
            final boolean containsAntiMeridian = containsAntiMeridian(context);
            final double lon = MathUtils.interpolate2D(wx, wy,
                                            unwrapAntiMeridianLongitude(context.d00, containsAntiMeridian),
                                            unwrapAntiMeridianLongitude(context.d10, containsAntiMeridian),
                                            unwrapAntiMeridianLongitude(context.d01, containsAntiMeridian),
                                            unwrapAntiMeridianLongitude(context.d11, containsAntiMeridian));
            return normalizeAntiMeridianLongitude(lon);
        }

        private static boolean containsAntiMeridian(InterpolationContext context) {
            return crossesAntiMeridian(context.d10, context.d00)
                    || crossesAntiMeridian(context.d11, context.d01)
                    || crossesAntiMeridian(context.d11, context.d10)
                    || crossesAntiMeridian(context.d01, context.d00);
        }
    }

    static class NaNInterpolator {

        boolean containsNaN(InterpolationContext lonContext, InterpolationContext latContext) {
            return Double.isNaN(lonContext.d00) || Double.isNaN(lonContext.d10) ||
                    Double.isNaN(lonContext.d01) || Double.isNaN(lonContext.d11) ||
                    Double.isNaN(latContext.d00) || Double.isNaN(latContext.d10) ||
                    Double.isNaN(latContext.d01) || Double.isNaN(latContext.d11);
        }

        void interpolate(double wx, double wy, InterpolationContext lonContext, InterpolationContext latContext, GeoPos geoPos) {
            final double w00 = (1.0 - wx) * (1.0 - wy);
            final double w10 = wx * (1.0 - wy);
            final double w01 = (1.0 - wx) * wy;
            final double w11 = wx * wy;

            final boolean valid00 = isValid(lonContext.d00, latContext.d00);
            final boolean valid10 = isValid(lonContext.d10, latContext.d10);
            final boolean valid01 = isValid(lonContext.d01, latContext.d01);
            final boolean valid11 = isValid(lonContext.d11, latContext.d11);

            final boolean hasInvalidSupportWithNonZeroWeight = (w00 != 0.0 && !valid00) || (w10 != 0.0 && !valid10) || (w01 != 0.0 && !valid01) || (w11 != 0.0 && !valid11);
            final int validSupportCount = (valid00 ? 1 : 0) + (valid10 ? 1 : 0) + (valid01 ? 1 : 0) + (valid11 ? 1 : 0);

            if (hasInvalidSupportWithNonZeroWeight && validSupportCount < 3) {
                return;
            }

            final boolean use00 = w00 != 0.0 && valid00;
            final boolean use10 = w10 != 0.0 && valid10;
            final boolean use01 = w01 != 0.0 && valid01;
            final boolean use11 = w11 != 0.0 && valid11;

            final double weightSum = (use00 ? w00 : 0.0) + (use10 ? w10 : 0.0) + (use01 ? w01 : 0.0) + (use11 ? w11 : 0.0);
            if (weightSum == 0.0) {
                return;
            }

            final double lon = interpolateLongitude(lonContext, w00, w10, w01, w11, use00, use10, use01, use11, weightSum);
            final double lat = interpolateWithWeights(w00, w10, w01, w11, use00 ? latContext.d00 : 0.0, use10 ? latContext.d10 : 0.0, use01 ? latContext.d01 : 0.0, use11 ? latContext.d11 : 0.0, weightSum);

            geoPos.lon = lon;
            geoPos.lat = lat;
        }

        protected double interpolateLongitude(InterpolationContext context, double w00, double w10, double w01, double w11, boolean use00, boolean use10, boolean use01, boolean use11, double weightSum) {
            return interpolateWithWeights(w00, w10, w01, w11, use00 ? context.d00 : 0.0, use10 ? context.d10 : 0.0, use01 ? context.d01 : 0.0, use11 ? context.d11 : 0.0, weightSum);
        }

        protected static boolean isValid(double lon, double lat) {
            return !Double.isNaN(lon) && !Double.isNaN(lat);
        }
    }

    static class NaNAntiMeridianInterpolator extends NaNInterpolator {

        @Override
        protected double interpolateLongitude(InterpolationContext context, double w00, double w10, double w01, double w11, boolean use00, boolean use10, boolean use01, boolean use11, double weightSum) {
            final boolean containsAntiMeridian = containsAntiMeridian(context, use00, use10, use01, use11);
            final double lon = interpolateWithWeights(w00, w10, w01, w11,
                                               use00 ? unwrapAntiMeridianLongitude(context.d00, containsAntiMeridian) : 0.0,
                                               use10 ? unwrapAntiMeridianLongitude(context.d10, containsAntiMeridian) : 0.0,
                                               use01 ? unwrapAntiMeridianLongitude(context.d01, containsAntiMeridian) : 0.0,
                                               use11 ? unwrapAntiMeridianLongitude(context.d11, containsAntiMeridian) : 0.0,
                                               weightSum);
            return containsAntiMeridian ? normalizeAntiMeridianLongitude(lon) : lon;
        }

        private static boolean containsAntiMeridian(InterpolationContext context, boolean use00, boolean use10, boolean use01, boolean use11) {
            return crossesAntiMeridian(use00, context.d00, use10, context.d10)
                    || crossesAntiMeridian(use00, context.d00, use01, context.d01)
                    || crossesAntiMeridian(use00, context.d00, use11, context.d11)
                    || crossesAntiMeridian(use10, context.d10, use01, context.d01)
                    || crossesAntiMeridian(use10, context.d10, use11, context.d11)
                    || crossesAntiMeridian(use01, context.d01, use11, context.d11);
        }
    }

    public static class Plugin implements ForwardPlugin {
        @Override
        public ForwardCoding create() {
            return new PixelInterpolatingForward();
        }
    }
}
