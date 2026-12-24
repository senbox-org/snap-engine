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
import org.jsoup.HttpStatusException;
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
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipFile;

public class CDEMElevationModel extends BaseElevationModel {

    private static final String DB_FILE_SUFFIX = ".tif";
    private static final ProductReaderPlugIn productReaderPlugIn = getReaderPlugIn("GeoTIFF");
    private static final String tilePrefix = "cdem_dem_";
    private static final ThreadLocal<PixelPos> THREAD_PIXEL_POS = ThreadLocal.withInitial(PixelPos::new);

    private final ConcurrentHashMap<String, Folder> tileMap = new ConcurrentHashMap<>();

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
        final Folder cdemFolder = tileMap.computeIfAbsent(folder, Folder::new);
        boolean covered = false;
        IOException unreadable = null;
        for (CDEMFile cdemFile : cdemFolder.getFiles()) {
            final double value;
            try {
                value = sampleFile(cdemFile, queryPos);
            } catch (IOException e) {
                unreadable = e;   // matters only if no other sheet has the position
                continue;
            }
            if (value == NO_DATA_IN_SHEET) {
                covered = true;
            } else if (!Double.isNaN(value)) {
                return value;
            }
        }
        if (!covered) {
            if (unreadable != null) {
                throw unreadable;
            }
            cdemFolder.checkComplete();
        }
        return descriptor.getNoDataValue();
    }

    private volatile boolean modelDisposed = false;

    static final int MAX_FOLDER_ATTEMPTS = 3;
    static final long FOLDER_RETRY_NANOS = TimeUnit.MINUTES.toNanos(1);

    /**
     * The sheets of one folder. A folder whose sheets could not all be fetched is tried again after
     * {@link #FOLDER_RETRY_NANOS}, at most {@link #MAX_FOLDER_ATTEMPTS} times; a position in none of its sheets is an
     * error then, not no-data.
     */
    private final class Folder {
        private final String name;
        private volatile List<CDEMFile> files;
        private volatile IOException failure;
        private volatile long failedAt;
        private volatile int attempts;

        Folder(final String name) {
            this.name = name;
        }

        List<CDEMFile> getFiles() {
            final List<CDEMFile> current = files;
            return current != null && !isRetryDue() ? current : load();
        }

        private boolean isRetryDue() {
            return failure != null && attempts < MAX_FOLDER_ATTEMPTS && System.nanoTime() - failedAt >= getFolderRetryNanos();
        }

        // locks this folder only: other folders are used meanwhile
        private synchronized List<CDEMFile> load() {
            if (files != null && !isRetryDue()) {
                return files;
            }
            final List<CDEMFile> loaded = new ArrayList<>(files == null ? Collections.emptyList() : files);
            IOException problem = null;
            try {
                fetch(name, new File(descriptor.getDemInstallDir(), name));
            } catch (IOException e) {
                problem = e;
            }
            for (CDEMFile file : loadTiles(name)) {
                if (loaded.stream().noneMatch(f -> f.getFileName().equals(file.getFileName()))) {
                    loaded.add(file);
                }
            }
            attempts++;
            failedAt = System.nanoTime();
            failure = problem;
            files = Collections.unmodifiableList(loaded);
            if (modelDisposed) {
                loaded.forEach(CDEMFile::dispose);   // dispose() did not see them
            }
            return files;
        }

        void checkComplete() throws IOException {
            final IOException e = failure;
            if (e != null) {
                throw new IOException("CDEM folder " + name + " is incomplete: " + e.getMessage(), e);
            }
        }
    }

    /** @return how long a folder that could not be fetched completely is used as it is */
    long getFolderRetryNanos() {
        return FOLDER_RETRY_NANOS;
    }

    private static final int MAX_DISPOSAL_RETRIES = 4;
    private static final double NO_DATA_IN_SHEET = Double.NEGATIVE_INFINITY;

    /**
     * Samples one CDEM file, or returns NaN when the position is outside it, {@link #NO_DATA_IN_SHEET} when it is
     * inside without a height. CDEM tiles are not in the model's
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
                        if (Double.isNaN(value)) {
                            value = NO_DATA_IN_SHEET;
                        }
                    }
                }
                // a tile disposed during the read reports no geocoding / zero size: retry rather than
                // treating the position as outside the tile
                if (tile.isDisposed()) {
                    throw new IllegalStateException("Elevation tile has been disposed");
                }
                if (gc == null) {
                    throw new IOException("CDEM sheet " + cdemFile.getFileName() + " has no geocoding");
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
        modelDisposed = true;
        for (Folder folder : tileMap.values()) {
            final List<CDEMFile> files = folder.files;
            if (files != null) {
                for (CDEMFile file : files) {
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

    /** First use, or an earlier download was cancelled or partly failed: gets what is missing. */
    private void fetch(final String folder, final File demFolder) throws IOException {
        if (isFolderComplete(demFolder)) {
            return;
        }
        try {
            download(folder, demFolder);
        } catch (ListingException e) {
            final String[] local = demFolder.list((dir, name) -> name.toLowerCase(Locale.ROOT).endsWith(".zip"));
            if (local == null || local.length == 0) {
                throw e;
            }
            // a folder filled by an older version, used offline: whether it is complete cannot be told
            SystemUtils.LOG.warning(e.getMessage() + "; using the " + local.length + " CDEM sheets in " + demFolder);
        }
    }

    /** The files of a remote folder could not be listed. */
    static final class ListingException extends IOException {
        ListingException(final String message, final Throwable cause) {
            super(message, cause);
        }
    }

    private static boolean isReadableZip(final File file) {
        // the directory of a zip is at its end: a file cut short does not open
        try (ZipFile ignored = new ZipFile(file)) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Downloads the files of a folder that are not on disk yet, or are not complete there. The folder is marked
     * complete only when the remote listing was read and every listed file is present, so a cancelled or partly
     * failed download is resumed instead of leaving sheets missing for good.
     *
     * @throws IOException if the listing or a file could not be fetched
     */
    void download(final String folder, final File demFolder) throws IOException {
        ProgressMonitorContext.checkCanceled();
        final List<String> fileList = listRemoteFiles(folder);
        if (fileList.isEmpty()) {
            return;
        }
        boolean allPresent = true;
        for (String fileName : fileList) {
            ProgressMonitorContext.checkCanceled();
            final File localFile = new File(demFolder, fileName);
            if (localFile.isFile() && isReadableZip(localFile)) {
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
            throw new IOException("not all sheets could be downloaded from " + CDEMFile.getRemoteHTTP() + folder);
        }
    }

    /** @return the zip files of a remote folder; empty when the server has no such folder */
    List<String> listRemoteFiles(final String folder) throws IOException {
        return getFileURLs(CDEMFile.getRemoteHTTP() + folder, ".zip");
    }

    /** @return true when the file was downloaded */
    boolean downloadRemoteFile(final String folder, final File localFile) throws IOException {
        return DownloadableContentImpl.getRemoteHttpFile(new URL(CDEMFile.getRemoteHTTP() + folder + "/"), localFile) != null;
    }

    private static List<String> getFileURLs(final String path, final String ext) throws IOException {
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
        } catch (HttpStatusException e) {
            if (e.getStatusCode() != 404 && e.getStatusCode() != 410) {
                throw new ListingException("Unable to list " + path + ": HTTP " + e.getStatusCode(), e);
            }
        } catch (IOException e) {
            throw new ListingException("Unable to list " + path + ": " + e.getMessage(), e);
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
