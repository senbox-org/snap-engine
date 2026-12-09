package org.esa.snap.engine_utilities.eo;

import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.engine_utilities.datamodel.PosVector;
import org.esa.snap.engine_utilities.gpf.TileGeoreferencing;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class LocalGeometryTest {

    /**
     * SARSimulationOp builds its TileGeoreferencing without a one-pixel margin; the right neighbour of the last column
     * used to be the first pixel of the next row.
     */
    @Test
    public void testNeighboursOfTheLastTileColumn() {
        final Product product = TestUtils.createProduct("type", 40, 30);
        final GeoCoding gc = product.getSceneGeoCoding();
        final int x0 = 10, y0 = 5, w = 8, h = 6;
        final TileGeoreferencing tile = new TileGeoreferencing(product, x0, y0, w, h);
        final int x = x0 + w - 1, y = y0 + 2;
        final LocalGeometry g = new LocalGeometry(x, y, tile, new PosVector(), new PosVector());

        final GeoPos right = gc.getGeoPos(new PixelPos(x + 1.5, y + 0.5), null);
        assertEquals(right.lat, g.rightPointLat, 1e-9);
        assertEquals(right.lon, g.rightPointLon, 1e-9);
        final GeoPos down = gc.getGeoPos(new PixelPos(x + 0.5, y + 1.5), null);
        assertEquals(down.lat, g.downPointLat, 1e-9);
        assertEquals(down.lon, g.downPointLon, 1e-9);
    }
}
