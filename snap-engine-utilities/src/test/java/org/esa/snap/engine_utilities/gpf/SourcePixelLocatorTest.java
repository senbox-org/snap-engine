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

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.TiePointGeoCoding;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.gpf.OperatorException;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.junit.Test;

import java.lang.reflect.Proxy;

import static org.junit.Assert.*;

public class SourcePixelLocatorTest {

    /** 1 x 1 degree, 100 x 100 pixels, north edge at 10 degrees */
    private static Product geographic(final double west) throws Exception {
        final Product product = new Product("p", "t", 100, 100);
        product.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, 100, 100, west, 10, 0.01, 0.01));
        return product;
    }

    private static void assertPixel(final double west, final double lon, final double expectedX) throws Exception {
        final PixelPos pixelPos = new PixelPos();
        assertTrue(west + " " + lon, new SourcePixelLocator(geographic(west)).getPixelPos(new GeoPos(9.5, lon), pixelPos));
        assertEquals(expectedX, pixelPos.x, 1e-6);
        assertEquals(50.5, pixelPos.y, 1e-6);
    }

    @Test
    @STTM("SNAP-4407")
    public void testLongitudeConventions() throws Exception {
        assertPixel(10, 10.25, 25.5);
        assertPixel(-179.5, 180.75, 25.5);        // the scene runs beyond 180
        assertPixel(-180.5, 179.75, 25.5);        // the source starts west of -180
        assertPixel(179.5, -179.75, 75.5);        // the source ends east of 180
    }

    @Test
    @STTM("SNAP-4407")
    public void testPositionOutside() throws Exception {
        final PixelPos pixelPos = new PixelPos(5, 5);
        assertFalse(new SourcePixelLocator(geographic(10)).getPixelPos(new GeoPos(9.5, 12), pixelPos));
        assertFalse(new SourcePixelLocator(geographic(10)).getPixelPos(new GeoPos(9.5, 190.5), pixelPos));
    }

    @Test
    @STTM("SNAP-4407")
    public void testGeoCodingWithoutInverseIsAnError() {
        final float[] lats = new float[16];
        final float[] lons = new float[16];
        for (int i = 0; i < 16; i++) {
            lats[i] = 10 - 0.1f * (i / 4);
            lons[i] = 30 + 0.1f * (i % 4);
        }
        lats[5] = Float.NaN;    // a damaged tie point: no approximation
        final Product product = new Product("damaged", "t", 31, 31);
        final TiePointGrid lat = new TiePointGrid("latitude", 4, 4, 0, 0, 10, 10, lats);
        final TiePointGrid lon = new TiePointGrid("longitude", 4, 4, 0, 0, 10, 10, lons);
        product.addTiePointGrid(lat);
        product.addTiePointGrid(lon);
        product.setSceneGeoCoding(new TiePointGeoCoding(lat, lon));
        for (Product p : new Product[]{product, new Product("none", "t", 10, 10)}) {
            try {
                new SourcePixelLocator(p);
                fail("every target pixel would be taken for a source pixel");
            } catch (OperatorException e) {
                assertTrue(e.getMessage(), e.getMessage().contains(p.getName()));
            }
        }
    }

    @Test
    @STTM("SNAP-4407")
    public void testPixelPosLeftUntouchedByTheGeoCodingIsNotAMatch() {
        // some geocodings return without setting the pixel position when they fail
        final GeoCoding failing = (GeoCoding) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{GeoCoding.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "canGetPixelPos":
                        case "canGetGeoPos":
                            return true;
                        case "getGeoPos":
                            return new GeoPos(0, 190);
                        case "equals":
                            return proxy == args[0];
                        case "hashCode":
                            return 1;
                        default:
                            return null;
                    }
                });
        final Product product = new Product("failing", "t", 10, 10) {
            @Override
            public GeoCoding getSceneGeoCoding() {
                return failing;
            }
        };
        assertFalse(new SourcePixelLocator(product).getPixelPos(new GeoPos(0, 0), new PixelPos(5, 5)));
    }
}
