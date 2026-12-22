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

import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.resamp.Resampling;

import java.io.File;
import java.io.IOException;

/**
 * A land cover read from a user's file. By default the output is float with no-data -9999; after
 * {@link #readFileProperties()} it takes the file's data type and no-data value, when the file declares one. A file with
 * a scaling is read as its physical values: always float, with the scaled no-data value.
 */
public class FileLandCoverModelDescriptor extends AbstractLandCoverModelDescriptor {

    private static final double DEFAULT_NO_DATA_VALUE = -9999d;

    private final File file;
    private int dataType = ProductData.TYPE_FLOAT32;
    private boolean integerFile = false;

    public FileLandCoverModelDescriptor(final File file) {
        remotePath = null;
        name = file.getName();
        this.file = file;
        NO_DATA_VALUE = DEFAULT_NO_DATA_VALUE;
    }

    public File getFile() {
        return file;
    }

    /**
     * Opens the file to take its data type and no-data value. A file without a no-data value keeps the float
     * output and -9999.
     *
     * @throws IOException if the file cannot be read, has no band or no geocoding
     */
    public void readFileProperties() throws IOException {
        if (!file.isFile()) {
            throw new IOException("Land cover file not found: " + file);
        }
        final Product product = FileLandCoverModel.createDefaultReader(file).readProductNodes(file, null);
        if (product == null) {
            throw new IOException("Unable to read land cover file " + file);
        }
        try {
            if (product.getNumBands() == 0) {
                throw new IOException("No band in land cover file " + file);
            }
            if (product.getSceneGeoCoding() == null || !product.getSceneGeoCoding().canGetPixelPos()) {
                throw new IOException("Land cover file " + file + " is not georeferenced");
            }
            final Band band = product.getBandAt(0);
            final boolean scaled = band.isScalingApplied();
            integerFile = !scaled && band.getDataType() < ProductData.TYPE_FLOAT32;
            if (scaled) {
                final double value = band.isNoDataValueUsed() ? (float) band.getGeophysicalNoDataValue() : Double.NaN;
                dataType = ProductData.TYPE_FLOAT32;
                NO_DATA_VALUE = Double.isNaN(value) || Double.isInfinite(value) ? DEFAULT_NO_DATA_VALUE : value;
            } else if (band.isNoDataValueUsed() && isRepresentable(band.getNoDataValue(), band.getDataType())) {
                dataType = band.getDataType();
                NO_DATA_VALUE = band.getNoDataValue();
            } else {
                dataType = ProductData.TYPE_FLOAT32;
                NO_DATA_VALUE = DEFAULT_NO_DATA_VALUE;
            }
        } finally {
            product.dispose();
        }
    }

    /** e.g. a byte file may declare -9999 */
    private static boolean isRepresentable(final double value, final int dataType) {
        final ProductData data = ProductData.createInstance(dataType, 1);
        data.setElemDouble(value);
        return Double.compare(data.getElemDouble(), value) == 0 ||
                dataType == ProductData.TYPE_FLOAT32 && Float.compare((float) value, data.getElemFloat()) == 0;
    }

    /** integer files hold class codes: they are read with nearest neighbour, whatever the resampling asked for */
    @Override
    public LandCoverModel createLandCoverModel(Resampling resampling) throws IOException {
        return new FileLandCoverModel(this, new File[]{file}, integerFile ? Resampling.NEAREST_NEIGHBOUR : resampling);
    }

    @Override
    public int getDataType() {
        return dataType;
    }

    @Override
    public boolean isInstalled() {
        return true;
    }
}
