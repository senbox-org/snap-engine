/*
 * Copyright (C) 2015 by Array Systems Computing Inc. http://www.array.ca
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
package org.esa.snap.landcover.dataio.MODIS_VCF;

import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.landcover.dataio.FileLandCoverModel;
import org.esa.snap.landcover.dataio.FileLandCoverTile;
import org.esa.snap.landcover.dataio.FileLandCoverUTMModel;
import org.esa.snap.landcover.dataio.LandCoverModelDescriptor;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A land cover model with one file per pair of UTM latitude bands and pair of UTM zones, named like
 * MOD44B_V5_TRE.2010.XW0102.tif.zip (bands X and W, zones 1 and 2). Only the file of the position is opened.
 */
public class FileLandCoverUTMZoneLatBandModel extends FileLandCoverModel {

    private static final Pattern TILE_ID_PATTERN = Pattern.compile("\\.([C-X])([C-X])(\\d{2})(\\d{2})\\.");

    // Map 'F' and 17 to "FE1718". 'F' is the lat band. 17 is the UTM zone.
    private final Map<Character, Map<Integer, String>> latLonZonesMap = new HashMap<>();
    // Map "FE1718" to its file; filled by the constructor, read-only afterwards
    private final Map<String, File> tileFileMap = new HashMap<>();

    public FileLandCoverUTMZoneLatBandModel(final LandCoverModelDescriptor descriptor, final File[] files,
                                            final Resampling resamplingMethod) throws IOException {
        super(descriptor, files, resamplingMethod);
        buildLatBandAndLonZoneIDMaps();
    }

    @Override
    public double getLandCover(final GeoPos geoPos) throws Exception {
        GeoPos pos = normalize(geoPos);
        if (pos.lon == 180) {
            pos = new GeoPos(pos.lat, -180);   // the files of zone 1 begin at -180
        }
        final char latBandID = getLatBand(pos.lat);
        if (latBandID != ' ') {
            final String tileID = getTileID(latBandID, getZone(pos.lon));
            final File file = tileID == null ? null : tileFileMap.get(tileID);
            final FileLandCoverTile tile = file == null ? null : getTile(file);
            if (tile != null && tile.load()) {
                final PixelPos pix = getThreadPixelPos();
                if (tile.getPixelPos(pos, pix)) {
                    return sample(tile, pix);
                }
            }
        }
        checkNotDisposed();
        return descriptor.getNoDataValue();
    }

    /** The zone by longitude alone: the files are plain boxes of 12 degrees, also where UTM widens zones (Svalbard). */
    static int getZone(final double lon) {
        return Double.isNaN(lon) ? 0 : Math.max(1, Math.min(60, (int) Math.floor((lon + 180) / 6) + 1));
    }

    String getTileID(final char latBandID, final int lonZoneID) {
        final Map<Integer, String> map = latLonZonesMap.get(latBandID);
        return (map == null) ? null : map.get(lonZoneID);
    }

    private void buildLatBandAndLonZoneIDMaps() throws IOException {
        for (File f : fileList) {
            final Matcher m = TILE_ID_PATTERN.matcher(f.getName());
            if (!m.find()) {
                throw new IOException("Unable to read the UTM bands and zones from land cover file " + f.getName());
            }
            final String tileID = m.group(1) + m.group(2) + m.group(3) + m.group(4);
            tileFileMap.put(tileID, f);
            for (int i = 1; i <= 2; i++) {
                final char latBandID = m.group(i).charAt(0);
                for (int j = 3; j <= 4; j++) {
                    latLonZonesMap.computeIfAbsent(latBandID, k -> new HashMap<>())
                            .put(Integer.parseInt(m.group(j)), tileID);
                }
            }
        }
    }

    /** @return the UTM latitude band letter (C..X, without I and O), or ' ' outside [-80, 84] */
    static char getLatBand(final double lat) {

        if (!(lat >= -80d && lat <= 84d)) {
            return ' ';
        } else if (lat >= 72d) {
            return 'X'; // [72, 84]
        }

        if (lat < -32d) { // [-80, -32)
            final int tmp = ((int) (lat + 80d)) / 8;
            return (char) (tmp + (int) ('C'));
        } else if (lat < 8d) { // [-32, 8)
            final int tmp = ((int) (lat + 32d)) / 8;
            return (char) (tmp + (int) ('J'));
        } else { // [8, 72)
            final int tmp = ((int) (lat - 8d)) / 8;
            return (char) (tmp + (int) ('P'));
        }
    }

}
