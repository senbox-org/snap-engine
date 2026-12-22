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
import org.esa.snap.core.dataio.geocoding.forward.interpolation.AntiMeridianInterpolator;
import org.esa.snap.core.dataio.geocoding.forward.interpolation.InterpolationContext;
import org.esa.snap.core.dataio.geocoding.forward.interpolation.Interpolator;
import org.esa.snap.core.dataio.geocoding.forward.interpolation.NaNAntiMeridianInterpolator;
import org.esa.snap.core.dataio.geocoding.forward.interpolation.NaNInterpolator;
import org.esa.snap.core.dataio.geocoding.forward.interpolation.StandardInterpolator;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;

public class PixelInterpolatingForward implements ForwardCoding {

    public static final String KEY = "FWD_PIXEL_INTERPOLATING";

    private int sceneWidth;
    private int sceneHeight;
    private double[] longitudes;
    private double[] latitudes;
    private Interpolator lonInterpolator;
    private Interpolator latInterpolator;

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

        geoPos.lon = lonInterpolator.interpolate(wx, wy, lonContext);
        geoPos.lat = latInterpolator.interpolate(wx, wy, latContext);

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

        if (containsInvalidGeoPosAtBorder) {
            lonInterpolator = containsAntiMeridian ? new NaNAntiMeridianInterpolator() : new NaNInterpolator();
            latInterpolator = new NaNInterpolator();
        } else if (containsAntiMeridian) {
            lonInterpolator = new AntiMeridianInterpolator();
            latInterpolator = new StandardInterpolator();
        } else {
            lonInterpolator = new StandardInterpolator();
            latInterpolator = new StandardInterpolator();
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
        latInterpolator = null;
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
        clone.latInterpolator = latInterpolator;

        return clone;
    }

    private InterpolationContext getInterpolationContext(double[] data, int x0, int y0) {
        return new InterpolationContext(data[(y0 * sceneWidth) + x0], data[(y0 * sceneWidth) + x0 + 1], data[((y0 + 1) * sceneWidth) + x0], data[((y0 + 1) * sceneWidth) + x0 + 1]);
    }

    public static class Plugin implements ForwardPlugin {
        @Override
        public ForwardCoding create() {
            return new PixelInterpolatingForward();
        }
    }
}
