package org.esa.snap.engine_utilities.gpf;

import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.junit.Test;

import java.text.DateFormat;

import static org.junit.Assert.*;

public class ReaderUtilsTest {

    private static ProductData.UTC time(final String value, final String pattern) {
        final MetadataElement elem = new MetadataElement("e");
        elem.setAttributeString("t", value);
        final DateFormat format = ProductData.UTC.createDateFormat(pattern);
        return ReaderUtils.getTime(elem, "t", format);
    }

    @Test
    public void testGetTimeForEveryMonth() {
        final String[] months = {"JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC"};
        for (int m = 0; m < 12; m++) {
            final ProductData.UTC utc = time("21-" + months[m] + "-2020 10:00:00", "dd-MMM-yyyy HH:mm:ss");
            assertNotEquals(months[m] + " must parse", AbstractMetadata.NO_METADATA_UTC.getMJD(), utc.getMJD(), 0);
            assertEquals(m, utc.getAsCalendar().get(java.util.Calendar.MONTH));
        }
        // mixed case input is upper-cased first
        final ProductData.UTC may = time("21-May-2020 10:00:00", "dd-MMM-yyyy HH:mm:ss");
        assertEquals(java.util.Calendar.MAY, may.getAsCalendar().get(java.util.Calendar.MONTH));
    }

    @Test
    public void testCreateValidUTCString() {
        assertEquals("21-MAY-2020 10:00:00", ReaderUtils.createValidUTCString("21-MAY-2020T10:00:00", new char[]{':', '-'}, ' '));
    }

    private static Product createComplexProduct(final float[] i, final float[] q, final double noData) {
        final Product product = new Product("p", "SLC", i.length, 1);
        final Band bi = new Band("i_VV", ProductData.TYPE_FLOAT32, i.length, 1);
        bi.setData(ProductData.createInstance(i));
        bi.setNoDataValue(noData);
        bi.setNoDataValueUsed(true);
        final Band bq = new Band("q_VV", ProductData.TYPE_FLOAT32, q.length, 1);
        bq.setData(ProductData.createInstance(q));
        bq.setNoDataValue(noData);
        bq.setNoDataValueUsed(true);
        product.addBand(bi);
        product.addBand(bq);
        return product;
    }

    @Test
    public void testIntensityBandTreatsZeroIWithNonZeroQAsValid() throws Exception {
        final Product product = createComplexProduct(new float[]{0f, 0f, 3f}, new float[]{0f, 2f, 4f}, 0);
        final Band intensity = ReaderUtils.createVirtualIntensityBand(product, product.getBand("i_VV"),
                                                                     product.getBand("q_VV"), "_VV");
        assertEquals(Unit.INTENSITY, intensity.getUnit());
        final float[] v = new float[3];
        intensity.readPixels(0, 0, 3, 1, v, ProgressMonitor.NULL);
        assertEquals(0f, v[0], 0);   // both no-data
        assertEquals(4f, v[1], 0);   // I == 0, Q == 2: valid, was flagged no-data
        assertEquals(25f, v[2], 0);
    }

    @Test
    public void testDbBandHasDbUnit() throws Exception {
        final Product product = createComplexProduct(new float[]{0f, 10f}, new float[]{0f, 0f}, 0);
        final Band db = ReaderUtils.createVirtualIntensityDBBand(product, product.getBand("i_VV"),
                                                                product.getBand("q_VV"), "_VV");
        assertEquals(Unit.INTENSITY_DB, db.getUnit());
        assertEquals(Unit.UnitType.INTENSITY_DB, Unit.getUnitType(db));
        final float[] v = new float[2];
        db.readPixels(0, 0, 2, 1, v, ProgressMonitor.NULL);
        assertEquals(20f, v[1], 1e-5);
    }

    @Test
    public void testAddGeoCodingPutsCornersOnPixelCentres() {
        final int w = 101, h = 51;
        final Product product = new Product("p", "t", w, h);
        final double[] lat = {10, 10, 9, 9};      // first near, first far, last near, last far
        final double[] lon = {20, 21, 20, 21};
        ReaderUtils.addGeoCoding(product, lat, lon);
        final GeoPos lastFar = product.getSceneGeoCoding().getGeoPos(new PixelPos(w - 0.5, h - 0.5), null);
        assertEquals(9.0, lastFar.lat, 1e-5);
        assertEquals(21.0, lastFar.lon, 1e-5);
        final GeoPos firstNear = product.getSceneGeoCoding().getGeoPos(new PixelPos(0.5, 0.5), null);
        assertEquals(10.0, firstNear.lat, 1e-5);
        assertEquals(20.0, firstNear.lon, 1e-5);
    }

    @Test
    public void testEdgeCases() {
        final ProductData.UTC t0 = new ProductData.UTC(100);
        final ProductData.UTC t1 = new ProductData.UTC(101);
        assertEquals(0, ReaderUtils.getLineTimeInterval(t0, t1, 1), 0);
        assertEquals(86400.0, ReaderUtils.getLineTimeInterval(t0, t1, 2), 1e-6);
        assertNull(ReaderUtils.getPathFromInput(new Object()));
        try {
            ReaderUtils.findExtensionForFormat("NO-SUCH-FORMAT");
            fail("unknown format");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }

    @Test
    public void testGetTimeKeepsPositiveOffsets() {
        final ProductData.UTC t = time("2020-05-12T12:00:00.123+01:00", "yyyy-MM-dd HH:mm:ss");
        final ProductData.UTC expected = AbstractMetadata.parseUTC("2020-05-12T11:00:00.123Z");
        assertEquals("the '+' used to become a space: 1 h wrong", expected.getMJD(), t.getMJD(), 1e-11);
    }
}
