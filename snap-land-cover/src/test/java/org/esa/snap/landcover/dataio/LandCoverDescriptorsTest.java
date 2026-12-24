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
package org.esa.snap.landcover.dataio;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.ColorPaletteDef;
import org.esa.snap.core.datamodel.ImageInfo;
import org.esa.snap.core.datamodel.IndexCoding;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.landcover.dataio.AAFC.AESBEOS2018CropModelDescriptor;
import org.junit.Test;

import java.awt.Color;
import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import static org.junit.Assert.*;

public class LandCoverDescriptorsTest {

    @Test
    @STTM("SNAP-4411")
    public void testAllDescriptors() throws Exception {
        final LandCoverModelDescriptor[] descriptors = LandCoverModelRegistry.getInstance().getAllDescriptors();
        // one that can't be loaded is only logged
        final Set<String> registered = new HashSet<>();
        for (URL url : Collections.list(getClass().getClassLoader().getResources(
                "META-INF/services/" + LandCoverModelDescriptor.class.getName()))) {
            try (BufferedReader in = new BufferedReader(new InputStreamReader(url.openStream(), StandardCharsets.UTF_8))) {
                in.lines().map(line -> line.replaceAll("#.*", "").trim()).filter(line -> !line.isEmpty()).forEach(registered::add);
            }
        }
        final Set<String> loaded = new HashSet<>();
        for (LandCoverModelDescriptor d : descriptors) {
            loaded.add(d.getClass().getName());
        }
        assertTrue("found " + registered.size(), registered.size() >= 29);
        assertEquals(registered, loaded);
        final Set<String> names = new HashSet<>();
        final Set<String> codingNames = new HashSet<>();
        for (LandCoverModelDescriptor d : descriptors) {
            final String name = d.getName();
            assertTrue("duplicate name " + name, names.add(name.toLowerCase(Locale.ROOT)));
            assertSame(d, LandCoverModelRegistry.getInstance().getDescriptor(name.toUpperCase(Locale.ROOT)));
            assertEquals(name, "https", d.getArchiveUrl().getProtocol());

            final ImageInfo imageInfo = d.getImageInfo();   // before getIndexCoding
            final IndexCoding coding = d.getIndexCoding();
            assertEquals(name, coding == null, imageInfo == null);
            if (coding != null) {
                assertTrue("duplicate coding " + coding.getName(), codingNames.add(coding.getName()));
                assertEquals(name, coding.getIndexNames().length, imageInfo.getColorPaletteDef().getNumPoints());
            }
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testCropLegend() {
        final IndexCoding coding = new AESBEOS2018CropModelDescriptor().getIndexCoding();
        final Set<Integer> codes = new HashSet<>();
        for (String index : coding.getIndexNames()) {
            codes.add(coding.getIndexValue(index));
        }
        // found in the 2018 Prince Edward Island file
        assertTrue(codes.containsAll(Arrays.asList(35, 142, 145, 146, 177, 179, 182, 183, 185, 188, 190, 192)));
        assertNotNull(coding.getIndex("177 Potatoes"));
        assertNotNull(coding.getIndex("60 Forest fire/burnt area"));
        assertFalse("0 is the background", codes.contains(0));

        // the official colours; winter and spring wheat used to be swapped
        for (ColorPaletteDef.Point p : new AESBEOS2018CropModelDescriptor().getImageInfo().getColorPaletteDef().getPoints()) {
            if (p.getSample() == 145) {
                assertEquals(new Color(128, 151, 105), p.getColor());
            } else if (p.getSample() == 146) {
                assertEquals(new Color(146, 165, 91), p.getColor());
            }
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testAnnualCropInventories() throws Exception {
        for (int year = 2009; year <= 2025; year++) {
            final LandCoverModelDescriptor d = LandCoverModelRegistry.getInstance().getDescriptor("AAFC Canada " + year + (year <= 2010 ? " Prairies Crop" : " Crop"));
            assertNotNull("" + year, d);
            assertArrayEquals(new double[]{0}, d.getInvalidValues(), 0.0);
            if (year < 2019 && year != 2012) {
                continue;
            }
            assertEquals("https://step.esa.int/auxdata/landcover/AAFC/AESB_EOS_Crop_" + year + '/', d.getArchiveUrl().toString());
            assertTrue(d.installFiles());
            assertEquals("AAFC Crop Index", d.getGrouping());
            final FileLandCoverModel model = (FileLandCoverModel) d.createLandCoverModel(Resampling.NEAREST_NEIGHBOUR);
            assertEquals(year == 2012 ? 9 : year < 2022 ? 10 : 11, model.fileList.length);   // no NL in 2012, Yukon from 2022
            final Set<String> provinces = new HashSet<>();
            for (File f : model.fileList) {
                provinces.add(f.getName().split("_")[2]);
                assertTrue(f.getName(), f.getName().matches("aci_" + year + "_[a-z]{2}_v\\d\\.zip"));
                assertEquals(d.getInstallDir(), f.getParentFile());
            }
            final Set<String> expected = new HashSet<>(Arrays.asList("ab", "bc", "mb", "nb", "ns", "on", "pe", "qc", "sk"));
            if (year != 2012) {
                expected.add("nl");
            }
            if (year >= 2022) {
                expected.add("yt");
            }
            assertEquals("" + year, expected, provinces);
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testSoil90m() throws Exception {
        for (String name : new String[]{"Sand", "Clay"}) {
            final LandCoverModelDescriptor d = LandCoverModelRegistry.getInstance().getDescriptor("AAFC Canada " + name + " Pct 90m");
            assertEquals("percent", d.getUnit());
            assertArrayEquals("255 is no mineral texture, not 255 %", new double[]{255}, d.getInvalidValues(), 0.0);
            assertEquals(ProductData.TYPE_FLOAT32, d.getDataType());
            assertTrue(d.installFiles());
            final FileLandCoverModel model = (FileLandCoverModel) d.createLandCoverModel(Resampling.NEAREST_NEIGHBOUR);
            assertEquals("AAFC_Canada_" + name.toUpperCase(Locale.ROOT) + "_0-5cm_90m_pct.zip", model.fileList[0].getName());
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testFactoryResampling() {
        final LandCoverModelDescriptor classes = LandCoverModelRegistry.getInstance().getDescriptor("GLC2000");
        final LandCoverModelDescriptor percent = LandCoverModelRegistry.getInstance().getDescriptor("AAFC Canada Sand Pct");
        assertSame(Resampling.NEAREST_NEIGHBOUR, LandCoverFactory.createResampling(classes, "BILINEAR_INTERPOLATION"));
        assertSame(Resampling.BILINEAR_INTERPOLATION, LandCoverFactory.createResampling(percent, "BILINEAR_INTERPOLATION"));
        assertSame(Resampling.NEAREST_NEIGHBOUR, LandCoverFactory.createResampling(percent, null));
        try {
            LandCoverFactory.createResampling(classes, "nonsense");
            fail("OperatorException expected");
        } catch (OperatorException expected) {
            assertTrue(expected.getMessage().contains("nonsense"));
        }
    }
}
