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

/**
 * Interface for Elevation tiles
 */
public interface ElevationTile {

    void dispose();

    float getSample(int pixelX, int pixelY) throws Exception;

    void clearCache();

    /**
     * Whether {@link #dispose()} has been called on this tile.
     * Owners (e.g. {@link ElevationFile}) must check this and discard their
     * cached reference rather than handing out a half-disposed tile, since
     * LRU eviction in {@link BaseElevationModel#updateCache} disposes tiles
     * while the {@link ElevationFile} still holds a reference to them.
     * <p>
     * Eviction can also dispose a tile while another thread is reading it.
     * {@link BaseElevationModel} therefore discards and repeats any read whose
     * tile reports disposed once the read has finished. For that to be sound an
     * implementation must return {@code true} here <em>before</em>
     * {@link #dispose()} tears down anything a concurrent read could observe.
     */
    default boolean isDisposed() {
        return false;
    }
}
