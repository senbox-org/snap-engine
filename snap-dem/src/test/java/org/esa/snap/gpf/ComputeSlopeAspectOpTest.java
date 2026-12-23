package org.esa.snap.gpf;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.datamodel.*;
import org.esa.snap.dem.gpf.ComputeSlopeAspectOp;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;
import org.geotools.referencing.CRS;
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
    @STTM("SNAP-4411")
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
    @STTM("SNAP-4411")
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

            // the borders and corners too: their slope used to be halved
            for (int i = 0; i < w * h; i++) {
                assertEquals("slope of pixel " + i, expectedSlopeDeg, slope[i], 0.1f);
                assertEquals("aspect of pixel " + i, 0, Math.IEEEremainder(expectedAspectDeg - aspect[i], 360), 0.01);
            }
            assertTrue(tgt.getBand("slope").isNoDataValueUsed());
            assertTrue(tgt.getBand("aspect").isNoDataValueUsed());
        } finally {
            op.dispose();
            src.dispose();
        }
    }

    /** slope and aspect of the pixel (4, 4) */
    private static float[] compute(final Product src, final Object... params) throws Exception {
        final ComputeSlopeAspectOp op = new ComputeSlopeAspectOp();
        op.setSourceProduct(src);
        op.setParameter("demName", "Band DEM");
        op.setParameter("demBandName", "elevation");
        for (int i = 0; i < params.length; i += 2) {
            op.setParameter((String) params[i], params[i + 1]);
        }
        final Product tgt = op.getTargetProduct();
        try {
            return new float[]{
                    tgt.getBand("slope").readPixels(4, 4, 1, 1, new float[1], ProgressMonitor.NULL)[0],
                    tgt.getBand("aspect").readPixels(4, 4, 1, 1, new float[1], ProgressMonitor.NULL)[0]};
        } finally {
            op.dispose();
        }
    }

    private static CrsGeoCoding utm(final double m00, final double m10, final double m01, final double m11) throws Exception {
        return new CrsGeoCoding(CRS.decode("EPSG:32631"), new java.awt.Rectangle(9, 9),
                new java.awt.geom.AffineTransform(m00, m10, m01, m11, 500000, 5500000));
    }

    @Test
    @STTM("SNAP-4411")
    public void testAspectIsRelativeToNorthWhateverTheImageOrientation() throws Exception {
        // heights rise with x: downslope is towards image left
        Product src = createBandDemProduct(9, 9, (x, y) -> x * 10f, false);
        src.setSceneGeoCoding(utm(-10, 0, 0, 10));      // turned by 180 degrees: left is east
        assertEquals(90f, compute(src)[1], 0.01f);
        src.setSceneGeoCoding(utm(10, 0, 0, 10));       // south up: left is still west
        assertEquals(270f, compute(src)[1], 0.01f);
        src.setSceneGeoCoding(utm(0, -10, -10, 0));     // x runs south, y runs west: left is north
        assertEquals(0, Math.IEEEremainder(compute(src)[1], 360), 0.01);
        src.dispose();

        src = createBandDemProduct(9, 9, (x, y) -> y * 10f, false);
        src.setSceneGeoCoding(utm(10, 0, 0, 10));       // south up: image up is south
        assertEquals(180f, compute(src)[1], 0.01f);
        src.dispose();

        final double c = 10 * Math.cos(Math.toRadians(12)), s = 10 * Math.sin(Math.toRadians(12));
        src = createBandDemProduct(9, 9, (x, y) -> -x * 10f, false);
        src.setSceneGeoCoding(utm(c, -s, -s, -c));      // right is 12 degrees south of east
        final float[] result = compute(src);
        assertEquals(102f, result[1], 0.02f);
        assertEquals(45f, result[0], 0.1f);
        src.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testPixelSpacingOfAMapComesFromItsGeoCoding() throws Exception {
        final Product src = createBandDemProduct(9, 9, (x, y) -> x * 10f, false);
        src.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, 9, 9, 10.0, 60.0, 0.001, 0.001));
        // terrain-corrected products carry the spacing at the equator, for both axes
        final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(src.getMetadataRoot());
        absRoot.setAttributeDouble(AbstractMetadata.range_spacing, 111.3);
        absRoot.setAttributeDouble(AbstractMetadata.azimuth_spacing, 111.3);
        final double spacing = 0.001 * 111320 * Math.cos(Math.toRadians(60));
        assertEquals(Math.toDegrees(Math.atan(10 / spacing)), compute(src)[0], 0.1);
        src.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testScaledElevationBand() throws Exception {
        final Product src = new Product("scaled", "test", 9, 9);
        src.setSceneGeoCoding(utm(10, 0, 0, -10));
        final Band b = src.addBand("elevation", ProductData.TYPE_INT16);
        final short[] raw = new short[81];
        for (int i = 0; i < 81; i++) {
            raw[i] = (short) ((i % 9) * 100);
        }
        raw[0] = -1;
        b.setData(ProductData.createInstance(raw));
        b.setScalingFactor(0.1);
        b.setNoDataValue(-1);
        b.setNoDataValueUsed(true);
        assertEquals(45f, compute(src)[0], 0.1f);
        src.dispose();
    }

    /** In a graph only the tiles of the first band would be computed: slope and aspect stayed empty without an error. */
    @Test
    @STTM("SNAP-4411")
    public void testBandsOfDifferentSizesAreRefused() throws Exception {
        final Product src = createBandDemProduct(9, 9, (x, y) -> x * 10f, false);
        final Band other = new Band("other", ProductData.TYPE_FLOAT32, 3, 3);
        other.setData(ProductData.createInstance(new float[9]));
        src.addBand(other);
        final Exception e = assertThrows(org.esa.snap.core.gpf.OperatorException.class, () -> compute(src));
        assertTrue(e.getMessage(), e.getMessage().contains("size"));
        src.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testProductWithFlagBand() throws Exception {
        final Product src = createBandDemProduct(9, 9, (x, y) -> x * 10f, false);
        final FlagCoding coding = new FlagCoding("coding");
        coding.addFlag("land", 1, "");
        src.getFlagCodingGroup().add(coding);
        final Band flags = src.addBand("flags", ProductData.TYPE_UINT8);
        flags.setData(ProductData.createInstance(ProductData.TYPE_UINT8, 81));
        flags.setSampleCoding(coding);
        assertEquals(45f, compute(src)[0], 0.1f);
        src.dispose();
    }

    private static float[][] computeAll(final Product src) throws Exception {
        final ComputeSlopeAspectOp op = new ComputeSlopeAspectOp();
        op.setSourceProduct(src);
        op.setParameter("demName", "Band DEM");
        op.setParameter("demBandName", "elevation");
        final Product tgt = op.getTargetProduct();
        final int w = src.getSceneRasterWidth(), h = src.getSceneRasterHeight();
        try {
            return new float[][]{tgt.getBand("slope").readPixels(0, 0, w, h, new float[w * h], ProgressMonitor.NULL),
                    tgt.getBand("aspect").readPixels(0, 0, w, h, new float[w * h], ProgressMonitor.NULL)};
        } finally {
            op.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testPixelSpacingFollowsTheLatitude() throws Exception {
        verifySpacing(600, 80, 0.1, 1000);
        verifySpacing(70, 32, 1.0, 50000);   // the first two nodes are at 32 degrees north and south
    }

    private static void verifySpacing(final int h, final double north, final double pixel, final float rise) throws Exception {
        final int w = 5;
        final Product src = createBandDemProduct(w, h, (x, y) -> x * rise, false);
        src.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, w, h, 10.0, north, pixel, pixel, 0.0, 0.0));
        final float[][] result = computeAll(src);
        for (int y = 0; y < h; y++) {
            final double lat = Math.toRadians(north - pixel * (y + 0.5));
            final double spacing = Math.toRadians(pixel) * 6378137 * Math.cos(lat)
                    / Math.sqrt(1 - 0.00669437999014 * Math.pow(Math.sin(lat), 2));
            assertEquals("line " + y, Math.toDegrees(Math.atan(rise / spacing)), result[0][y * w + 2], 0.05);
            assertEquals("line " + y, 270, result[1][y * w + 2], 0.01);
        }
        src.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testAspectNearAPole() throws Exception {
        final int size = 201;   // 1 km pixels, the pole in the centre of the middle pixel
        final Product src = createBandDemProduct(size, size, (x, y) -> x * 100f, false);
        src.setSceneGeoCoding(new CrsGeoCoding(CRS.decode("EPSG:3413"), size, size, -100500, 100500, 1000, 1000, 0.0, 0.0));
        final float[] aspect = computeAll(src)[1];
        for (int y = 0; y < size; y += 7) {
            for (int x = 0; x < size; x += 7) {
                final int dx = x - 100, dy = 100 - y;   // from the pole, in the map
                if (Math.hypot(dx, dy) < 10) {
                    continue;
                }
                // north is towards the pole, downslope towards map left; clockwise in the map is clockwise on the ground
                final double toPole = Math.toDegrees(Math.atan2(-dx, -dy));
                assertEquals(x + "," + y, 0, Math.IEEEremainder(270 - toPole - aspect[y * size + x], 360), 1.0);
            }
        }
        src.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testImagesOnePixelWideOrHigh() throws Exception {
        final Product column = createBandDemProduct(1, 9, (x, y) -> y * 10f, false);
        float[][] result = computeAll(column);
        assertEquals(45f, result[0][4], 0.1f);
        assertEquals(0, Math.IEEEremainder(result[1][4], 360), 0.1);
        column.dispose();
        final Product line = createBandDemProduct(9, 1, (x, y) -> x * 10f, false);
        result = computeAll(line);
        assertEquals(45f, result[0][4], 0.1f);
        assertEquals(270f, result[1][4], 0.1f);
        line.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testExtrapolatedHeightMayEqualTheNoDataValue() throws Exception {
        final Product src = createBandDemProduct(9, 9, (x, y) -> (x + 1) * 10f, true);   // 0, no-data, left of the image
        assertEquals(45f, computeAll(src)[0][4 * 9], 0.1f);
        src.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testLeftoverExternalFileDoesNotReplaceTheSelectedDEM() throws Exception {
        final Product src = createProduct("type", 20, 20);
        final ComputeSlopeAspectOp op = new ComputeSlopeAspectOp();
        op.setSourceProduct(src);
        op.setParameter("demName", "Copernicus 90m Global DEM");
        op.setParameter("externalDEMFile", new java.io.File("left_behind.tif"));
        op.setParameter("externalDEMNoDataValue", -9999.0);
        final Product tgt = op.getTargetProduct();
        assertEquals("Copernicus 90m Global DEM",
                     AbstractMetadata.getAbstractedMetadata(tgt).getAttributeString(AbstractMetadata.DEM));
        assertEquals(0.0, tgt.getBand("elevation").getNoDataValue(), 0.0);
        op.dispose();
        src.dispose();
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
        // 10 m pixels on the central meridian of a UTM zone, where north is up
        p.setSceneGeoCoding(new CrsGeoCoding(CRS.decode("EPSG:32631"), w, h, 500000.0, 5500000.0, 10.0, 10.0));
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