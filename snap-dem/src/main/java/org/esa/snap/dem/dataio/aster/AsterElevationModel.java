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
package org.esa.snap.dem.dataio.aster;

import org.esa.snap.core.dataio.ProductReaderPlugIn;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.dataop.dem.BaseElevationModel;
import org.esa.snap.core.dataop.dem.ElevationFile;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.core.util.io.FileUnpacker;

import java.io.File;
import java.io.IOException;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipFile;

public final class AsterElevationModel extends BaseElevationModel {

    private static final ProductReaderPlugIn productReaderPlugIn = getReaderPlugIn("GeoTIFF");
    private static final Object UNPACK_LOCK = new Object();

    private final Map<File, String> damagedBundles = new ConcurrentHashMap<>();

    public AsterElevationModel(final AsterElevationModelDescriptor descriptor, final Resampling resamplingMethod) {
        super(descriptor, resamplingMethod);

        unpackTileBundles();

        setMaxCacheSize(12);
    }

    @Override
    public double getIndexX(final GeoPos geoPos) {
        return (geoPos.lon + 180.0) * DEGREE_RES_BY_NUM_PIXELS_PER_TILE_X_inv;
    }

    @Override
    public double getIndexY(final GeoPos geoPos) {
        return (83.0 - geoPos.lat) * DEGREE_RES_BY_NUM_PIXELS_PER_TILE_Y_inv;
    }

    @Override
    public GeoPos getGeoPos(final PixelPos pixelPos) {
        final double pixelLat = (RASTER_HEIGHT - pixelPos.y) * DEGREE_RES_BY_NUM_PIXELS_PER_TILE_Y - 83.0;
        final double pixelLon = pixelPos.x * DEGREE_RES_BY_NUM_PIXELS_PER_TILE_X - 180.0;
        return new GeoPos(pixelLat, pixelLon);
    }

    @Override
    protected void createElevationFile(final ElevationFile[][] elevationFiles,
                                       final int x, final int y, final File demInstallDir) {
        final int minLon = x * DEGREE_RES - 180;
        final int minLat = y * DEGREE_RES - 83;
        final String fileName = createTileFilename(minLat, minLon);
        final File localFile = new File(demInstallDir, fileName);
        elevationFiles[x][NUM_Y_TILES - 1 - y] = new AsterFile(this, localFile, productReaderPlugIn.createReaderInstance());
    }

    /**
     * @param tileId e.g. N45E015
     * @throws IOException if the tile may be in a bundle that could not be unpacked: then it is not known to be missing
     */
    void checkNotInDamagedBundle(final String tileId) throws IOException {
        for (Map.Entry<File, String> bundle : damagedBundles.entrySet()) {
            if (mayContain(bundle.getKey(), tileId)) {
                throw new IOException("Unable to unpack the ASTER bundle " + bundle.getKey() + ": " + bundle.getValue());
            }
        }
    }

    private static boolean mayContain(final File bundle, final String tileId) {
        try (ZipFile zip = new ZipFile(bundle)) {
            return zip.stream().anyMatch(entry -> entry.getName().contains(tileId));
        } catch (IOException | RuntimeException e) {
            return bundle.isFile();   // its contents are not even listed
        }
    }

    private void unpackTileBundles() {
        synchronized (UNPACK_LOCK) {
            final File parentFolder = descriptor.getDemInstallDir();
            final File[] files = parentFolder.listFiles();
            if (files == null) {
                return;
            }
            for (File f : files) {
                final String name = f.getName().toLowerCase(Locale.ROOT);
                if ((name.startsWith("download_") || name.startsWith("tiles_")) && name.endsWith(".zip")) {
                    try {
                        FileUnpacker.unpackZip(f, parentFolder, null);
                        if (!f.delete()) {
                            SystemUtils.LOG.warning("Unable to delete unpacked ASTER bundle " + f);
                        }
                    } catch (Exception e) {
                        SystemUtils.LOG.warning("Failed to unpack ASTER bundle " + f + ": " + e.getMessage());
                        damagedBundles.put(f, String.valueOf(e.getMessage()));
                    }
                }
            }
        }
    }

    private String createTileFilename(int minLat, int minLon) {
        final StringBuilder name = new StringBuilder("ASTGTM_");
        name.append(minLat < 0 ? "S" : "N");
        String latString = String.valueOf(Math.abs(minLat));
        while (latString.length() < 2) {
            latString = '0' + latString;
        }
        name.append(latString);

        name.append(minLon < 0 ? "W" : "E");
        String lonString = String.valueOf(Math.abs(minLon));
        while (lonString.length() < 3) {
            lonString = '0' + lonString;
        }
        name.append(lonString);
        name.append(".zip");

        return name.toString();
    }

}
