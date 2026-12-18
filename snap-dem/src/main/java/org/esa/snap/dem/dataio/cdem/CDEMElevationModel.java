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
package org.esa.snap.dem.dataio.cdem;

import eu.esa.snap.core.util.ProgressMonitorContext;
import org.esa.snap.core.dataio.ProductReaderPlugIn;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.dataop.dem.BaseElevationModel;
import org.esa.snap.core.dataop.dem.ElevationFile;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.download.DownloadableContentImpl;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;

public class CDEMElevationModel extends BaseElevationModel {

    private static final String DB_FILE_SUFFIX = ".tif";
    private static final ProductReaderPlugIn productReaderPlugIn = getReaderPlugIn("GeoTIFF");
    private static final String tilePrefix = "cdem_dem_";
    private static final ThreadLocal<PixelPos> THREAD_PIXEL_POS = ThreadLocal.withInitial(PixelPos::new);

    private final ConcurrentHashMap<String, List<CDEMFile>> tileMap = new ConcurrentHashMap<>();

    public CDEMElevationModel(final CDEMElevationModelDescriptor descriptor, final Resampling resamplingMethod) {
        super(descriptor, resamplingMethod);
    }

    @Override
    public final double getElevation(final GeoPos geoPos) throws Exception {
        if (!Double.isFinite(geoPos.lat) || !Double.isFinite(geoPos.lon)) {
            return NO_DATA_VALUE;
        }
        final GeoPos queryPos;
        if (geoPos.lon > 180.0 || geoPos.lon < -180.0) {
            double lon = ((geoPos.lon + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
            if (lon == -180.0 && geoPos.lon > 0.0) {
                lon = 180.0;
            }
            queryPos = new GeoPos(geoPos.lat, lon);
        } else {
            queryPos = geoPos;
        }

        final double indexY = getIndexY(queryPos);
        final double indexX = getIndexX(queryPos);
        if (!Double.isFinite(indexX) || !Double.isFinite(indexY)
                || indexX < 0 || indexY < 0 || indexX >= 12 || indexY >= 10) {
            return NO_DATA_VALUE;
        }

        final int ix = (int) indexX;
        final int iy = (int) indexY;
        final String folder = ix < 10 ? "0" + ix + iy : "" + ix + iy;
        List<CDEMFile> cdemFiles = tileMap.get(folder);
        if (cdemFiles == null) {
            cdemFiles = tileMap.computeIfAbsent(folder, this::loadTiles);
        }
        if (!cdemFiles.isEmpty()) {
            for (CDEMFile cdemFile : cdemFiles) {
                final double value = sampleFile(cdemFile, queryPos);
                if (!Double.isNaN(value)) {
                    return value;
                }
            }
        }

        return descriptor.getNoDataValue();
    }

    private static final int MAX_DISPOSAL_RETRIES = 4;

    /**
     * Samples one CDEM file, or returns NaN when the position is outside it. CDEM tiles are not in the model's
     * LRU cache, but a tile can still be disposed by another thread (model or file disposal) between getTile()
     * and resample(); such a read is retried, a bounded number of times, instead of being taken for "outside".
     */
    private double sampleFile(final CDEMFile cdemFile, final GeoPos queryPos) throws Exception {
        final PixelPos pixelPos = THREAD_PIXEL_POS.get();
        for (int attempt = 0; ; attempt++) {
            final CDEMElevationTile tile = (CDEMElevationTile) cdemFile.getTile();
            if (tile == null) {
                return Double.NaN;
            }
            try {
                if (tile.isDisposed()) {
                    throw new IllegalStateException("Elevation tile has been disposed");
                }
                final GeoCoding gc = tile.getTileGeocoding();
                final int tileW = tile.getWidth();
                final int tileH = tile.getHeight();
                double value = Double.NaN;
                if (gc != null) {
                    pixelPos.setInvalid();
                    final PixelPos pix = gc.getPixelPos(queryPos, pixelPos);
                    if (pix != null && pix.isValid() && pix.x >= 0 && pix.y >= 0 && pix.x < tileW && pix.y < tileH) {
                        final Resampling.Index resamplingIndex = getThreadIndex();
                        resampling.computeIndex(pix.x, pix.y, tileW, tileH, resamplingIndex);
                        value = resampling.resample(tile, resamplingIndex);
                    }
                }
                // a tile disposed during the read reports no geocoding / zero size: retry rather than
                // treating the position as outside the tile
                if (tile.isDisposed()) {
                    throw new IllegalStateException("Elevation tile has been disposed");
                }
                return value;
            } catch (CancellationException e) {
                throw e;
            } catch (Exception e) {
                if (!tile.isDisposed() || attempt >= MAX_DISPOSAL_RETRIES) {
                    throw e;
                }
            }
        }
    }

    @Override
    public void dispose() {
        for (List<CDEMFile> files : tileMap.values()) {
            for (CDEMFile file : files) {
                if (file != null) {
                    file.dispose();
                }
            }
        }
        tileMap.clear();
        super.dispose();
    }

    private List<CDEMFile> loadTiles(final String folder) {
        final File demInstallDir = descriptor.getDemInstallDir();
        final File demFolder = new File(demInstallDir, folder);

        if (!isFolderComplete(demFolder)) {
            // first use, or an earlier download was cancelled or partly failed: fetch what is missing
            download(folder, demFolder);
        }
        final File[] files = demFolder.listFiles((dir, name) -> name.toLowerCase(Locale.ROOT).endsWith(".zip"));
        if (files != null && files.length > 0) {
            final List<CDEMFile> tileList = new ArrayList<>(files.length);
            for (File file : files) {
                tileList.add(new CDEMFile(this, file, productReaderPlugIn.createReaderInstance()));
            }
            return Collections.unmodifiableList(tileList);
        }
        return Collections.emptyList();
    }

    static final String COMPLETE_MARKER = ".complete";

    static boolean isFolderComplete(final File demFolder) {
        return new File(demFolder, COMPLETE_MARKER).isFile();
    }

    /**
     * Downloads the files of a folder that are not on disk yet. The folder is marked complete only when the
     * remote listing was read and every listed file is present, so a cancelled or partly failed download is
     * resumed by a later model instead of leaving sheets missing for good. An unreachable server leaves the
     * folder unmarked and the local files in use; each model tries at most once per folder.
     */
    void download(final String folder, final File demFolder) {
        ProgressMonitorContext.checkCanceled();
        final List<String> fileList = listRemoteFiles(folder);
        if (fileList.isEmpty()) {
            return;
        }
        boolean allPresent = true;
        for (String fileName : fileList) {
            ProgressMonitorContext.checkCanceled();
            final File localFile = new File(demFolder, fileName);
            if (localFile.isFile() && localFile.length() > 0) {
                continue;
            }
            try {
                if (!downloadRemoteFile(folder, localFile)) {
                    allPresent = false;
                }
            } catch (CancellationException e) {
                throw e;
            } catch (Exception e) {
                allPresent = false;
                SystemUtils.LOG.warning("Failed to download CDEM file " + fileName + ": " + e.getMessage());
            }
        }
        if (allPresent) {
            try {
                Files.createDirectories(demFolder.toPath());
                Files.write(new File(demFolder, COMPLETE_MARKER).toPath(), new byte[0]);
            } catch (IOException e) {
                SystemUtils.LOG.fine("Unable to mark CDEM folder " + folder + " complete: " + e.getMessage());
            }
        } else {
            SystemUtils.LOG.warning("CDEM folder " + folder + " is incomplete; missing sheets read as no-data "
                                            + "and are downloaded again next time");
        }
    }

    /** @return the zip files of a remote folder; empty when the listing cannot be read */
    List<String> listRemoteFiles(final String folder) {
        return getFileURLs(CDEMFile.getRemoteHTTP() + folder, ".zip");
    }

    /** @return true when the file was downloaded */
    boolean downloadRemoteFile(final String folder, final File localFile) throws IOException {
        return DownloadableContentImpl.getRemoteHttpFile(new URL(CDEMFile.getRemoteHTTP() + folder + "/"), localFile) != null;
    }

    private List<String> getFileURLs(final String path, final String ext) {
        final List<String> fileList = new ArrayList<>();
        try {
            final Document doc = Jsoup.connect(path).timeout(10 * 1000).get();
            final Elements links = doc.select("a[href]");
            for (Element elem : links) {
                String href = elem.attr("href");
                if (href == null || href.isEmpty()) {
                    continue;
                }
                final int queryIdx = href.indexOf('?');
                if (queryIdx >= 0) {
                    href = href.substring(0, queryIdx);
                }
                if (href.contains("/") || href.contains("\\") || href.contains("..")) {
                    continue;
                }
                if (href.toLowerCase(Locale.ROOT).endsWith(ext.toLowerCase(Locale.ROOT))) {
                    fileList.add(href);
                }
            }
        } catch (Exception e) {
            SystemUtils.LOG.warning("Unable to connect to " + path + ": " + e.getMessage());
        }
        return fileList;
    }

    @Override
    public double getIndexX(final GeoPos geoPos) {
        if (!Double.isFinite(geoPos.lon)) {
            return Double.NaN;
        }
        return Math.floor(((-geoPos.lon) - 48.0) / 8.0);
    }

    @Override
    public double getIndexY(final GeoPos geoPos) {
        if (!Double.isFinite(geoPos.lat)) {
            return Double.NaN;
        }
        return Math.floor((geoPos.lat - 40.0) / 4.0);
    }

    @Override
    public GeoPos getGeoPos(final PixelPos pixelPos) {
        final double pixelLat = 40.0 + pixelPos.y * 4.0;
        final double pixelLon = -48.0 - pixelPos.x * 8.0;
        return new GeoPos(pixelLat, pixelLon);
    }

    @Override
    protected void createElevationFile(final ElevationFile[][] elevationFiles,
                                       final int x, final int y, final File demInstallDir) {
        // CDEM manages tiles dynamically by Canadian NTS folder in tileMap; avoid allocating 1,728 unused readers.
        elevationFiles[x][y] = null;
    }
}
