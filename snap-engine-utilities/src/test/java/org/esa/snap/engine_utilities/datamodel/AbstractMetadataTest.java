package org.esa.snap.engine_utilities.datamodel;

import org.esa.snap.core.datamodel.ProductData;
import org.junit.Test;

import java.text.DateFormat;

import static org.junit.Assert.*;

public class AbstractMetadataTest {

    private static final double MICROSECOND_IN_DAYS = 1e-6 / 86400.0;

    private static ProductData.UTC ref(final String text) throws Exception {
        return ProductData.UTC.parse(text);
    }

    private static void assertSameTime(final String expected, final ProductData.UTC actual) throws Exception {
        assertEquals(expected + " vs " + actual.format(), ref(expected).getMJD(), actual.getMJD(), 0.5 * MICROSECOND_IN_DAYS);
    }

    @Test
    public void testParseUTCFractions() throws Exception {
        assertSameTime("01-JAN-2020 12:00:00", AbstractMetadata.parseUTC("01-JAN-2020 12:00:00"));
        assertSameTime("01-JAN-2020 12:00:00.123000", AbstractMetadata.parseUTC("01-JAN-2020 12:00:00.123"));
        assertSameTime("01-JAN-2020 12:00:00.123456", AbstractMetadata.parseUTC("01-JAN-2020 12:00:00.123456"));
        // 7 and 9 fraction digits used to shift the time by days (the '.' was dropped)
        assertSameTime("01-JAN-2020 12:00:00.123456", AbstractMetadata.parseUTC("01-JAN-2020 12:00:00.1234567"));
        assertSameTime("01-JAN-2020 12:00:00.123456", AbstractMetadata.parseUTC("01-JAN-2020 12:00:00.123456789"));
        // ERS form
        assertSameTime("01-JAN-2020 12:00:00.123456", AbstractMetadata.parseUTC("01-JAN-2020 12:00:00.123-456"));
    }

    @Test
    public void testParseUTCIso() throws Exception {
        assertSameTime("01-JAN-2020 00:00:00.123000", AbstractMetadata.parseUTC("2020-01-01T00:00:00.123Z"));
        assertSameTime("01-JAN-2020 00:00:00", AbstractMetadata.parseUTC("2020-01-01T00:00:00Z"));
        assertSameTime("31-DEC-2019 23:00:00.500000", AbstractMetadata.parseUTC("2020-01-01T00:00:00.5+01:00"));
        assertSameTime("01-JAN-2020 10:00:00.250000", AbstractMetadata.parseUTC("2020-01-01 10:00:00.25"));

        final DateFormat format = ProductData.UTC.createDateFormat("yyyy-MM-dd HH:mm:ss");
        assertSameTime("01-JAN-2020 00:00:00.123000", AbstractMetadata.parseUTC("2020-01-01T00:00:00.123Z", format));
        assertSameTime("01-JAN-2020 00:00:00.123456", AbstractMetadata.parseUTC("2020-01-01 00:00:00.1234567", format));
    }

    @Test
    public void testParseUTCWithFormat() throws Exception {
        final DateFormat format = ProductData.UTC.createDateFormat("dd-MMM-yyyy HH:mm:ss");
        assertSameTime("21-MAY-2020 10:00:00.500000", AbstractMetadata.parseUTC("21-MAY-2020 10:00:00.5", format));
    }

    @Test
    public void testUnparseableGivesFreshNoMetadataTime() {
        final ProductData.UTC bad = AbstractMetadata.parseUTC("garbage");
        assertTrue(bad.equalElems(AbstractMetadata.NO_METADATA_UTC));
        assertNotSame(AbstractMetadata.NO_METADATA_UTC, bad);
        assertTrue(AbstractMetadata.parseUTC((String) null).equalElems(AbstractMetadata.NO_METADATA_UTC));
        assertTrue(AbstractMetadata.parseUTC("", ProductData.UTC.createDateFormat("yyyy")).equalElems(AbstractMetadata.NO_METADATA_UTC));
    }

    @Test
    public void testNormalizeFraction() {
        assertNull(AbstractMetadata.normalizeFraction("01-JAN-2020 12:00:00"));
        assertEquals("x.123456", AbstractMetadata.normalizeFraction("x.123456789"));
        assertEquals("x.5", AbstractMetadata.normalizeFraction("x.5Z"));
    }
}
