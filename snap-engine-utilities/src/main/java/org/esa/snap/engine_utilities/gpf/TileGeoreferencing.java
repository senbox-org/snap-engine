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

import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.TiePointGeoCoding;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.util.SystemUtils;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Handle getting the georefereing for the tile
 */
public final class TileGeoreferencing {

    /**
     * When true (default), pixel geo-positions of map-projected (non-geographic) {@link CrsGeoCoding}s are
     * computed by verified biquadratic interpolation of the exact transform instead of an inverse projection
     * per pixel. See {@link CrsTileGeoPosInterpolator}.
     */
    static final boolean INTERPOLATE_CRS = Boolean.parseBoolean(
            System.getProperty("snap.engine.tileGeoreferencing.interpolate", "true"));

    private static final AtomicBoolean interpolationFailureLogged = new AtomicBoolean();

    private final GeoCoding geocoding;
    private final int width, height, size;
    private final int x1, y1;

    private boolean isCached;
    private double[] latPixels = null;
    private double[] lonPixels = null;
    private final boolean isCrossingMeridian;

    public TileGeoreferencing(final Product product, final int x1, final int y1, final int w, final int h) {
        this(product.getSceneGeoCoding(), x1, y1, w, h);
    }

    public TileGeoreferencing(final GeoCoding geocoding, final int x1, final int y1, final int w, final int h) {
        this.geocoding = geocoding;
        isCrossingMeridian = geocoding.isCrossingMeridianAt180();

        this.x1 = x1;
        this.y1 = y1;
        width = w;
        height = h;
        size = w * h;

        try {
            if (geocoding instanceof CrsGeoCoding) {
                latPixels = new double[size];
                lonPixels = new double[size];
                computeCrsPixels((CrsGeoCoding) geocoding, x1, y1, w, h, latPixels, lonPixels);
                isCached = true;
            } else if(geocoding instanceof TiePointGeoCoding) {
                TiePointGeoCoding tiePointGeoCoding = (TiePointGeoCoding) geocoding;
                final TiePointGrid latTPG = tiePointGeoCoding.getLatGrid();
                final TiePointGrid lonTPG = tiePointGeoCoding.getLonGrid();
                if (latTPG != null && lonTPG != null) {
                    latPixels = new double[size];
                    latTPG.getPixels(x1, y1, w, h, latPixels, ProgressMonitor.NULL);
                    lonPixels = new double[size];
                    lonTPG.getPixels(x1, y1, w, h, lonPixels, ProgressMonitor.NULL);
                    isCached = true;
                }
            }
        } catch (Exception e) {
            SystemUtils.LOG.severe("TileGeoreferencing: cannot cache geo-positions of tile (" + x1 + "," + y1 + ","
                                           + w + "," + h + "), using the geocoding per pixel: " + e.getMessage());
            isCached = false;
        }
    }

    static void computeCrsPixels(final CrsGeoCoding geocoding, final int x1, final int y1, final int w, final int h,
                                 final double[] latPixels, final double[] lonPixels) {
        if (INTERPOLATE_CRS && CrsTileGeoPosInterpolator.isApplicable(geocoding, w, h)) {
            try {
                CrsTileGeoPosInterpolator.computePixels(geocoding, x1, y1, w, h, latPixels, lonPixels);
                return;
            } catch (RuntimeException e) {
                if (interpolationFailureLogged.compareAndSet(false, true)) {
                    SystemUtils.LOG.warning("TileGeoreferencing interpolation failed, using the exact transform"
                                                    + " (reported once): " + e);
                } else {
                    SystemUtils.LOG.fine("TileGeoreferencing interpolation failed, using exact transform: " + e.getMessage());
                }
            }
        }
        geocoding.getPixels(x1, y1, w, h, latPixels, lonPixels);
    }

    public boolean isCached() {
        return isCached;
    }

    /**
     * Geo-position of the centre of pixel (x, y), in image coordinates. Pixels outside the tile are computed with the
     * geocoding.
     */
    public void getGeoPos(final int x, final int y, final GeoPos geo) {

        if (isCached) {
            final int xx = x - x1;
            final int yy = y - y1;
            if (xx >= 0 && yy >= 0 && xx < width && yy < height) {
                final int pos = yy * width + xx;
                geo.setLocation(latPixels[pos], lonPixels[pos]);
                return;
            }
        }
        geocoding.getGeoPos(new PixelPos(x + 0.5, y + 0.5), geo);
    }

    /**
     * Same as {@link #getGeoPos(int, int, GeoPos)} for the pixel holding {@code pix}: the position is taken as a pixel
     * index (floor of x and y) and the geo-position of that pixel's centre is returned, inside and outside the tile.
     */
    public void getGeoPos(final PixelPos pix, final GeoPos geo) {
        getGeoPos((int) Math.floor(pix.getX()), (int) Math.floor(pix.getY()), geo);
    }

    /**
     * Pixel position of a geo-position. For geocodings crossing the 180th meridian a negative longitude is shifted
     * by 360 degrees first; the caller's GeoPos is not modified.
     */
    public void getPixelPos(final GeoPos geo, final PixelPos pix) {
        if (isCrossingMeridian && geo.lon < 0) {
            geocoding.getPixelPos(new GeoPos(geo.lat, geo.lon + 360), pix);
        } else {
            geocoding.getPixelPos(geo, pix);
        }
    }
}
