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

import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.engine_utilities.util.Settings;
import org.esa.snap.landcover.dataio.AbstractLandCoverModelDescriptor;
import org.esa.snap.landcover.dataio.FileLandCoverModel;
import org.esa.snap.landcover.dataio.LandCoverModel;

import java.io.File;
import java.io.IOException;

/**
 * Clay percentage at 0-5 cm depth from the AAFC gridded Soil Landscapes of Canada (90 m), which covers the agricultural
 * areas of all provinces. Soils without a mineral texture (peat, forest litter) are no-data.
 */
public class AAFCClay90mModelDescriptor extends AbstractLandCoverModelDescriptor {

    public static final String NAME = "AAFC Canada Clay Pct 90m";

    private static final File INSTALL_DIR = new File(Settings.instance().getAuxDataFolder().getAbsolutePath(),
            "LandCover" + File.separator + "AAFC");
    private static final File file = new File(INSTALL_DIR, "AAFC_Canada_CLAY_0-5cm_90m_pct.zip");

    public AAFCClay90mModelDescriptor() {
        remotePath = "https://step.esa.int/auxdata/landcover/AAFC/";
        name = NAME;
        installDir = INSTALL_DIR;
        NO_DATA_VALUE = -9999d;
        unit = "percent";
    }

    @Override
    public synchronized boolean installFiles() {
        isInstalled = true;   // the archive is downloaded when it is first needed
        return true;
    }

    @Override
    public LandCoverModel createLandCoverModel(final Resampling resampling) throws IOException {
        return new FileLandCoverModel(this, new File[]{file}, resampling);
    }

    /** 255 is the files' no-data value; also declared in their GeoTIFF tags */
    @Override
    public double[] getInvalidValues() {
        return new double[]{255};
    }

    @Override
    public int getDataType() {
        return ProductData.TYPE_FLOAT32;
    }
}
