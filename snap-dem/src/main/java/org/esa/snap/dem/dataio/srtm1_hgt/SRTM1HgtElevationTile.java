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
package org.esa.snap.dem.dataio.srtm1_hgt;

import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.dataop.dem.BaseElevationTile;
import org.esa.snap.dem.dataio.EarthGravitationalModel96;

import java.io.IOException;

public final class SRTM1HgtElevationTile extends BaseElevationTile {

    public SRTM1HgtElevationTile(final SRTM1HgtElevationModel dem, final Product product) throws IOException {
        super(dem, product);
    }

    /** Voids become the DEM's no-data value, or they would get the geoid added and be blended into their neighbours. */
    @Override
    protected void prepareLine(final float[] line) {
        for (int i = 0; i < line.length; i++) {
            if (line[i] == SRTMHGTReader.HGT_VOID_VALUE) {
                line[i] = noDataValue;
            }
        }
    }

    protected void addGravitationalModel(final int index, final float[] line) throws Exception {
        final Product p = product;
        if (p == null) {
            return;
        }
        final GeoCoding gc = p.getSceneGeoCoding();
        if (gc == null) {
            return;
        }
        final EarthGravitationalModel96 egm = EarthGravitationalModel96.instance();
        final GeoPos geoPos = new GeoPos();
        final PixelPos pixelPos = new PixelPos();
        final double yCenter = index + 0.5;
        for (int i = 0; i < line.length; i++) {
            final float h = line[i];
            if (!Float.isNaN(h) && h != noDataValue) {
                pixelPos.setLocation(i + 0.5, yCenter);
                gc.getGeoPos(pixelPos, geoPos);
                if (geoPos.isValid()) {
                    line[i] = h + egm.getEGM(geoPos.lat, geoPos.lon);
                }
            }
        }
    }
}
