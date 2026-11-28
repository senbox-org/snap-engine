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
package org.esa.snap.dem.dataio;

import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.dataop.dem.ElevationFile;
import org.esa.snap.core.dataop.dem.ElevationModel;
import org.esa.snap.core.dataop.dem.ElevationModelDescriptor;
import org.esa.snap.core.dataop.dem.ElevationTile;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.dem.dataio.copernicus.CopernicusElevationModel;

import java.io.File;

/**
 * An in-memory Copernicus-style DEM: 2 x 180 one-degree tiles of {@link #TILE} pixels covering
 * lon -180..-178, lat -90..90, with computed heights and blocks of no-data (0, "sea").
 */
final class SyntheticCopernicusModel extends CopernicusElevationModel {

    static final int TILE = 100;
    static final float NO_DATA = 0f;

    SyntheticCopernicusModel(final Resampling resampling) {
        super(new Descriptor(), resampling);
    }

    /** Height of the DEM pixel (x, y) within tile (tx, ty), or {@link #NO_DATA}. */
    static float value(final int tx, final int ty, final int x, final int y) {
        final int gx = tx * TILE + x, gy = ty * TILE + y;
        if (((gx / 37) + (gy / 41)) % 5 == 0) {
            return NO_DATA;
        }
        return 100f + ((gx * 7 + gy * 13) % 1000) * 0.5f;
    }

    @Override
    protected ElevationFile createElevationFile(final CopernicusElevationModel model, final File localFile,
                                                final ProductReader reader) {
        throw new UnsupportedOperationException();
    }

    @Override
    protected void createElevationFile(final ElevationFile[][] elevationFiles, final int x, final int y,
                                       final File demInstallDir) {
        // same orientation as CopernicusElevationModel: file row 0 is the northernmost tile
        final int ty = NUM_Y_TILES - 1 - y;
        elevationFiles[x][ty] = new MemoryFile(this, new File(demInstallDir, "mem_" + x + "_" + y), x, ty);
    }

    @Override
    protected int getResolution() {
        return 30;
    }

    private static final class MemoryFile extends ElevationFile {
        private final CopernicusElevationModel model;
        private final int tx, ty;

        MemoryFile(final CopernicusElevationModel model, final File file, final int tx, final int ty) {
            super(file, null);
            this.model = model;
            this.tx = tx;
            this.ty = ty;
        }

        @Override
        protected boolean findLocalFile() {
            return true;
        }

        @Override
        protected void getLocalFile() {
            tile = new MemoryTile(tx, ty);
            model.updateCache(tile);
        }

        @Override
        protected Boolean getRemoteFile() {
            return Boolean.FALSE;
        }
    }

    private static final class MemoryTile implements ElevationTile {
        private final int tx, ty;
        private volatile boolean disposed;

        MemoryTile(final int tx, final int ty) {
            this.tx = tx;
            this.ty = ty;
        }

        @Override
        public float getSample(final int pixelX, final int pixelY) {
            return value(tx, ty, pixelX, pixelY);
        }

        @Override
        public void clearCache() {
        }

        @Override
        public void dispose() {
            disposed = true;
        }

        @Override
        public boolean isDisposed() {
            return disposed;
        }
    }

    private static final class Descriptor implements ElevationModelDescriptor {
        @Override public String getName() { return "Synthetic Copernicus"; }
        @Override public float getNoDataValue() { return NO_DATA; }
        @Override public int getRasterWidth() { return TILE; }
        @Override public int getRasterHeight() { return TILE; }
        @Override public int getTileWidthInDegrees() { return 1; }
        @Override public int getTileWidth() { return TILE; }
        @Override public int getNumXTiles() { return 2; }
        @Override public int getNumYTiles() { return 180; }
        @Override public ElevationModel createDem(Resampling resampling) { return null; }
        @Override public boolean canBeDownloaded() { return false; }
        @Override public File getDemInstallDir() { return new File(System.getProperty("java.io.tmpdir")); }
    }
}
