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
package org.esa.snap.landcover.dataio;

import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.dataop.resamp.Resampling;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A land cover model with one file per UTM zone, the zone given in the file name as "UTM&lt;zone&gt;"
 * (e.g. LCV_UTM9_..., STB-EOS_2012_CI_UTM10_...). Only the file of the position's zone is opened.
 */
public class FileLandCoverUTMModel extends FileLandCoverModel {

    private static final Pattern ZONE_PATTERN = Pattern.compile("UTM(\\d{1,2})(?!\\d)", Pattern.CASE_INSENSITIVE);

    /** filled by the constructor, read-only afterwards */
    private final Map<Integer, File> zoneFileMap = new HashMap<>();

    public FileLandCoverUTMModel(final LandCoverModelDescriptor descriptor, final File[] files,
                                 final Resampling resamplingMethod) throws IOException {
        super(descriptor, files, resamplingMethod);
        for (File file : files) {
            final int zone = getZoneOfFile(file.getName());
            if (zone > 0) {
                zoneFileMap.put(zone, file);
            }
        }
    }

    /** @return the UTM zone named in a file name, or 0 */
    static int getZoneOfFile(final String fileName) {
        final Matcher m = ZONE_PATTERN.matcher(fileName);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    /**
     * The UTM zone of a position, with the Norway and Svalbard exceptions.
     *
     * @return the zone 1..60, or 0 outside the UTM latitudes [-80, 84]
     */
    public static int getUTMZone(final double lat, final double lon) {
        if (!(lat >= -80 && lat <= 84) || Double.isNaN(lon)) {
            return 0;
        }
        double l = lon;
        if (l >= 180) {
            l -= 360;
        } else if (l < -180) {
            l += 360;
        }
        int zone = (int) Math.floor((l + 180) / 6) + 1;
        zone = Math.max(1, Math.min(60, zone));
        if (lat >= 56 && lat < 64 && l >= 3 && l < 12) {
            zone = 32;
        } else if (lat >= 72) {
            if (l >= 0 && l < 9) {
                zone = 31;
            } else if (l >= 9 && l < 21) {
                zone = 33;
            } else if (l >= 21 && l < 33) {
                zone = 35;
            } else if (l >= 33 && l < 42) {
                zone = 37;
            }
        }
        return zone;
    }

    @Override
    public double getLandCover(final GeoPos geoPos) throws Exception {
        final GeoPos pos = normalize(geoPos);
        final int zone = getUTMZone(pos.lat, pos.lon);
        final File file = zoneFileMap.get(zone);
        final FileLandCoverTile tile = file == null ? null : getTile(file);
        if (tile != null && tile.load()) {
            final PixelPos pix = getThreadPixelPos();
            if (tile.getPixelPos(pos, pix)) {
                return sample(tile, pix);
            }
        }
        checkNotDisposed();
        return descriptor.getNoDataValue();
    }
}
