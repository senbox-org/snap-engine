package org.esa.snap.raster.gpf.masks;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.dem.ElevationModel;
import org.esa.snap.core.dataop.dem.ElevationModelDescriptor;
import org.esa.snap.core.gpf.GPF;
import org.esa.snap.core.util.DummyProductBuilder;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * @author Marco Peters
 */
public class CreateLandMaskOpTest {

    @Test
    public void testWithPixelGeoCodingProduct() throws Exception {
        final Product source = new DummyProductBuilder()
                .size(DummyProductBuilder.Size.SMALL)
                .gc(DummyProductBuilder.GC.PER_PIXEL)
                .gp(DummyProductBuilder.GP.NULL_MERIDIAN)
                .sizeOcc(DummyProductBuilder.SizeOcc.SINGLE)
                .gcOcc(DummyProductBuilder.GCOcc.UNIQUE)
                .create();

        Map<String, Object> params = new HashMap<>();
        Product target = GPF.createProduct("Land-Sea-Mask", params, source);
        assertNotNull(target);
        List<String> bandNames = Arrays.asList(target.getBandNames());
        assertTrue(bandNames.containsAll(Arrays.asList("band_a", "band_b", "band_c", "latitude", "longitude")));
        assertNotNull(target.getSceneGeoCoding());
    }

    /** The mask was shifted by a pixel to the right and down: the border of the DEM array was not skipped. */
    @Test
    @STTM("SNAP-4411")
    public void testMaskLiesOnTheCoastOfTheDem() throws Exception {
        verifyCoast(true, 0);
        verifyCoast(false, 0);
    }

    /** It grew to the left and up only, and not across the borders of the tiles. */
    @Test
    @STTM("SNAP-4411")
    public void testShorelineIsExtendedToAllSidesAndAcrossTiles() throws Exception {
        for (int extension : new int[]{1, 2, 6}) {   // the tiles have 4 pixels
            verifyCoast(true, extension);
            verifyCoast(false, extension);
        }
    }

    private static boolean isMasked(final int x, final int y, final boolean maskLand, final int extension, final int size) {
        for (int yy = Math.max(0, y - extension); yy <= Math.min(size - 1, y + extension); yy++) {
            for (int xx = Math.max(0, x - extension); xx <= Math.min(size - 1, x + extension); xx++) {
                if (isLand(xx, yy) == maskLand) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isLand(final int x, final int y) {
        return x >= 8 && x <= 10 && y >= 7 && y <= 9 || x >= 17 && y >= 16;   // an island and a coast
    }

    private static void verifyCoast(final boolean maskLand, final int extension) throws Exception {
        final int size = 22;
        final Product source = new Product("p", "t", size, size);
        source.setPreferredTileSize(4, 4);   // the shift was one per tile
        source.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, size, size, 10.0, 50.0, 0.1, 0.1, 0.0, 0.0));
        final float[] values = new float[size * size];
        Arrays.fill(values, 7f);
        final Band band = source.addBand("b", ProductData.TYPE_FLOAT32);
        band.setData(ProductData.createInstance(values));
        band.setNoDataValue(-1);
        band.setNoDataValueUsed(true);

        final float demNoData = -32768f;
        final ElevationModelDescriptor descriptor = (ElevationModelDescriptor) Proxy.newProxyInstance(
                CreateLandMaskOpTest.class.getClassLoader(), new Class[]{ElevationModelDescriptor.class},
                (proxy, method, args) -> method.getName().equals("getNoDataValue") ? demNoData : null);
        final ElevationModel dem = (ElevationModel) Proxy.newProxyInstance(
                CreateLandMaskOpTest.class.getClassLoader(), new Class[]{ElevationModel.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getDescriptor")) {
                        return descriptor;
                    }
                    if (method.getName().equals("getElevation")) {
                        final GeoPos pos = (GeoPos) args[0];
                        // + 0.25: the same pixel for its corner and its centre
                        final int x = (int) Math.floor((pos.lon - 10.0) / 0.1 + 0.25);
                        final int y = (int) Math.floor((50.0 - pos.lat) / 0.1 + 0.25);
                        return isLand(x, y) ? 100.0 : (double) demNoData;
                    }
                    return null;
                });

        final CreateLandMaskOp op = new CreateLandMaskOp();
        op.dem = dem;
        op.setSourceProduct(source);
        op.setParameter("landMask", maskLand);
        op.setParameter("shorelineExtension", extension);
        final float[] masked = op.getTargetProduct().getBand("b")
                .readPixels(0, 0, size, size, new float[size * size], ProgressMonitor.NULL);
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                assertEquals("land masked: " + maskLand + ", extension " + extension + ", pixel " + x + "," + y,
                             isMasked(x, y, maskLand, extension, size) ? -1f : 7f, masked[y * size + x], 0f);
            }
        }
        op.dispose();
        source.dispose();
    }
}
