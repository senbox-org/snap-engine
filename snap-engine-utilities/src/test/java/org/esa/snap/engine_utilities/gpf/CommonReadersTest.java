package org.esa.snap.engine_utilities.gpf;

import org.junit.Test;

import java.io.File;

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
}
