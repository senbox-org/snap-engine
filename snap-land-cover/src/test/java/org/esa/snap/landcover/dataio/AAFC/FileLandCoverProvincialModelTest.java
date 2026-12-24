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
package org.esa.snap.landcover.dataio.AAFC;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.landcover.LandCoverTestFiles;
import org.esa.snap.landcover.dataio.AAFC.FileLandCoverProvincialModel.Province;
import org.esa.snap.landcover.dataio.FileLandCoverModelDescriptor;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

public class FileLandCoverProvincialModelTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    @STTM("SNAP-4411")
    public void testProvinceOfFile() {
        assertEquals(Province.AB, FileLandCoverProvincialModel.getProvinceOfFile("AAFC_2014_CI_AB_30m_v1_TIF.zip"));
        assertEquals(Province.NL, FileLandCoverProvincialModel.getProvinceOfFile("ACGEO_2015_CI_NFL_30m_v2_TIF.zip"));
        assertEquals(Province.PE, FileLandCoverProvincialModel.getProvinceOfFile("ci_2016_pei_30m_v1.zip"));
        assertEquals(Province.ON, FileLandCoverProvincialModel.getProvinceOfFile("aci_2018_on.zip"));
        assertNull(FileLandCoverProvincialModel.getProvinceOfFile("canada.zip"));
    }

    @Test
    @STTM("SNAP-4411")
    public void testCandidatesNearBorders() {
        // western Quebec: used to try Ontario and New Brunswick only
        assertTrue(FileLandCoverProvincialModel.getCandidateProvinces(48.3, -79.0).contains(Province.QC));
        // eastern New Brunswick: used to try Prince Edward Island and Nova Scotia only
        assertTrue(FileLandCoverProvincialModel.getCandidateProvinces(46.1, -64.5).contains(Province.NB));
        assertTrue(FileLandCoverProvincialModel.getCandidateProvinces(48.0, 11.0).isEmpty());
    }

    @Test
    @STTM("SNAP-4411")
    public void testFallsThroughToTheProvinceWithData() throws Exception {
        // both files cover the position; the Ontario one has no data there
        final File on = LandCoverTestFiles.writeTiff(tmp.newFile("lc_on.tif"), 10, 48.35, -79.05, ProductData.TYPE_UINT8, 0.0, 0);
        final File qc = LandCoverTestFiles.writeTiff(tmp.newFile("lc_qc.tif"), 10, 48.35, -79.05, ProductData.TYPE_UINT8, 0.0, 147);
        final FileLandCoverProvincialModel model = new FileLandCoverProvincialModel(
                new FileLandCoverModelDescriptor(on), new File[]{on, qc}, Resampling.NEAREST_NEIGHBOUR);
        assertEquals(147.0, model.getLandCover(new GeoPos(48.3, -79.0)), 0.0);
        assertEquals(-9999.0, model.getLandCover(new GeoPos(48.0, 11.0)), 0.0);
        model.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testEachProvinceUsesItsOwnPixelPosition() throws Exception {
        // the Quebec file has another grid: column 30 holds 147, its other columns 1
        final File on = LandCoverTestFiles.writeTiff(tmp.newFile("lc_on.tif"), 10, 48.35, -79.05, ProductData.TYPE_UINT8, 0.0, 0);
        final double[] columns = new double[40];
        java.util.Arrays.fill(columns, 1);
        columns[30] = 147;
        final File qc = LandCoverTestFiles.writeTiff(tmp.newFile("lc_qc.tif"), 40, 48.6, -79.3, ProductData.TYPE_UINT8, 0.0, columns);
        final FileLandCoverProvincialModel model = new FileLandCoverProvincialModel(
                new FileLandCoverModelDescriptor(on), new File[]{on, qc}, Resampling.NEAREST_NEIGHBOUR);
        assertEquals(147.0, model.getLandCover(new GeoPos(48.295, -78.995)), 0.0);
        model.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testFileOfAnUnknownProvince() throws Exception {
        final File file = new File(tmp.getRoot(), "canada.tif");
        try {
            new FileLandCoverProvincialModel(new FileLandCoverModelDescriptor(file), new File[]{file},
                    Resampling.NEAREST_NEIGHBOUR);
            fail("IOException expected");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("canada.tif"));
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testDisposeBeforeUse() throws Exception {
        final File on = new File(tmp.getRoot(), "lc_on.tif");
        new FileLandCoverProvincialModel(new FileLandCoverModelDescriptor(on), new File[]{on},
                Resampling.NEAREST_NEIGHBOUR).dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testYukon() {
        assertEquals(Province.YT, FileLandCoverProvincialModel.getProvinceOfFile("aci_2025_yt_v1.zip"));
        assertTrue(FileLandCoverProvincialModel.getCandidateProvinces(60.8, -135.5).contains(Province.YT));
    }

    @Test
    @STTM("SNAP-4411")
    public void testCropMapIsReadInsteadOfItsConfidence() throws Exception {
        // the archives of 2025 list the confidence raster first
        final File confidence = LandCoverTestFiles.writeTiff(tmp.newFile("aci_2025_on_confidence_v1.tif"), 10, 48.35, -79.05,
                ProductData.TYPE_UINT8, null, 88);
        final File map = LandCoverTestFiles.writeTiff(tmp.newFile("aci_2025_on_v1.tif"), 10, 48.35, -79.05,
                ProductData.TYPE_UINT8, null, 147);
        final File zip = zip("aci_2025_on_v1.zip", confidence, map);
        assertEquals("aci_2025_on_v1.tif", AAFCCropArchiveReader.findCropMap(zip));

        final FileLandCoverProvincialModel model = new FileLandCoverProvincialModel(
                new AESBEOS2025CropModelDescriptor(), new File[]{zip}, Resampling.NEAREST_NEIGHBOUR);
        assertEquals(147.0, model.getLandCover(new GeoPos(48.3, -79.0)), 0.0);
        model.dispose();
        assertTrue("archive still open", zip.delete());
    }

    @Test
    @STTM("SNAP-4411")
    public void testArchiveWithOneRaster() throws Exception {
        final File map = LandCoverTestFiles.writeTiff(tmp.newFile("anything.tif"), 10, 48.35, -79.05,
                ProductData.TYPE_UINT8, null, 147);
        final File zip = zip("aci_2018_on.zip", map);
        assertNull(AAFCCropArchiveReader.findCropMap(zip));
        final FileLandCoverProvincialModel model = new FileLandCoverProvincialModel(
                new AESBEOS2018CropModelDescriptor(), new File[]{zip}, Resampling.NEAREST_NEIGHBOUR);
        assertEquals(147.0, model.getLandCover(new GeoPos(48.3, -79.0)), 0.0);
        model.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testArchiveWithoutCropMap() throws Exception {
        final File confidence = LandCoverTestFiles.writeTiff(tmp.newFile("aci_2025_on_confidence_v1.tif"), 10, 48.35, -79.05,
                ProductData.TYPE_UINT8, null, 88);
        try {
            AAFCCropArchiveReader.findCropMap(zip("aci_2025_on_v1.zip", confidence));
            fail("IOException expected");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("confidence"));
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testUndeclaredBackgroundIsNoData() throws Exception {
        // 0 is not declared as no-data in the AAFC files; it must not hide the neighbouring province
        final File on = zip("aci_2024_on_v2.zip", LandCoverTestFiles.writeTiff(tmp.newFile("on.tif"), 10, 48.35, -79.05,
                ProductData.TYPE_UINT8, null, 0));
        final File qc = zip("aci_2024_qc_v3.zip", LandCoverTestFiles.writeTiff(tmp.newFile("qc.tif"), 10, 48.35, -79.05,
                ProductData.TYPE_UINT8, null, 147));
        final AESBEOS2024CropModelDescriptor descriptor = new AESBEOS2024CropModelDescriptor();
        FileLandCoverProvincialModel model = new FileLandCoverProvincialModel(descriptor, new File[]{on, qc}, Resampling.NEAREST_NEIGHBOUR);
        assertEquals(147.0, model.getLandCover(new GeoPos(48.3, -79.0)), 0.0);
        model.dispose();
        model = new FileLandCoverProvincialModel(descriptor, new File[]{on}, Resampling.NEAREST_NEIGHBOUR);
        assertEquals(-9999.0, model.getLandCover(new GeoPos(48.3, -79.0)), 0.0);
        model.dispose();
    }

    private File zip(final String name, final File... files) throws IOException {
        final File zip = new File(tmp.getRoot(), name);
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(zip))) {
            for (File f : files) {
                out.putNextEntry(new ZipEntry(f.getName()));
                Files.copy(f.toPath(), out);
                out.closeEntry();
            }
        }
        return zip;
    }

    @Test
    @STTM("SNAP-4411")
    public void testAProvinceThatFailsDoesNotHideTheOthers() throws Exception {
        final GeoPos pos = new GeoPos(48.3, -79.0);
        assertEquals("tried first", Province.ON, FileLandCoverProvincialModel.getCandidateProvinces(pos.lat, pos.lon).get(0));
        final File on = tmp.newFile("lc_on.tif");
        Files.write(on.toPath(), new byte[]{1, 2, 3});
        final File qc = LandCoverTestFiles.writeTiff(tmp.newFile("lc_qc.tif"), 10, 48.35, -79.05, ProductData.TYPE_UINT8, 0.0, 147, 0);
        final FileLandCoverProvincialModel model = new FileLandCoverProvincialModel(
                new FileLandCoverModelDescriptor(on), new File[]{on, qc}, Resampling.NEAREST_NEIGHBOUR);
        // even columns have data in Quebec
        assertEquals(147.0, model.getLandCover(new GeoPos(48.295, -79.005)), 0.0);
        try {
            model.getLandCover(new GeoPos(48.295, -78.995));
            fail("no data in Quebec: the unreadable Ontario file may have it");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("lc_on.tif"));
        }
        model.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testReadAfterDispose() throws Exception {
        final File qc = LandCoverTestFiles.writeTiff(tmp.newFile("lc_qc.tif"), 10, 48.35, -79.05, ProductData.TYPE_UINT8, 0.0, 147);
        final FileLandCoverProvincialModel model = new FileLandCoverProvincialModel(
                new FileLandCoverModelDescriptor(qc), new File[]{qc}, Resampling.NEAREST_NEIGHBOUR);
        assertEquals(147.0, model.getLandCover(new GeoPos(48.3, -79.0)), 0.0);
        model.dispose();
        for (GeoPos pos : new GeoPos[]{new GeoPos(48.3, -79.0), new GeoPos(48.0, 11.0)}) {
            try {
                model.getLandCover(pos);
                fail("IOException expected at " + pos);
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("disposed"));
            }
        }
        assertTrue("the file is closed", qc.delete());
    }
}
