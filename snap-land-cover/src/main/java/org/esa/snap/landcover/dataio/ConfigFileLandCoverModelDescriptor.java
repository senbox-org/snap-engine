/*
 * Copyright (C) 2015 by Array Systems Computing Inc. http://www.array.ca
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

import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.core.util.PropertyMap;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public class ConfigFileLandCoverModelDescriptor extends AbstractLandCoverModelDescriptor {

    private final File[] fileList;
    private final boolean isUTM;
    private final boolean isFloat;

    private final static String LANDCOVER = "landcover";

    public ConfigFileLandCoverModelDescriptor(final PropertyMap configProp, final String key) {

        final String descriptorName = required(configProp, key);
        final String prefix = LANDCOVER + '.' + descriptorName;
        name = required(configProp, prefix + ".name");
        remotePath = configProp.getPropertyString(prefix + ".remotePath");
        NO_DATA_VALUE = parseNumber(configProp, prefix + ".nodatavalue");
        isUTM = configProp.getPropertyBool(prefix + ".utmIndexed");
        isFloat = configProp.getPropertyBool(prefix + ".floatData");
        final int numFiles = (int) parseNumber(configProp, prefix + ".file.num");
        if (numFiles <= 0) {
            throw new IllegalArgumentException("Land cover configuration " + prefix + ".file.num must be positive");
        }

        final List<File> fileArray = new ArrayList<>(numFiles);
        for (int i = 1; i <= numFiles; ++i) {
            final String filePath = configProp.getPropertyString(prefix + ".file." + i);
            if (filePath != null && !filePath.isEmpty()) {
                fileArray.add(new File(filePath));
            }
        }
        fileList = fileArray.toArray(new File[0]);

        final String colourIndex = configProp.getPropertyString(prefix + ".colourIndex");
        if (colourIndex != null && !colourIndex.isEmpty()) {
            //     colourIndexFile = new File(ResourceUtils.getResFolder(), "ColourIndex" + File.separator + colourIndex);
        }
    }

    private static String required(final PropertyMap configProp, final String key) {
        final String value = configProp.getPropertyString(key);
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException("Land cover configuration is missing " + key);
        }
        return value.trim();
    }

    private static double parseNumber(final PropertyMap configProp, final String key) {
        final String value = required(configProp, key);
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Land cover configuration " + key + " is not a number: " + value, e);
        }
    }

    @Override
    public LandCoverModel createLandCoverModel(Resampling resampling) throws IOException {
        return isUTM ? new FileLandCoverUTMModel(this, fileList, resampling) : new FileLandCoverModel(this, fileList, resampling);
    }

    @Override
    public int getDataType() {
        return isFloat ? ProductData.TYPE_FLOAT32 : super.getDataType();
    }
}
