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
package org.esa.snap.dem.dataio.srtm3_geotiff;

import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.dataop.dem.ElevationFile;
import org.esa.snap.core.dataop.dem.ElevationTile;
import org.esa.snap.engine_utilities.util.Settings;

import java.io.File;
import java.io.IOException;

/**
 * Holds information about a dem file.
 */
public final class SRTM3GeoTiffFile extends ElevationFile {

    private final SRTM3GeoTiffElevationModel demModel;

    private static final String remoteHTTP1 = "https://step.esa.int/auxdata/dem/SRTM90/tiff/";
    // This S3 mirror answers 403 for every existing tile, so it can never deliver one.
    private static final String UNUSABLE_MIRROR = "skywatch-auxdata.s3-us-west-2.amazonaws.com/dem/SRTM90/tiff";

    // The former default. Its certificate comes from an authority that the Java versions of many installations do not
    // know, so every download fails there; step.esa.int has the same files.
    private static final String FORMER_DEFAULT = "download.esa.int/step/auxdata/dem/SRTM90/tiff";

    private static final String remoteHTTP = usableUrl(Settings.instance().get("DEM.srtm3GeoTiffDEM_HTTP", remoteHTTP1));

    /** Property files of older versions still have servers that no longer work. */
    static String usableUrl(final String configured) {
        if (configured.startsWith("http://droppr.org/srtm") || configured.startsWith("http://srtm.csi.cgiar.org") || configured.startsWith("http://cgiar-csi-srtm")
                || configured.contains(UNUSABLE_MIRROR) || configured.contains(FORMER_DEFAULT)) {
            return remoteHTTP1;
        }
        return configured;
    }

    public SRTM3GeoTiffFile(final SRTM3GeoTiffElevationModel model, final File localFile, final ProductReader reader) {
        super(localFile, reader);
        this.demModel = model;
    }

    protected ElevationTile createTile(final Product product) throws IOException {
        final SRTM3GeoTiffElevationTile tile = new SRTM3GeoTiffElevationTile(demModel, product);
        demModel.updateCache(tile);
        return tile;
    }

    /**
     * Downloads the tile from the configured server. Failures propagate as IOException so that
     * {@link ElevationFile} applies its bounded retry/backoff policy; a 404 marks the tile absent.
     */
    protected Boolean getRemoteFile() throws IOException {
        return getRemoteHttpFile(remoteHTTP);
    }
}
