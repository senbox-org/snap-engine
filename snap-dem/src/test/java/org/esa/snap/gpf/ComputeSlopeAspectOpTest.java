package org.esa.snap.gpf;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.datamodel.*;
import org.esa.snap.dem.gpf.ComputeSlopeAspectOp;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.junit.Test;

import static org.junit.Assert.*;

public class ComputeSlopeAspectOpTest {

    @Test
    @STTM("SNAP-3894")
    public void testComputeXYResolutions() {
        Product product = createProduct("type", 7731, 7851);

        final double xRes = ComputeSlopeAspectOp.getResolutionXAtCentre(product);
        final double yRes = ComputeSlopeAspectOp.getResolutionYAtCentre(product);

        final double xResExp = 30.031129665593294;
        final double yResExp = 29.993775284026995;
        assertEquals(xResExp, xRes, 1e-3);
        assertEquals(yResExp, yRes, 1e-3);
        product.dispose();
    }

    @Test
    public void testSmallAndOddWidthResolutionsDoNotDivideByWrongSpan() throws Exception {
        final Product odd = new Product("odd", "test", 3, 3);
        odd.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, 3, 3, 0.0, 0.0, 0.01, 0.01));
        final Product wide = new Product("wide", "test", 20, 20);
        wide.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, 20, 20, 0.0, 0.0, 0.01, 0.01));
        try {
            assertEquals(ComputeSlopeAspectOp.getResolutionXAtCentre(wide),
                         ComputeSlopeAspectOp.getResolutionXAtCentre(odd), 1.0);
            assertEquals(ComputeSlopeAspectOp.getResolutionYAtCentre(wide),
                         ComputeSlopeAspectOp.getResolutionYAtCentre(odd), 1.0);
        } finally {
            odd.dispose();
            wide.dispose();
        }
    }

    @Test
    public void testSlopeAndAspectInDegreesForCardinalPlanesAndFlatTerrain() throws Exception {
        // 45-degree planes with 10 m spacing: dz = 10 m per pixel
        verifyCardinalPlane((x, y) -> y * 10f, 45.0f, 0.0f);    // downslope North (0 deg)
        verifyCardinalPlane((x, y) -> -x * 10f, 45.0f, 90.0f);  // downslope East (90 deg)
        verifyCardinalPlane((x, y) -> -y * 10f, 45.0f, 180.0f); // downslope South (180 deg)
        verifyCardinalPlane((x, y) -> x * 10f, 45.0f, 270.0f);  // downslope West (270 deg)
        // Flat plane at 0.0 m with noDataValueUsed=false: must NOT reject 0.0 m, slope=0, aspect=NaN
        verifyFlatPlane(0.0f, false);
    }

    private interface PlaneFn {
        float z(int x, int y);
    }

    private static void verifyCardinalPlane(PlaneFn fn, float expectedSlopeDeg, float expectedAspectDeg) throws Exception {
        final int w = 9, h = 9;
        final Product src = createBandDemProduct(w, h, fn, false);
        final ComputeSlopeAspectOp op = new ComputeSlopeAspectOp();
        op.setSourceProduct(src);
        op.setParameter("demName", "Band DEM");
        op.setParameter("demBandName", "elevation");
        final Product tgt = op.getTargetProduct();
        try {
            final float[] slope = new float[w * h];
            final float[] aspect = new float[w * h];
            tgt.getBand("slope").readPixels(0, 0, w, h, slope, ProgressMonitor.NULL);
            tgt.getBand("aspect").readPixels(0, 0, w, h, aspect, ProgressMonitor.NULL);

            assertEquals(expectedSlopeDeg, slope[4 * w + 4], 1e-3f);
            assertEquals(expectedAspectDeg, aspect[4 * w + 4], 1e-3f);
            assertTrue(tgt.getBand("slope").isNoDataValueUsed());
            assertTrue(tgt.getBand("aspect").isNoDataValueUsed());
        } finally {
            op.dispose();
            src.dispose();
        }
    }

    private static void verifyFlatPlane(float zConst, boolean noDataUsed) throws Exception {
        final int w = 7, h = 7;
        final Product src = createBandDemProduct(w, h, (x, y) -> zConst, noDataUsed);
        final ComputeSlopeAspectOp op = new ComputeSlopeAspectOp();
        op.setSourceProduct(src);
        op.setParameter("demName", "Band DEM");
        op.setParameter("demBandName", "elevation");
        final Product tgt = op.getTargetProduct();
        try {
            final float[] slope = new float[w * h];
            final float[] aspect = new float[w * h];
            tgt.getBand("slope").readPixels(0, 0, w, h, slope, ProgressMonitor.NULL);
            tgt.getBand("aspect").readPixels(0, 0, w, h, aspect, ProgressMonitor.NULL);
            assertEquals(0.0f, slope[3 * w + 3], 0.0f);
            assertTrue("Flat terrain aspect must be NaN (not 0.0 North)", Float.isNaN(aspect[3 * w + 3]));
        } finally {
            op.dispose();
            src.dispose();
        }
    }

    private static Product createBandDemProduct(int w, int h, PlaneFn fn, boolean noDataUsed) throws Exception {
        final Product p = new Product("plane", "test", w, h);
        p.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, w, h, 10.0, 50.0, 0.001, 0.001));
        final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
        absRoot.setAttributeDouble(AbstractMetadata.range_spacing, 10.0);
        absRoot.setAttributeDouble(AbstractMetadata.azimuth_spacing, 10.0);
        final Band b = p.addBand("elevation", ProductData.TYPE_FLOAT32);
        b.setNoDataValue(0.0);
        b.setNoDataValueUsed(noDataUsed);
        final float[] data = new float[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                data[y * w + x] = fn.z(x, y);
            }
        }
        b.setData(ProductData.createInstance(data));
        return p;
    }

    public static Product createProduct(final String type, final int w, final int h) {
        final Product product = new Product("name", type, w, h);

        final ProductData.UTC startTime = AbstractMetadata.parseUTC("10-MAY-2008 20:30:46.890683");
        final ProductData.UTC endTime = AbstractMetadata.parseUTC("10-MAY-2008 20:35:46.890683");
        product.setStartTime(startTime);
        product.setEndTime(endTime);
        product.setDescription("description");

        final TiePointGrid latGrid = new TiePointGrid(OperatorUtils.TPG_LATITUDE, 2, 2, 0.0f, 0.0f,
                product.getSceneRasterWidth(), product.getSceneRasterHeight(), new float[]{44.243f, 44.220f, 42.123f, 42.101f});
        final TiePointGrid lonGrid = new TiePointGrid(OperatorUtils.TPG_LONGITUDE, 2, 2, 0.0f, 0.0f,
                product.getSceneRasterWidth(), product.getSceneRasterHeight(),
                new float[]{-81.544f, -78.640f, -81.525f, -78.720f}, TiePointGrid.DISCONT_AT_180);
        final TiePointGeoCoding tpGeoCoding = new TiePointGeoCoding(latGrid, lonGrid);
        product.addTiePointGrid(latGrid);
        product.addTiePointGrid(lonGrid);
        product.setSceneGeoCoding(tpGeoCoding);

        final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(product.getMetadataRoot());
        absRoot.setAttributeUTC(AbstractMetadata.first_line_time, startTime);
        absRoot.setAttributeUTC(AbstractMetadata.last_line_time, endTime);
        absRoot.setAttributeDouble(AbstractMetadata.line_time_interval, ReaderUtils.getLineTimeInterval(startTime, endTime, h));

        return product;
    }

}