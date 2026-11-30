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

/**
 * Per-thread 4x4 workspace for the convenience {@link GeoidModel#getEGM(double, double)}, so that it does
 * not allocate per call. Only valid during one getEGM call on the calling thread.
 */
final class GeoidWorkspace {

    private static final ThreadLocal<double[][]> WORKSPACE = ThreadLocal.withInitial(() -> new double[4][4]);

    private GeoidWorkspace() {
    }

    static double[][] get() {
        return WORKSPACE.get();
    }
}
