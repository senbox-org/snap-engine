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
package org.esa.snap.dem.dataio.cdem;

import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.dataop.dem.BaseElevationTile;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.dem.dataio.EarthGravitationalModel96;

import java.io.IOException;

public final class CDEMElevationTile extends BaseElevationTile implements Resampling.Raster {

    public CDEMElevationTile(final CDEMElevationModel dem, final Product product) throws IOException {
        super(dem, product);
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

    public int getWidth() {
        final Product p = product;
        return p != null ? p.getSceneRasterWidth() : 0;
    }

    public int getHeight() {
        final Product p = product;
        return p != null ? p.getSceneRasterHeight() : 0;
    }

    public GeoCoding getTileGeocoding() {
        final Product p = product;
        return p != null ? p.getSceneGeoCoding() : null;
    }

    public boolean getSamples(final int[] x, final int[] y, final double[][] samples) throws Exception {
        boolean allValid = true;
        for (int i = 0; i < y.length; i++) {
            for (int j = 0; j < x.length; j++) {
                samples[i][j] = getSample(x[j], y[i]);   // row i, column j
                if (Double.isNaN(samples[i][j]) || noDataValue == samples[i][j]) {
                    samples[i][j] = Double.NaN;
                    allValid = false;
                }
            }
        }
        return allValid;
    }
}
