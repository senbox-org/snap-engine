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

    private static org.esa.snap.core.datamodel.Product productWithOldMetadata() {
        final org.esa.snap.core.datamodel.Product product = new org.esa.snap.core.datamodel.Product("p", "t", 4, 4);
        final org.esa.snap.core.datamodel.MetadataElement abs =
                new org.esa.snap.core.datamodel.MetadataElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        abs.setAttributeString(AbstractMetadata.abstracted_metadata_version, "5.0");
        abs.setAttributeString(AbstractMetadata.PRODUCT, "OLD");
        product.getMetadataRoot().addElement(abs);
        return product;
    }

    @Test
    public void testPatchingKeepsTheModifiedFlagAndRunsOnce() {
        final org.esa.snap.core.datamodel.Product product = productWithOldMetadata();
        product.setModified(true);
        final org.esa.snap.core.datamodel.MetadataElement abs = AbstractMetadata.getAbstractedMetadata(product);
        assertTrue("unsaved changes must stay unsaved", product.isModified());
        assertEquals("OLD", abs.getAttributeString(AbstractMetadata.PRODUCT));
        assertTrue(abs.containsAttribute(AbstractMetadata.range_spacing));

        product.setModified(false);
        AbstractMetadata.getAbstractedMetadata(product);
        assertFalse(product.isModified());
        // patched once: the version is now current
        assertNotEquals("5.0", abs.getAttributeString(AbstractMetadata.abstracted_metadata_version));
    }

    @Test
    public void testPatchedLegacyProductHasTheElements() throws Exception {
        final org.esa.snap.core.datamodel.MetadataElement abs =
                AbstractMetadata.getAbstractedMetadata(productWithOldMetadata());
        assertEquals(0, AbstractMetadata.getDopplerCentroidCoefficients(abs).length);   // used to NPE
        AbstractMetadata.setOrbitStateVectors(abs, new org.esa.snap.engine_utilities.datamodel.OrbitStateVector[]{
                new org.esa.snap.engine_utilities.datamodel.OrbitStateVector(new ProductData.UTC(2.0), 1, 2, 3, 4, 5, 6)});
        assertEquals(1, AbstractMetadata.getOrbitStateVectors(abs).length);
    }

    @Test
    public void testSettersCreateMissingElements() throws Exception {
        final org.esa.snap.core.datamodel.MetadataElement abs =
                new org.esa.snap.core.datamodel.MetadataElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        final AbstractMetadata.DopplerCentroidCoefficientList dop = new AbstractMetadata.DopplerCentroidCoefficientList();
        dop.time = new ProductData.UTC(1.0);
        dop.slant_range_time = 5.5;
        dop.coefficients = new double[]{1, 2};
        AbstractMetadata.setDopplerCentroidCoefficients(abs, new AbstractMetadata.DopplerCentroidCoefficientList[]{dop});
        final AbstractMetadata.DopplerCentroidCoefficientList[] back = AbstractMetadata.getDopplerCentroidCoefficients(abs);
        assertEquals(1, back.length);
        assertArrayEquals(new double[]{1, 2}, back[0].coefficients, 0);

        final AbstractMetadata.SRGRCoefficientList srgr = new AbstractMetadata.SRGRCoefficientList();
        srgr.time = new ProductData.UTC(1.0);
        srgr.coefficients = new double[]{3};
        AbstractMetadata.setSRGRCoefficients(abs, new AbstractMetadata.SRGRCoefficientList[]{srgr});
        assertEquals(1, AbstractMetadata.getSRGRCoefficients(abs).length);
    }

    @Test
    public void testOrbitStateVectorsWithGapsAreReadAndSorted() throws Exception {
        final org.esa.snap.core.datamodel.MetadataElement abs =
                new org.esa.snap.core.datamodel.MetadataElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        AbstractMetadata.setOrbitStateVectors(abs, new org.esa.snap.engine_utilities.datamodel.OrbitStateVector[]{
                new org.esa.snap.engine_utilities.datamodel.OrbitStateVector(new ProductData.UTC(100.5), 1, 0, 0, 0, 0, 0),
                new org.esa.snap.engine_utilities.datamodel.OrbitStateVector(new ProductData.UTC(100.4), 2, 0, 0, 0, 0, 0),
                new org.esa.snap.engine_utilities.datamodel.OrbitStateVector(new ProductData.UTC(100.6), 3, 0, 0, 0, 0, 0)});
        abs.getElement(AbstractMetadata.orbit_state_vectors).getElementAt(0).setName("orbit_vector0"); // a gap
        final org.esa.snap.engine_utilities.datamodel.OrbitStateVector[] v = AbstractMetadata.getOrbitStateVectors(abs);
        assertEquals(3, v.length);
        assertEquals(2, v[0].x_pos, 0);
        assertEquals(1, v[1].x_pos, 0);
        assertEquals(3, v[2].x_pos, 0);
    }

    @Test
    public void testSetAttributeVariants() {
        final org.esa.snap.core.datamodel.MetadataElement e = new org.esa.snap.core.datamodel.MetadataElement("e");
        AbstractMetadata.setAttribute(e, "count", 7);                  // missing: created (used to be dropped)
        assertEquals(7, e.getAttributeInt("count"));
        AbstractMetadata.setAttribute(e, "t", new ProductData.UTC(3.0)); // missing: created
        assertEquals(3.0, e.getAttributeUTC("t").getMJD(), 1e-9);

        AbstractMetadata.addAbstractedAttribute(e, "flag", ProductData.TYPE_UINT8, "flag", "");
        AbstractMetadata.setAttribute(e, "flag", 99999);               // used to be stored as 159
        assertEquals(99999, e.getAttributeInt("flag"));

        AbstractMetadata.addAbstractedAttribute(e, "spacing", ProductData.TYPE_FLOAT64, "m", "");
        AbstractMetadata.setAttribute(e, "spacing", "12.5");           // used to throw
        assertEquals(12.5, e.getAttributeDouble("spacing"), 0);
        try {
            AbstractMetadata.setAttribute(e, "spacing", "abc");
            fail();
        } catch (IllegalArgumentException ex) {
            assertTrue(ex.getMessage().contains("spacing"));
        }
    }

    @Test
    public void testHasAbstractedMetadataAcceptsTheLegacyName() {
        final org.esa.snap.core.datamodel.Product product = new org.esa.snap.core.datamodel.Product("p", "t", 2, 2);
        product.getMetadataRoot().addElement(new org.esa.snap.core.datamodel.MetadataElement("Abstracted Metadata"));
        assertTrue(AbstractMetadata.hasAbstractedMetadata(product));
    }
}
