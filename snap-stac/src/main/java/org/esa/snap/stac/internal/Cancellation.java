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
package org.esa.snap.stac.internal;

import eu.esa.snap.core.util.ProgressMonitorContext;

import java.util.concurrent.CancellationException;

/**
 * Cancellation of requests by the user, through the current {@link ProgressMonitorContext}. An interrupted thread is not
 * a cancellation here: the callers handle it.
 */
public final class Cancellation {

    private static final long CHECK_INTERVAL_MS = 200;

    private Cancellation() {
    }

    /** @throws CancellationException if the current progress monitor is cancelled */
    public static void check(final String what) {
        if (ProgressMonitorContext.getCurrentProgressMonitor().isCanceled()) {
            throw new CancellationException(what + " cancelled");
        }
    }

    /** waits before another attempt; a cancellation ends the wait with a {@link CancellationException} */
    public static void sleep(final long ms, final String what) throws InterruptedException {
        final long end = System.nanoTime() + ms * 1_000_000;
        check(what);
        for (long left = ms; left > 0; left = (end - System.nanoTime()) / 1_000_000) {
            Thread.sleep(Math.min(left, CHECK_INTERVAL_MS));
            check(what);
        }
    }
}
