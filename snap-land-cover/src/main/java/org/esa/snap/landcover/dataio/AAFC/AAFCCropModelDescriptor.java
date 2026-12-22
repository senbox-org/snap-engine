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

import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.core.util.ResourceInstaller;
import org.esa.snap.engine_utilities.util.Settings;
import org.esa.snap.landcover.dataio.AbstractLandCoverModelDescriptor;
import org.esa.snap.landcover.dataio.LandCoverModel;

import java.io.File;
import java.io.IOException;

/**
 * Base of the AAFC crop maps. They are byte rasters without a declared no-data value whose background is 0,
 * which is not a class of the legend.
 */
public abstract class AAFCCropModelDescriptor extends AbstractLandCoverModelDescriptor {

    private static final double[] BACKGROUND = {0};

    private final File[] provinceFiles;

    /** for the maps that set up their own files */
    protected AAFCCropModelDescriptor() {
        provinceFiles = null;
    }

    /**
     * An annual crop inventory with one archive per province, named as published by AAFC.
     *
     * @param year      the year of the inventory
     * @param provinces the province and file version of each archive, e.g. "ab_v4" for aci_2019_ab_v4.zip
     */
    protected AAFCCropModelDescriptor(final int year, final String... provinces) {
        final String folder = "AESB_EOS_Crop_" + year;
        name = "AAFC Canada " + year + " Crop";
        remotePath = "https://step.esa.int/auxdata/landcover/AAFC/" + folder + '/';
        installDir = new File(Settings.instance().getAuxDataFolder().getAbsolutePath(),
                "LandCover" + File.separator + "AAFC" + File.separator + folder);
        colourIndexFile = ResourceInstaller.findModuleCodeBasePath(AAFCCropModelDescriptor.class)
                .resolve("org/esa/snap/landcover/auxdata/aafc/aafc_crop_index.col");
        provinceFiles = new File[provinces.length];
        for (int i = 0; i < provinces.length; i++) {
            provinceFiles[i] = new File(installDir, "aci_" + year + '_' + provinces[i] + ".zip");
        }
    }

    @Override
    public double[] getInvalidValues() {
        return BACKGROUND.clone();
    }

    @Override
    public synchronized boolean installFiles() {
        if (provinceFiles == null) {
            return super.installFiles();
        }
        isInstalled = true;   // each archive is downloaded when a position needs it
        return true;
    }

    @Override
    public LandCoverModel createLandCoverModel(final Resampling resampling) throws IOException {
        return new FileLandCoverProvincialModel(this, provinceFiles.clone(), resampling);
    }

    @Override
    public String getGrouping() {
        return "AAFC Crop Index";
    }
}
