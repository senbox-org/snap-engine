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
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.runtime.Config;

import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReferenceArray;

public class BaseElevationTile implements ElevationTile {

    protected final ElevationModel demModel;
    protected volatile Product product;
    private final Band band;
    private int bandWidth;
    private int bandHeight;
    protected final float noDataValue;
    private volatile AtomicReferenceArray<float[]> lines;
    private final boolean useDEMGravitationalModel;
    private volatile boolean disposed;
    // Failed reads of one line's data. After MAX_READ_FAILURES that line (only) is served as no-data instead of
    // being read, and failing, again for every sample; the tile's other lines are unaffected.
    static final int MAX_READ_FAILURES = 3;
    private volatile AtomicIntegerArray lineReadFailures;
    private final AtomicBoolean unreadableLineLogged = new AtomicBoolean();
    // A geoid that failed to load says nothing about this tile's data, so it never marks lines unreadable. Its
    // failure is rethrown without reading the line again until GEOID_RETRY_NANOS have passed; the geoid models
    // bound their own load attempts.
    static final long GEOID_RETRY_NANOS = TimeUnit.MINUTES.toNanos(1);
    private volatile Exception geoidFailure;
    private volatile long geoidFailureNanos;

    public BaseElevationTile(final ElevationModel demModel, final Product product) {
        this.demModel = demModel;
        this.product = product;
        this.band = product.getBandAt(0);
        this.bandWidth = band.getRasterWidth();
        this.bandHeight = band.getRasterHeight();
        noDataValue = demModel.getDescriptor().getNoDataValue();
        lines = new AtomicReferenceArray<>(bandHeight + 1);
        lineReadFailures = new AtomicIntegerArray(bandHeight + 1);
        useDEMGravitationalModel = Config.instance().preferences().getBoolean("snap.useDEMGravitationalModel", true);
        //System.out.println("Dem Tile "+product.getName());
    }

    public synchronized void setWidth(int newWidth) {
        this.bandWidth = newWidth;
    }

    public synchronized void setHeight(int newHeight) {
        this.bandHeight = newHeight;
        if (newHeight + 1 > lines.length()) {
            lines = new AtomicReferenceArray<>(newHeight + 1);
        }
        if (newHeight + 1 > lineReadFailures.length()) {
            lineReadFailures = new AtomicIntegerArray(newHeight + 1);
        }
    }

    public final void clearCache() {
        lines = new AtomicReferenceArray<>(bandHeight + 1);
    }

    public final float getSample(final int pixelX, final int pixelY) throws Exception {
        final AtomicReferenceArray<float[]> arr = lines;
        if (arr == null) {
            throw new IllegalStateException("Elevation tile has been disposed");
        }
        final float[] line = arr.get(pixelY);
        if (line != null) {
            return line[pixelX];
        }
        return loadLine(arr, pixelY)[pixelX];
    }

    private float[] loadLine(final AtomicReferenceArray<float[]> arr, final int pixelY) throws Exception {
        if (band.getProductReader() != null) {
            synchronized (this) {
                return loadLineLocked(arr, pixelY);
            }
        }
        return loadLineLocked(arr, pixelY);
    }

    private float[] loadLineLocked(final AtomicReferenceArray<float[]> arr, final int pixelY) throws Exception {
        if (disposed) {
            throw new IllegalStateException("Elevation tile has been disposed");
        }
        float[] line = arr.get(pixelY);
        if (line != null) {
            return line;
        }
        // check only when a line has to be read, not per sample
        ProgressMonitorContext.checkCanceled();
        final Exception geoidFailed = geoidFailure;
        if (useDEMGravitationalModel && geoidFailed != null
                && System.nanoTime() - geoidFailureNanos < getGeoidRetryNanos()) {
            throw geoidFailed;
        }
        final AtomicIntegerArray failures = lineReadFailures;
        final boolean lineUnreadable = pixelY < failures.length() && failures.get(pixelY) >= MAX_READ_FAILURES;
        if (lineUnreadable) {
            line = new float[bandWidth];
            Arrays.fill(line, noDataValue);
        } else {
            try {
                line = band.readPixels(0, pixelY, bandWidth, 1, new float[bandWidth],
                                       ProgressMonitorContext.getCurrentProgressMonitorOrDefault(ProgressMonitor.NULL));
            } catch (CancellationException e) {
                throw e;
            } catch (Exception e) {
                if (!disposed && pixelY < failures.length()
                        && failures.incrementAndGet(pixelY) >= MAX_READ_FAILURES
                        && unreadableLineLogged.compareAndSet(false, true)) {
                    SystemUtils.LOG.warning("Elevation tile " + (product != null ? product.getName() : "")
                                                    + ": line " + pixelY + " failed to read " + MAX_READ_FAILURES
                                                    + " times and reads as no-data from now on (further lines are"
                                                    + " not reported): " + e);
                }
                throw e;
            }
            if (useDEMGravitationalModel) {
                try {
                    addGravitationalModel(pixelY, line);
                    geoidFailure = null;
                } catch (CancellationException e) {
                    throw e;
                } catch (Exception e) {
                    if (!disposed) {
                        geoidFailureNanos = System.nanoTime();
                        geoidFailure = e;
                    }
                    throw e;
                }
            }
        }
        if (disposed) {
            throw new IllegalStateException("Elevation tile has been disposed");
        }
        arr.set(pixelY, line);
        return line;
    }

    public void dispose() {
        // Marked first without blocking on loadLine(): BaseElevationModel discards and repeats any
        // read whose tile reports disposed afterwards, and updateCache() must not stall on in-flight I/O.
        disposed = true;
        lines = null;
        final Product p = product;
        if (p != null) {
            product = null;
            p.dispose();
        }
    }

    @Override
    public boolean isDisposed() {
        return disposed;
    }

    /**
     * @return how long a geoid failure is rethrown without reading the line again
     */
    protected long getGeoidRetryNanos() {
        return GEOID_RETRY_NANOS;
    }

    protected void addGravitationalModel(final int index, final float[] line) throws Exception {
    }
}
