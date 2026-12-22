/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package org.esa.snap.landcover;

import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.geotools.referencing.crs.DefaultGeographicCRS;

import java.io.File;

/** small georeferenced files and products for offline tests */
public final class LandCoverTestFiles {

    private LandCoverTestFiles() {
    }

    /** a size x size product, 0.01 degree pixels, upper left corner at (lat, lon), without bands */
    public static Product createProduct(final int size, final double lat, final double lon) throws Exception {
        final Product product = new Product("p", "test", size, size);
        product.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, size, size, lon, lat, 0.01, 0.01, 0.0, 0.0));
        return product;
    }

    /** writes a GeoTIFF whose pixels repeat the values; noData may be null */
    public static File writeTiff(final File file, final int size, final double lat, final double lon,
                                 final int dataType, final Double noData, final double... values) throws Exception {
        final Product product = createProduct(size, lat, lon);
        final Band band = product.addBand("classes", dataType);
        final ProductData data = ProductData.createInstance(dataType, size * size);
        for (int i = 0; i < size * size; i++) {
            data.setElemDoubleAt(i, values[i % values.length]);
        }
        band.setData(data);
        if (noData != null) {
            band.setNoDataValue(noData);
            band.setNoDataValueUsed(true);
        }
        ProductIO.writeProduct(product, file, "GeoTIFF", false, ProgressMonitor.NULL);
        product.dispose();
        return file;
    }
}
