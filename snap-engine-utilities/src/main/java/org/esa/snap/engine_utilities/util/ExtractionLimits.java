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
package org.esa.snap.engine_utilities.util;

import java.io.IOException;

/**
 * Budget for extracting one archive, protecting against archive bombs. One instance per extraction; not thread-safe.
 * <p>
 * Defaults can be changed with the system properties {@value #MAX_BYTES_PROPERTY} and {@value #MAX_ENTRIES_PROPERTY}.
 */
public final class ExtractionLimits {

    public static final String MAX_BYTES_PROPERTY = "snap.engine.archive.maxExtractedBytes";
    public static final String MAX_ENTRIES_PROPERTY = "snap.engine.archive.maxEntries";

    static final long DEFAULT_MAX_BYTES = 64L * 1024 * 1024 * 1024;   // 64 GiB
    static final long DEFAULT_MAX_ENTRIES = 1_000_000;

    private final long maxBytes;
    private final long maxEntries;
    private long bytes;
    private long entries;

    public ExtractionLimits(final long maxBytes, final long maxEntries) {
        this.maxBytes = maxBytes;
        this.maxEntries = maxEntries;
    }

    /**
     * @return limits taken from the system properties, or the defaults (64 GiB, one million entries)
     */
    public static ExtractionLimits fromSystemProperties() {
        return new ExtractionLimits(Long.getLong(MAX_BYTES_PROPERTY, DEFAULT_MAX_BYTES),
                                    Long.getLong(MAX_ENTRIES_PROPERTY, DEFAULT_MAX_ENTRIES));
    }

    public void addEntry(final String entryName) throws IOException {
        if (++entries > maxEntries) {
            throw new IOException("Archive has more than " + maxEntries + " entries (at " + entryName
                                          + "); raise -D" + MAX_ENTRIES_PROPERTY + " if this is expected");
        }
    }

    public void addBytes(final long n) throws IOException {
        bytes += n;
        if (bytes > maxBytes) {
            throw new IOException("Archive expands to more than " + maxBytes + " bytes; raise -D" + MAX_BYTES_PROPERTY
                                          + " if this is expected");
        }
    }
}
