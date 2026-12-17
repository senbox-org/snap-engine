package org.esa.snap.engine_utilities.gpf;

import org.esa.snap.core.dataio.DecodeQualification;
import org.esa.snap.core.dataio.ProductIOPlugInManager;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.dataio.ProductReaderPlugIn;
import org.esa.snap.core.util.io.SnapFileFilter;
import org.junit.Assume;
import org.junit.Test;

import java.io.File;
import java.util.Locale;

import static org.junit.Assert.*;

public class CommonReadersTest {

    private static String format(final String name) {
        return CommonReaders.findCommonProductFormat(new File(name));
    }

    @Test
    public void testFormats() {
        assertEquals("BEAM-DIMAP", format("subset.dim"));
        assertEquals("ENVISAT", format("ASA_IMS_1PNESA.N1"));
        assertEquals("TerraSarX", format("TSX1_SAR__SSC.xml"));
        assertEquals("RADARSAT-2", format("product.xml"));
        assertEquals("SENTINEL-1", format("S1A_IW_SLC__1SDV_X.zip"));
        assertEquals("SENTINEL-1 ETAD", format("S1A_IW_ETA__AXDV_X.zip"));
        assertEquals("GeoTIFF", format("image.tif"));
        assertEquals("GeoTIFF", format("image.TIFF"));
        assertNull(format("unknown.xyz"));
        assertNull("png is only routed for reading", format("quicklook.png"));
        assertEquals("PNG", CommonReaders.findFormat("quicklook.png", true));
    }

    @Test
    public void testCosmoSkyMedNames() {
        assertTrue(CommonReaders.isCosmoSkyMed("csks2_scs_b_hi_09_hh_ra_sf_20200101.tif"));   // first generation
        assertTrue(CommonReaders.isCosmoSkyMed("csk_x.tif"));
        assertTrue(CommonReaders.isCosmoSkyMed("csg_ssar1_x.tif"));
        assertFalse(CommonReaders.isCosmoSkyMed("s1a.tif"));
    }

    @Test
    public void testCosmoSkyMedFallsBackToGeoTiffWithoutGdalReader() {
        // the GDAL-based COSMO reader is not registered in this module's tests: the image must still be readable
        final String expected = isCosmoGdalRegistered() ? "CosmoSkymedGDAL" : "GeoTIFF";
        assertEquals(expected, format("CSG_SSAR1_DGM_B_0101_STR_007_HH_RA_F_20200101.tif"));
        assertEquals(expected, CommonReaders.findFormat("csks2_x.tif", true));
        if (!isCosmoGdalRegistered()) {
            assertNull(format("CSG_X.attribs.xml"));
        }
    }

    private static boolean isCosmoGdalRegistered() {
        return org.esa.snap.core.dataio.ProductIOPlugInManager.getInstance().getReaderPlugIns("CosmoSkymedGDAL").hasNext();
    }

    private static final String S1_COG = "SENTINEL-1 COG";
    private static final String S1_COG_ZIP = "S1A_IW_GRDH_1SDV_20231030T181230_20231030T181255_050998_062611_D4AC_COG.SAFE.zip";

    @Test
    public void testSentinel1CogNames() {
        assertTrue(CommonReaders.isSentinel1COG(S1_COG_ZIP.toLowerCase()));
        assertFalse(CommonReaders.isSentinel1COG("s1a_iw_grdh_1sdv_20180719t002854_20180719t002919_022856_027a78_042a.zip"));
        assertFalse("only GRD products come as COG", CommonReaders.isSentinel1COG("s1a_iw_slc__1sdv_x_cog.zip"));
    }

    @Test
    public void testSentinel1CogZipGoesToTheCogReader() {
        // the measurement tiffs of a COG product can be ZSTD compressed (TIFF compression 50000): the SENTINEL-1
        // reader cannot decode them and its plug-in declines COG products
        final ProductIOPlugInManager registry = ProductIOPlugInManager.getInstance();
        final ProductReaderPlugIn stub = isRegistered(S1_COG) ? null : new FormatStubPlugIn(S1_COG);
        if (stub != null) {
            registry.addReaderPlugIn(stub);
        }
        try {
            assertEquals(S1_COG, format(S1_COG_ZIP));
            assertEquals(S1_COG, CommonReaders.findFormat(S1_COG_ZIP.toLowerCase(), true));
            // the other Sentinel-1 zips keep their readers
            assertEquals("SENTINEL-1", format("S1A_IW_GRDH_1SDV_20180719T002854_20180719T002919_022856_027A78_042A.zip"));
            assertEquals("SENTINEL-1 ETAD", format("S1A_IW_ETA__AXDV_X.zip"));
        } finally {
            if (stub != null) {
                registry.removeReaderPlugIn(stub);
            }
        }
    }

    @Test
    public void testSentinel1CogZipHasNoCommonReaderWithoutTheCogReader() {
        Assume.assumeFalse(isRegistered(S1_COG));
        // not "SENTINEL-1": the caller's search over all readers decides, as for an unzipped COG product
        assertNull(format(S1_COG_ZIP));
        assertNull(CommonReaders.findCommonProductReader(new File(S1_COG_ZIP)));
    }

    private static boolean isRegistered(final String format) {
        return ProductIOPlugInManager.getInstance().getReaderPlugIns(format).hasNext();
    }

    /** a reader plug-in that only registers a format name */
    private static final class FormatStubPlugIn implements ProductReaderPlugIn {
        private final String format;

        private FormatStubPlugIn(final String format) {
            this.format = format;
        }

        @Override
        public DecodeQualification getDecodeQualification(final Object input) {
            return DecodeQualification.UNABLE;
        }

        @Override
        public Class[] getInputTypes() {
            return new Class[]{File.class};
        }

        @Override
        public ProductReader createReaderInstance() {
            return null;
        }

        @Override
        public String[] getFormatNames() {
            return new String[]{format};
        }

        @Override
        public String[] getDefaultFileExtensions() {
            return new String[]{".zip"};
        }

        @Override
        public String getDescription(final Locale locale) {
            return format;
        }

        @Override
        public SnapFileFilter getProductFileFilter() {
            return null;
        }
    }
}
