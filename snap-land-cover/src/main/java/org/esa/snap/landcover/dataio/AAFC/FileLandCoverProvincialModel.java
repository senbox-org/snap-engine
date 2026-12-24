/*
 * Copyright (C) 2018 by Array Systems Computing Inc. http://www.array.ca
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
package org.esa.snap.landcover.dataio.AAFC;

import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.landcover.dataio.FileLandCoverModel;
import org.esa.snap.landcover.dataio.FileLandCoverTile;
import org.esa.snap.landcover.dataio.LandCoverModelDescriptor;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A land cover model with one file per Canadian province or territory (AAFC annual crop inventory). The province of a file is
 * read from its name (_AB_, _bc., _NFL_, _pei_ ...). Every province whose extent contains the position is tried,
 * nearest first, and the first one with data answers, so positions near a border are not lost. A file that can't be read
 * is an error only where no other province has data.
 */
public class FileLandCoverProvincialModel extends FileLandCoverModel {

    /** the province extents in degrees (lat min, lat max, lon min, lon max), with a margin */
    enum Province {
        AB(48.5, 60.5, -120.5, -109.5),
        BC(47.8, 60.5, -139.5, -113.5),
        MB(48.5, 60.5, -102.5, -88.4),
        NB(44.1, 48.5, -69.5, -63.3),
        NL(46.1, 60.9, -68.0, -52.1),
        NS(43.0, 47.5, -66.8, -59.2),
        ON(41.2, 57.3, -95.6, -73.9),
        PE(45.5, 47.5, -64.9, -61.5),
        QC(44.5, 63.0, -80.0, -56.7),
        SK(48.5, 60.5, -110.5, -101.0),
        YT(59.5, 70.0, -141.5, -123.5);

        final double latMin, latMax, lonMin, lonMax;

        Province(double latMin, double latMax, double lonMin, double lonMax) {
            this.latMin = latMin;
            this.latMax = latMax;
            this.lonMin = lonMin;
            this.lonMax = lonMax;
        }

        boolean contains(final double lat, final double lon) {
            return lat >= latMin && lat <= latMax && lon >= lonMin && lon <= lonMax;
        }

        double distance2(final double lat, final double lon) {
            final double dLat = lat - (latMin + latMax) / 2;
            final double dLon = (lon - (lonMin + lonMax) / 2) * Math.cos(Math.toRadians(lat));
            return dLat * dLat + dLon * dLon;
        }
    }

    private static final Pattern PROVINCE_PATTERN =
            Pattern.compile("(?<=^|[_\\-])(AB|BC|MB|NB|NFL|NL|NS|ON|PEI|PE|QC|SK|YT)(?=[_.\\-]|$)", Pattern.CASE_INSENSITIVE);

    private static final class ProvinceFile {
        final Province province;
        final File file;

        ProvinceFile(Province province, File file) {
            this.province = province;
            this.file = file;
        }
    }

    private final List<ProvinceFile> provinceFiles = new ArrayList<>();

    public FileLandCoverProvincialModel(final LandCoverModelDescriptor descriptor, final File[] files,
                                        final Resampling resamplingMethod) throws IOException {
        super(descriptor, files, resamplingMethod);
        for (File file : files) {
            final Province province = getProvinceOfFile(file.getName());
            if (province == null) {
                throw new IOException("Unable to tell the province of land cover file " + file.getName());
            }
            provinceFiles.add(new ProvinceFile(province, file));
        }
    }

    /** @return the province named in a file name, or null */
    static Province getProvinceOfFile(final String fileName) {
        final Matcher m = PROVINCE_PATTERN.matcher(fileName);
        if (!m.find()) {
            return null;
        }
        switch (m.group(1).toUpperCase(Locale.ROOT)) {
            case "NFL":
                return Province.NL;
            case "PEI":
                return Province.PE;
            default:
                return Province.valueOf(m.group(1).toUpperCase(Locale.ROOT));
        }
    }

    /** @return the provinces whose extent contains the position, nearest first */
    static List<Province> getCandidateProvinces(final double lat, final double lon) {
        final List<Province> list = new ArrayList<>(3);
        for (Province p : Province.values()) {
            if (p.contains(lat, lon)) {
                list.add(p);
            }
        }
        list.sort(Comparator.comparingDouble(p -> p.distance2(lat, lon)));
        return list;
    }

    @Override
    public double getLandCover(final GeoPos geoPos) throws Exception {
        final GeoPos pos = normalize(geoPos);
        final double noData = descriptor.getNoDataValue();
        final PixelPos pix = getThreadPixelPos();
        IOException error = null;
        for (Province province : getCandidateProvinces(pos.lat, pos.lon)) {
            for (ProvinceFile pf : provinceFiles) {
                if (pf.province != province) {
                    continue;
                }
                final FileLandCoverTile tile;
                try {
                    tile = getTile(pf.file);
                    if (!tile.load()) {
                        continue;   // not on the server (no coverage)
                    }
                } catch (IOException e) {
                    if (error == null) {
                        error = e;
                    }
                    continue;
                }
                if (tile.getPixelPos(pos, pix)) {
                    final double value = sample(tile, pix);
                    if (value != noData) {
                        return value;
                    }
                }
            }
        }
        checkNotDisposed();
        if (error != null) {
            throw new IOException("No land cover for " + pos + ": " + error.getMessage(), error);
        }
        return noData;
    }

    @Override
    protected ProductReader createReader(final File file) {
        return new AAFCCropArchiveReader(productReaderPlugIn);
    }

}
