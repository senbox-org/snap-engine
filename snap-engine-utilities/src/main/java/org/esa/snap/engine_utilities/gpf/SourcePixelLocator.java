/*
 * Copyright (C) 2021 SkyWatch. https://www.skywatch.com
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

import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.OperatorException;

/**
 * Finds the pixel of a source product at a geo-position of a target scene, whichever way the two count the
 * longitudes at the antimeridian: a scene across it runs on beyond 180 degrees (see
 * {@link OperatorUtils#computeImageGeoBoundary(Product[], OperatorUtils.SceneProperties)}), most geocodings only know
 * -180..180, and a geographic grid may itself start west of -180 or end east of 180 degrees.
 * <p>
 * Not thread-safe: use one instance per tile.
 */
public class SourcePixelLocator {

    private final GeoCoding geoCoding;
    private final int width;
    private final int height;
    private final boolean beyond180;
    private final GeoPos turned = new GeoPos();

    /**
     * @throws OperatorException if the product has no geocoding that can compute pixel positions
     */
    public SourcePixelLocator(final Product product) {
        geoCoding = product.getSceneGeoCoding();
        if (geoCoding == null || !geoCoding.canGetPixelPos()) {
            throw new OperatorException("The geocoding of product " + product.getName()
                    + " is missing or cannot compute pixel positions");
        }
        width = product.getSceneRasterWidth();
        height = product.getSceneRasterHeight();
        beyond180 = isBeyond180(0, 0) || isBeyond180(width, 0) || isBeyond180(0, height) || isBeyond180(width, height);
    }

    private boolean isBeyond180(final double x, final double y) {
        final GeoPos geoPos = geoCoding.getGeoPos(new PixelPos(x, y), null);
        return Math.abs(geoPos.lon) > 180;      // false for NaN
    }

    /**
     * @param geoPos   the position; not changed
     * @param pixelPos receives the pixel position
     * @return true if it is inside the product
     */
    public boolean getPixelPos(final GeoPos geoPos, final PixelPos pixelPos) {
        pixelPos.setInvalid();      // some geocodings leave it as it is when they fail
        geoCoding.getPixelPos(geoPos, pixelPos);
        if (isInside(pixelPos)) {
            return true;
        }
        // a second (slow) inversion only where the conventions can differ
        if (beyond180 || Math.abs(geoPos.lon) > 180) {
            turned.setLocation(geoPos.lat, geoPos.lon > 0 ? geoPos.lon - 360 : geoPos.lon + 360);
            pixelPos.setInvalid();
            geoCoding.getPixelPos(turned, pixelPos);
            return isInside(pixelPos);
        }
        return false;
    }

    private boolean isInside(final PixelPos pixelPos) {
        return pixelPos.x >= 0 && pixelPos.x < width && pixelPos.y >= 0 && pixelPos.y < height;
    }
}
