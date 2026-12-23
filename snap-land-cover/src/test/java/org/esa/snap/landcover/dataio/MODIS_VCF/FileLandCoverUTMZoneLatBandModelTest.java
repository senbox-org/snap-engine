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
package org.esa.snap.landcover.dataio.MODIS_VCF;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.landcover.LandCoverTestFiles;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class FileLandCoverUTMZoneLatBandModelTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    @STTM("SNAP-4411")
    public void testLatBands() {
        final double[] lats = {-80, -72.1, -32.1, -32, 0, 7.9, 8, 71.9, 72, 84, 84.1, -80.1, Double.NaN};
        final String expected = "CCHJNNPWXX   ";
        for (int i = 0; i < lats.length; i++) {
            assertEquals("lat " + lats[i], expected.charAt(i), FileLandCoverUTMZoneLatBandModel.getLatBand(lats[i]));
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testWaterIsNoDataAndPolesHaveNoCoverage() throws Exception {
        // (50, 10): band U, zone 32
        final File file = LandCoverTestFiles.writeTiff(tmp.newFile("MOD44B_V5_TRE.2010.VU3132.tif"), 4, 50, 10,
                ProductData.TYPE_UINT8, null, 80, 200);
        final FileLandCoverUTMZoneLatBandModel model = new FileLandCoverUTMZoneLatBandModel(
                new MODISVCFV5TRE2010ModelDescriptor(), new File[]{file}, Resampling.NEAREST_NEIGHBOUR);
        assertEquals("VU3132", model.getTileID('U', 32));
        assertEquals(80.0, model.getLandCover(new GeoPos(49.995, 10.005)), 0.0);
        assertEquals("water", 253.0, model.getLandCover(new GeoPos(49.995, 10.015)), 0.0);
        assertEquals("pole", 253.0, model.getLandCover(new GeoPos(89, 10)), 0.0);
        model.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testZonesArePlainBoxesOfLongitude() throws Exception {
        // UTM widens zones around Norway and Svalbard, the files do not
        assertEquals(32, FileLandCoverUTMZoneLatBandModel.getZone(10));
        assertEquals(31, FileLandCoverUTMZoneLatBandModel.getZone(4));
        assertEquals(1, FileLandCoverUTMZoneLatBandModel.getZone(-180));
        assertEquals(60, FileLandCoverUTMZoneLatBandModel.getZone(179.99));
        assertEquals(0, FileLandCoverUTMZoneLatBandModel.getZone(Double.NaN));

        // Svalbard: 78 N, 10 E, in UTM zone 33
        File file = LandCoverTestFiles.writeTiff(tmp.newFile("MOD44B_V5_TRE.2010.XW3132.tif"), 4, 78, 10,
                ProductData.TYPE_UINT8, null, 40);
        FileLandCoverUTMZoneLatBandModel model = new FileLandCoverUTMZoneLatBandModel(
                new MODISVCFV5TRE2010ModelDescriptor(), new File[]{file}, Resampling.NEAREST_NEIGHBOUR);
        assertEquals(40.0, model.getLandCover(new GeoPos(77.995, 10.005)), 0.0);
        model.dispose();

        file = LandCoverTestFiles.writeTiff(tmp.newFile("MOD44B_V5_TRE.2010.VU0102.tif"), 4, 50, -180,
                ProductData.TYPE_UINT8, null, 60);
        model = new FileLandCoverUTMZoneLatBandModel(
                new MODISVCFV5TRE2010ModelDescriptor(), new File[]{file}, Resampling.NEAREST_NEIGHBOUR);
        assertEquals(60.0, model.getLandCover(new GeoPos(49.995, -180)), 0.0);
        assertEquals("the same meridian", 60.0, model.getLandCover(new GeoPos(49.995, 180)), 0.0);
        model.dispose();
    }

    @Test(expected = IOException.class)
    @STTM("SNAP-4411")
    public void testUnexpectedFileName() throws Exception {
        new FileLandCoverUTMZoneLatBandModel(new MODISVCFV5TRE2010ModelDescriptor(),
                new File[]{new File("tree_cover.tif")}, Resampling.NEAREST_NEIGHBOUR);
    }

    @Test
    @STTM("SNAP-4411")
    public void testReadAfterDispose() throws Exception {
        final File file = LandCoverTestFiles.writeTiff(tmp.newFile("MOD44B_V5_TRE.2010.VU3132.tif"), 4, 50, 10,
                ProductData.TYPE_UINT8, null, 80);
        final FileLandCoverUTMZoneLatBandModel model = new FileLandCoverUTMZoneLatBandModel(
                new MODISVCFV5TRE2010ModelDescriptor(), new File[]{file}, Resampling.NEAREST_NEIGHBOUR);
        assertEquals(80.0, model.getLandCover(new GeoPos(49.995, 10.005)), 0.0);
        model.dispose();
        for (GeoPos pos : new GeoPos[]{new GeoPos(49.995, 10.005), new GeoPos(0, 0), new GeoPos(89, 10)}) {
            try {
                model.getLandCover(pos);
                fail("IOException expected at " + pos);
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("disposed"));
            }
        }
    }
}
