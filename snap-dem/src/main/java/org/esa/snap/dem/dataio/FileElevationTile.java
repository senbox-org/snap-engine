/*
 * Copyright (C) 2016 by Array Systems Computing Inc. http://www.array.ca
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

import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.Product;
import eu.esa.snap.core.util.ProgressMonitorContext;
import org.esa.snap.engine_utilities.gpf.TileGeoreferencing;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReferenceArray;

class FileElevationTile {

    private static final int maxLines = 500;
    private final AtomicReferenceArray<float[]> lines;
    private final AtomicIntegerArray referenced;
    private final ArrayDeque<Integer> clock = new ArrayDeque<>(maxLines);
    private final Band band;
    private final int width;
    private Product product;
    private volatile boolean useDEMGravitationalModel;
    private volatile EarthGravitationalModel96 egm;
    private volatile boolean disposed = false;
    private final double noDataValue;
    private final float noDataFloat;

    public FileElevationTile(final Product product, final double noDataValue) throws IOException {
        this(product, noDataValue, true);
    }

    /**
     * @param applyEGM when true the EGM96 geoid is loaded here, so a missing or undownloadable geoid fails
     *                 construction instead of turning every later DEM lookup into NoData.
     */
    public FileElevationTile(final Product product, final double noDataValue, final boolean applyEGM) throws IOException {
        this.useDEMGravitationalModel = applyEGM;
        if (applyEGM) {
            this.egm = EarthGravitationalModel96.instance();
        }
        this.product = product;
        this.band = product.getBandAt(0);
        this.width = band.getRasterWidth();
        this.noDataValue = noDataValue;
        this.noDataFloat = (float) noDataValue;
        final int height = band.getRasterHeight();
        this.lines = new AtomicReferenceArray<>(height);
        this.referenced = new AtomicIntegerArray(height);
    }

    public float getSample(int pixelX, int pixelY) throws IOException {
        final float[] line = lines.get(pixelY);
        if (line != null) {
            if (referenced.get(pixelY) == 0) {
                referenced.lazySet(pixelY, 1);
            }
            return line[pixelX];
        }
        return loadLine(pixelY)[pixelX];
    }

    private synchronized float[] loadLine(final int pixelY) throws IOException {
        if (disposed) {
            throw new IOException("FileElevationTile has been disposed");
        }
        float[] line = lines.get(pixelY);
        if (line != null) {
            return line;
        }
        try {
            ProgressMonitorContext.checkCanceled();
            line = band.readPixels(0, pixelY, width, 1, new float[width],
                                   ProgressMonitorContext.getCurrentProgressMonitorOrDefault(ProgressMonitor.NULL));
            if (useDEMGravitationalModel) {
                addGravitationalModel(pixelY, line);
            }
        } catch (CancellationException e) {
            throw e;
        } catch (Exception e) {
            throw convertLineCacheException(e);
        }
        lines.set(pixelY, line);
        referenced.set(pixelY, 0);
        clock.addLast(pixelY);
        evictIfNeeded(pixelY);
        return line;
    }

    private void evictIfNeeded(final int justLoaded) {
        int steps = 2 * clock.size();
        while (clock.size() > maxLines && steps-- > 0) {
            final int candidate = clock.pollFirst();
            if (candidate == justLoaded || referenced.getAndSet(candidate, 0) != 0) {
                clock.addLast(candidate);
                continue;
            }
            lines.set(candidate, null);
        }
        while (clock.size() > maxLines) {
            final int candidate = clock.pollFirst();
            if (candidate == justLoaded) {
                clock.addLast(candidate);
                break;
            }
            referenced.set(candidate, 0);
            lines.set(candidate, null);
        }
    }

    public synchronized void dispose() {
        disposed = true;
        clearCache();
        if (product != null) {
            product.dispose();
            product = null;
        }
    }

    public synchronized void clearCache() {
        for (int i = 0; i < lines.length(); i++) {
            lines.set(i, null);
            referenced.set(i, 0);
        }
        clock.clear();
    }

    static int getMaxCachedLines() {
        return maxLines;
    }

    int getCachedLineCount() {
        int count = 0;
        for (int i = 0; i < lines.length(); i++) {
            if (lines.get(i) != null) {
                count++;
            }
        }
        return count;
    }

    private static IOException convertLineCacheException(Exception e) {
        if (e instanceof IOException) {
            return (IOException) e;
        }
        return new IOException(e.getMessage(), e);
    }

    public synchronized void applyEarthGravitionalModel(boolean flag) {
        if (flag && egm == null) {
            try {
                egm = EarthGravitationalModel96.instance();
            } catch (IOException e) {
                throw new IllegalStateException("Unable to load the EGM96 geoid: " + e.getMessage(), e);
            }
        }
        if (useDEMGravitationalModel != flag) {
            useDEMGravitationalModel = flag;
            clearCache();
        }
    }

    private void addGravitationalModel(final int index, final float[] line) throws Exception {
        final GeoPos geoPos = new GeoPos();
        final TileGeoreferencing tileGeoRef = new TileGeoreferencing(product, 0, index, line.length, 1);
        final double[][] v = GeoidWorkspace.get();
        for (int i = 0; i < line.length; i++) {
            final float val = line[i];
            if (!Float.isNaN(val) && val != noDataValue && val != noDataFloat) {
                tileGeoRef.getGeoPos(i, index, geoPos);
                if (geoPos.isValid()) {
                    line[i] = val + egm.getEGM(geoPos.lat, geoPos.lon, v);
                }
            }
        }
    }
}
