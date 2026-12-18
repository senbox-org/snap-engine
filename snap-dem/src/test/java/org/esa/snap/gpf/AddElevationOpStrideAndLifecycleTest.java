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
package org.esa.snap.gpf;

import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.resamp.ResamplingFactory;
import org.esa.snap.core.image.ImageManager;
import org.esa.snap.dem.gpf.AddElevationOp;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.awt.Dimension;
import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Regression test for right-edge tile stride corruption (when sceneRasterWidth % tileWidth != 0),
 * early NoData metadata initialization, and dispose() cleanup in AddElevationOp.
 */
public class AddElevationOpStrideAndLifecycleTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void leftoverExternalDemFileDoesNotOverrideSelectedBuiltInDem() throws Exception {
        final int w = 20, h = 20;
        final File demFile = new File(temporaryFolder.getRoot(), "stale_dem.tif");
        writeExternalDem(demFile, w, h);

        final Product src = new Product("src", "test", w, h);
        src.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, w, h, 10.0, 50.0, 0.01, 0.01));
        src.addBand("b0", ProductData.TYPE_FLOAT32).setData(ProductData.createInstance(new float[w * h]));

        final AddElevationOp op = new AddElevationOp();
        op.setSourceProduct(src);
        op.setParameter("demName", "Copernicus 90m Global DEM");
        op.setParameter("externalDEMFile", demFile); // left behind e.g. by the desktop UI
        op.setParameter("externalDEMNoDataValue", -9999.0);

        final Band elevBand = op.getTargetProduct().getBand("elevation");
        assertEquals("the selected built-in DEM must be used", "Copernicus 90m Global DEM", elevBand.getDescription());
        assertEquals(0.0, elevBand.getNoDataValue(), 0.0);
        op.dispose();
    }

    @Test
    public void rightAndBottomEdgeTilesRespectScanlineStrideAndInitializeNoDataEarly() throws Exception {
        final int w = 100, h = 80;
        final File demFile = new File(temporaryFolder.getRoot(), "ext_dem.tif");
        writeExternalDem(demFile, w, h);

        final Product src = new Product("src", "test", w, h);
        src.setPreferredTileSize(new Dimension(64, 64)); // right tiles have width 36 < scanlineStride 64
        src.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, w, h, 10.0, 50.0, 0.01, 0.01));
        src.addBand("b0", ProductData.TYPE_FLOAT32).setData(ProductData.createInstance(new float[w * h]));

        final AddElevationOp op = new AddElevationOp();
        op.setSourceProduct(src);
        op.setParameter("demName", "External DEM");
        op.setParameter("externalDEMFile", demFile);
        op.setParameter("externalDEMNoDataValue", -9999.0);
        op.setParameter("externalDEMApplyEGM", false);
        op.setParameter("demResamplingMethod", ResamplingFactory.NEAREST_NEIGHBOUR_NAME);
        op.setParameter("elevationBandName", "elevation");

        final Product target = op.getTargetProduct();
        try {
            final Band elevBand = target.getBand("elevation");
            // NoData metadata must already be set during initialize(), before doExecute()
            assertTrue(elevBand.isNoDataValueUsed());
            assertEquals(-9999.0, elevBand.getNoDataValue(), 0.0);

            op.doExecute(ProgressMonitor.NULL);

            final float[] out = new float[w * h];
            elevBand.readPixels(0, 0, w, h, out, ProgressMonitor.NULL);

            // Check interior, right-edge (x >= 64, width 36 < stride 64), and bottom-right corner
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    final float expected = expectedElevation(x, y);
                    assertEquals("Mismatch at (" + x + "," + y + ")", expected, out[y * w + x], 1e-3f);
                }
            }
        } finally {
            op.dispose();
            src.dispose();
        }
    }

    private static float expectedElevation(int x, int y) {
        return 100.0f + x + 1000.0f * y;
    }

    private static void writeExternalDem(File file, int w, int h) throws Exception {
        final Product dem = new Product("dem", "GeoTIFF", w, h);
        final Band band = dem.addBand("elevation", ProductData.TYPE_FLOAT32);
        final float[] data = new float[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                data[y * w + x] = expectedElevation(x, y);
            }
        }
        band.setDataElems(data);
        ImageManager.getInstance().getSourceImage(band, 0);
        dem.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, w, h, 10.0, 50.0, 0.01, 0.01));
        ProductIO.writeProduct(dem, file, "GeoTIFF", false);
        dem.dispose();
    }
}
