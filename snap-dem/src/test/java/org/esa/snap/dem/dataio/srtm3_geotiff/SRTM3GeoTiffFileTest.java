package org.esa.snap.dem.dataio.srtm3_geotiff;

import com.bc.ceres.annotation.STTM;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class SRTM3GeoTiffFileTest {

    @Test
    @STTM("SNAP-4411")
    public void serversOfOldPropertyFilesAreReplaced() {
        final String current = "https://step.esa.int/auxdata/dem/SRTM90/tiff/";
        for (String old : new String[]{
                "https://download.esa.int/step/auxdata/dem/SRTM90/tiff/",
                "http://download.esa.int/step/auxdata/dem/SRTM90/tiff/",
                "https://skywatch-auxdata.s3-us-west-2.amazonaws.com/dem/SRTM90/tiff/",
                "http://srtm.csi.cgiar.org/wp-content/uploads/files/srtm_5x5/TIFF/",
                "http://droppr.org/srtm/v4.1/6_5x5_TIFs/",
                current}) {
            assertEquals(current, SRTM3GeoTiffFile.usableUrl(old));
        }
        assertEquals("the user's own mirror", "https://mirror.example.org/srtm/",
                     SRTM3GeoTiffFile.usableUrl("https://mirror.example.org/srtm/"));
    }
}
