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
package org.esa.snap.dem.dataio;

import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.download.DownloadableContentImpl;
import org.esa.snap.engine_utilities.util.Maths;
import org.esa.snap.engine_utilities.util.Settings;

import java.io.*;
import java.net.URL;
import java.util.StringTokenizer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * "WW15MGH.GRD"
 * <p>
 * This file contains 1038961 point values in grid form.  The first row of the file is the "header" of the file
 * and shows the south, north, west, and east limits of the file followed by the grid spacing in n-s and e-w.
 * All values in the "header" are in DECIMAL DEGREES.
 * <p>
 * The geoid undulation grid is computed at 15 arc minute spacings in north/south and east/west with the new
 * "EGM96" spherical harmonic potential coefficient set complete to degree and order 360 and a geoid height
 * correction value computed from a set of spherical harmonic coefficients ("CORRCOEF"), also to degree and
 * order 360.  The file is arranged from north to south, west to east (i.e., the data after the header is
 * the north most latitude band and is ordered from west to east).
 * <p>
 * The coverage of this file is:
 * <p>
 * 90.00 N  +------------------+
 * |                  |
 * | 15' spacing N/S  |
 * |                  |
 * |                  |
 * | 15' spacing E/W  |
 * |                  |
 * -90.00 N  +------------------+
 * 0.00 E           360.00 E
 */

public final class EarthGravitationalModel96 implements GeoidModel {

    private static final String NAME = "ww15mgh_b.grd";
    private static final String ZIPNAME = "ww15mgh_b.zip";
    private static final int NUM_LATS = 721; // 180*4 + 1  (cover 90 degree to -90 degree)
    private static final int NUM_LONS = 1441; // 360*4 + 1 (cover 0 degree to 360 degree)
    private static final int NUM_CHAR_PER_NORMAL_LINE = 74;
    private static final int NUM_CHAR_PER_SHORT_LINE = 11;
    private static final int NUM_CHAR_PER_EMPTY_LINE = 1;
    private static final int BLOCK_HEIGHT = 20;
    private static final int NUM_OF_BLOCKS_PER_LAT = 9;

    private static final int MAX_LATS = NUM_LATS - 1;
    private static final int PERIOD_LONS = NUM_LONS - 1; // col 0 and col 1440 are both 0/360 deg

    private final float[][] egm = new float[NUM_LATS][NUM_LONS];
    private static volatile EarthGravitationalModel96 theInstance = null;

    private static final String remoteHTTP = Settings.instance().get("DEM.egm96_HTTP", "https://step.esa.int/auxdata/dem/egm96/");

    public static EarthGravitationalModel96 instance() throws IOException {
        if (theInstance == null) {
            create();
        }
        return theInstance;
    }

    // A failed load (offline, no auxdata) is not retried for this long: every DEM tile would otherwise start
    // another download.
    static long retryIntervalMs = EarthGravitationalModel2008.RETRY_INTERVAL_MS;
    private static IOException loadFailure = null;
    private static long loadFailureTime = 0L;
    // After this many failed loads the failure is final for the session (see EarthGravitationalModel2008)
    static final int MAX_LOAD_ATTEMPTS = EarthGravitationalModel2008.MAX_LOAD_ATTEMPTS;
    private static int failedLoads = 0;
    private static File installDir = null;          // null: <SNAP auxdata>/dem/egm96
    private static EarthGravitationalModel2008.ZipFetcher fetcher = EarthGravitationalModel96::downloadZip;

    /** Non-API: points the singleton at another folder and fetcher, and forgets any loaded grid or failure. */
    static synchronized void resetForTests(final File dir, final EarthGravitationalModel2008.ZipFetcher zipFetcher) {
        installDir = dir;
        fetcher = zipFetcher != null ? zipFetcher : EarthGravitationalModel96::downloadZip;
        theInstance = null;
        loadFailure = null;
        loadFailureTime = 0L;
        failedLoads = 0;
        retryIntervalMs = EarthGravitationalModel2008.RETRY_INTERVAL_MS;
    }

    // assigned under the lock, so concurrent first calls (every DEM tile thread) load the grid only once
    private static synchronized void create() throws IOException {
        if (theInstance != null) {
            return;
        }
        if (loadFailure != null && (failedLoads >= MAX_LOAD_ATTEMPTS
                || (System.nanoTime() - loadFailureTime) / 1_000_000L < retryIntervalMs)) {
            throw loadFailure;
        }
        try {
            theInstance = new EarthGravitationalModel96();
            loadFailure = null;
        } catch (IOException e) {
            throw failed(e);
        } catch (RuntimeException e) {
            throw failed(new IOException("Unable to load the EGM96 geoid grid: " + e, e));
        }
    }

    private static IOException failed(final IOException e) {
        loadFailure = e;
        loadFailureTime = System.nanoTime();
        if (++failedLoads >= MAX_LOAD_ATTEMPTS) {
            loadFailure = new IOException("EGM96 geoid grid unavailable after " + failedLoads
                                                  + " failed attempts; restart SNAP to try again (" + e.getMessage() + ")", e);
            SystemUtils.LOG.warning(loadFailure.getMessage());
        }
        return loadFailure;
    }

    private EarthGravitationalModel96() throws IOException {
        final File demInstallDir = installDir != null ? installDir
                : new File(SystemUtils.getAuxDataPath().resolve("dem").toFile(), "egm96");
        if (!demInstallDir.isDirectory() && !demInstallDir.mkdirs() && !demInstallDir.isDirectory()) {
            throw new IOException("Unable to create " + demInstallDir);
        }
        final File targetZipFile = new File(demInstallDir, ZIPNAME);
        File localZipFile = targetZipFile;
        if (!localZipFile.exists()) {
            localZipFile = fetcher.fetch(targetZipFile);
        }
        try {
            loadFromZip(localZipFile);
        } catch (IOException corrupt) {
            // replaced by the download only when that is complete: the read error may be a passing one
            SystemUtils.LOG.warning("Replacing unreadable " + localZipFile + ": " + corrupt.getMessage());
            loadFromZip(fetcher.fetch(targetZipFile));
        }
    }

    /** Package-private constructor for testing with a local grid zip. */
    EarthGravitationalModel96(final File zipFile) throws IOException {
        loadFromZip(zipFile);
    }

    private static File downloadZip(final File targetZipFile) throws IOException {
        final URL remoteURL = new URL(remoteHTTP.endsWith("/") ? remoteHTTP : remoteHTTP + '/');
        final File downloaded = DownloadableContentImpl.getRemoteHttpFile(remoteURL, targetZipFile);
        if (downloaded == null) {
            throw new IOException("Unable to download " + remoteURL + ZIPNAME + " to " + targetZipFile);
        }
        return downloaded;
    }

    private void loadFromZip(final File localZipFile) throws IOException {
        try (final ZipFile zipFile = new ZipFile(localZipFile)) {
            final ZipEntry entry = zipFile.getEntry(NAME);
            if (entry == null) {
                throw new IOException(localZipFile + " does not contain " + NAME);
            }
            try (final InputStream inputStream = zipFile.getInputStream(entry);
                 final BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream))) {
                // Skip header line ("-90.000 90.000 0.000 360.000 0.250 0.250")
                final String header = reader.readLine();
                if (header == null) {
                    throw new IOException("Empty EGM96 grid file: " + NAME);
                }
                int rowIdx = 0;
                int colIdx = 0;
                String line;
                while (rowIdx < NUM_LATS && (line = reader.readLine()) != null) {
                    if (line.isEmpty()) {
                        continue;
                    }
                    final StringTokenizer st = new StringTokenizer(line);
                    while (st.hasMoreTokens()) {
                        if (rowIdx >= NUM_LATS) {
                            throw new IOException("Too many values in EGM96 grid file: " + NAME);
                        }
                        egm[rowIdx][colIdx] = Float.parseFloat(st.nextToken());
                        colIdx++;
                        if (colIdx == NUM_LONS) {
                            colIdx = 0;
                            rowIdx++;
                        }
                    }
                }
                if (rowIdx != NUM_LATS || colIdx != 0) {
                    throw new IOException("Truncated EGM96 grid file: read " + rowIdx + " rows, " + colIdx + " cols");
                }
            } catch (NumberFormatException e) {
                throw new IOException("Malformed number in EGM96 grid file " + NAME + ": " + e.getMessage(), e);
            }
        }
    }

    @Override
    public float getEGM(final double lat, final double lon) {
        return getEGM(lat, lon, GeoidWorkspace.get());
    }

    @Override
    public float getEGM(final double lat, final double lon, final double[][] v) {
        final double r = (90.0 - lat) / 0.25;
        final double c = lon / 0.25;

        final int r0 = (int) Math.floor(r) - 1;
        final int c0 = (int) Math.floor(c) - 1;

        final int ci0 = Math.floorMod(c0, PERIOD_LONS);
        final int ci1 = Math.floorMod(c0 + 1, PERIOD_LONS);
        final int ci2 = Math.floorMod(c0 + 2, PERIOD_LONS);
        final int ci3 = Math.floorMod(c0 + 3, PERIOD_LONS);

        for (int i = 0; i < 4; i++) {
            final int ri = Math.min(Math.max(r0 + i, 0), MAX_LATS);

            // unrolled loop
            v[i][0] = egm[ri][ci0];
            v[i][1] = egm[ri][ci1];
            v[i][2] = egm[ri][ci2];
            v[i][3] = egm[ri][ci3];
        }

        return (float) Maths.interpolationBiCubic(v, c - (c0 + 1), r - (r0 + 1));
    }
}
