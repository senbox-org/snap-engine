/*
 * Copyright (C) 2014 by Array Systems Computing Inc. http://www.array.ca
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
package org.esa.snap.core.dataop.dem;

import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import eu.esa.snap.core.util.ProgressMonitorContext;
import org.esa.snap.runtime.Config;

public class BaseElevationTile implements ElevationTile {

    protected final ElevationModel demModel;
    protected Product product;
    private final Band band;
    private int bandWidth;
    private int bandHeight;
    protected final float noDataValue;
    private float[][] objectArray;
    private final boolean useDEMGravitationalModel;
    private volatile boolean disposed;

    public BaseElevationTile(final ElevationModel demModel, final Product product) {
        this.demModel = demModel;
        this.product = product;
        this.band = product.getBandAt(0);
        this.bandWidth = band.getRasterWidth();
        this.bandHeight = band.getRasterHeight();
        noDataValue = demModel.getDescriptor().getNoDataValue();
        objectArray = new float[bandHeight + 1][];
        useDEMGravitationalModel = Config.instance().preferences().getBoolean("snap.useDEMGravitationalModel", true);
        //System.out.println("Dem Tile "+product.getName());
    }
    public void setWidth(int newWidth){
        this.bandWidth = newWidth;
    }
    public void setHeight(int newHeight){
        this.bandHeight = newHeight;
    }

    public final void clearCache() {
        objectArray = null;
    }

    public final float getSample(final int pixelX, final int pixelY) throws Exception {
        // one read of the field: a concurrent clearCache() must not null it between the check and the use
        float[][] lines = objectArray;
        if (lines == null) {
            lines = new float[bandHeight + 1][];
            objectArray = lines;
        }

        float[] line = lines[pixelY];
        if (line == null) {
            // check only when a line has to be read, not per sample
            ProgressMonitorContext.checkCanceled();
            line = band.readPixels(0, pixelY, bandWidth, 1, new float[bandWidth], ProgressMonitorContext.getCurrentProgressMonitorOrDefault(ProgressMonitor.NULL));
            if (useDEMGravitationalModel) {
                addGravitationalModel(pixelY, line);
            }
            lines[pixelY] = line;
        }
        return line[pixelX];
    }

    public void dispose() {
        // Marked first: BaseElevationModel re-reads any sample whose tile reports disposed after the
        // read, so a read that overlaps the teardown below must already see the flag when it finishes.
        disposed = true;
        clearCache();
        if (product != null) {
            product.dispose();
            product = null;
        }
    }

    @Override
    public boolean isDisposed() {
        return disposed;
    }

    protected void addGravitationalModel(final int index, final float[] line) throws Exception {
    }
}
