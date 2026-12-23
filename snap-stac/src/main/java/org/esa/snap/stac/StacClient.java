/*
 * Copyright (C) 2024 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package org.esa.snap.stac;

// Author Alex McVittie, SkyWatch Space Applications Inc. January 2024

import eu.esa.snap.core.util.ProgressMonitorContext;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.stac.extensions.Assets;
import org.esa.snap.stac.internal.Cancellation;
import org.esa.snap.stac.internal.DownloadModifier;
import org.esa.snap.stac.internal.EstablishedModifiers;
import org.json.simple.JSONArray;
import org.json.simple.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;

/**
 *  The StacClient class acts as a way to search for STAC assets, and download these
 *  STAC items and assets.
 */
public class StacClient {

    private static final int DOWNLOAD_CONNECT_TIMEOUT_MS = 30_000;
    private static final int DOWNLOAD_READ_TIMEOUT_MS = 120_000;
    private static final int DOWNLOAD_ATTEMPTS = 3;
    private long downloadRetryDelayMs = 2_000;

    private DownloadModifier downloadModifier;

    private boolean signDownloads;

    public String title;

    private final StacCatalog catalog;

    private final String stacURL;

    public StacClient(final String catalogURL) {
        this(catalogURL, null);
    }

    public StacClient(final String catalogURL, final DownloadModifier modifierFunction) {
        this.stacURL = catalogURL;
        this.catalog = new StacCatalog(catalogURL);
        this.signDownloads = false;
        if(modifierFunction != null) {
            this.downloadModifier = modifierFunction;
            this.signDownloads = true;
        } else {
            if (catalogURL.contains("planetarycomputer.microsoft.com")) {
                this.downloadModifier = EstablishedModifiers.planetaryComputer();
                this.signDownloads = true;
            }
        }
    }

    public static StacClient createClient(final StacItem stacItem) throws IOException {
        for (Object o : stacItem.linksArray) {
            JSONObject curLinkObject = (JSONObject) o;
            if (curLinkObject.get(StacComponent.REL).equals(StacComponent.ROOT)) {
                String mainURL = (String) curLinkObject.get(StacComponent.HREF);
                try {
                    return new StacClient(mainURL);
                } catch (Exception e) {
                    throw new IOException(e);
                }
            }
        }
        throw new IOException("No root link found in STAC item");
    }

    /**
     * Retrieves the catalog description from the remote STAC service
     */
    public StacCatalog getCatalog() {
        return this.catalog;
    }

    /**
     * Performs a search and returns an array of STAC Items from the server that match the search
     * @param collections
     * @param bbox
     * @param datetime
     * @return
     * @throws Exception
     */
    public StacItem[] search(final String[] collections, final double[] bbox, String datetime) throws Exception {
        String bboxStr = bbox[0] + "," + bbox[1] + "," + bbox[2] + "," + bbox[3];
        String queryParams = "&bbox=" + bboxStr;
        if(datetime != null) queryParams = queryParams + "&datetime=" + datetime;

        return searchEachCollection(collections, queryParams);
    }

    // Performs a search and returns an array of STAC Items from the server that match the search
    public StacItem[] search(final String[] collections, final JSONObject geometry, String datetime) throws Exception {
        String queryParams = "&intersects=" + geometry;
        if(datetime != null) queryParams = queryParams + "&datetime=" + datetime;

        return searchEachCollection(collections, queryParams);
    }

    /**
     * Returns the first page of items that match the given parameters from a collection
     * @param collections    The collection name
     * @param parameters     The search criteria
     */
    public StacItem[] search(String[] collections, Map<String, Object> parameters) throws Exception {
        return search(collections, parameters, 0, 0);
    }

    /**
     * Returns a page of items that match the given parameters from a collection
     * @param collections    The collection name
     * @param parameters        The search criteria
     * @param pageNumber        The page number (1-based)
     * @param pageSize          The page size
     */
    public StacItem[] search(String[] collections, Map<String, Object> parameters, int pageNumber, int pageSize) throws Exception {

        String queryParams = "&";
        for (Map.Entry<String, Object> entry : parameters.entrySet()) {
            queryParams += entry.getKey()+"="+entry.getValue()+"&";
        }
        if (pageNumber > 0 & pageSize > 0) {
            queryParams += "page=" + pageNumber + "&limit=" + pageSize;
        }
        if (queryParams.charAt(queryParams.length() - 1) == '&') {
            queryParams = queryParams.substring(0, queryParams.length() - 1);
        }

        return searchEachCollection(collections, queryParams);
    }

    /**
     * Runs one search request per collection and concatenates the results. Some servers (e.g. Planetary
     * Computer) reject a search spanning more than one collection with HTTP 400, so collections are never
     * combined into a single request. Collections not in the catalog are skipped.
     * @param collections    The collection names
     * @param queryParams    The query string appended after the collections parameter, starting with '&'
     */
    private StacItem[] searchEachCollection(final String[] collections, final String queryParams) throws Exception {
        String searchEndpoint = stacURL + "/search?";
        List<StacItem> items = new ArrayList<>();
        for (String collectionName : collections) {
            if (!this.catalog.containsCollection(collectionName)) {
                continue;
            }
            String query = searchEndpoint + "collections=" + collectionName + queryParams;

            JSONObject queryResults = StacComponent.getJSONFromURLStatic(query);
            JSONArray jsonFeatures = getAllFeatures(queryResults);
            for (Object feature : jsonFeatures) {
                items.add(new StacItem((JSONObject) feature));
            }
        }
        return items.toArray(new StacItem[0]);
    }

    public String signURL(Assets.Asset asset) {
        if (signDownloads) {
            return downloadModifier.signURL(asset.getURL());
        } else {
            return asset.getURL();
        }
    }

    public InputStream streamAsset(Assets.Asset asset) throws IOException {
        String downloadURL = signURL(asset);
        final URLConnection connection = new URL(downloadURL).openConnection();
        connection.setConnectTimeout(DOWNLOAD_CONNECT_TIMEOUT_MS);
        connection.setReadTimeout(DOWNLOAD_READ_TIMEOUT_MS);
        if (connection instanceof HttpURLConnection) {
            final int code = ((HttpURLConnection) connection).getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                ((HttpURLConnection) connection).disconnect();
                // without the URL: a signed one gives access to the data
                throw new IOException("HTTP " + code + " reading asset " + asset.getId());
            }
        }
        return connection.getInputStream();
    }

    /**
     * Downloads an asset into a folder. The data goes to a temporary file that is moved into place only when complete
     * (and as long as the server announced), so an interrupted download never leaves a partial file under the final
     * name. Connect and read timeouts apply. A network error, a cut download or a server error (HTTP 5xx, 408, 429) is
     * tried again, {@value #DOWNLOAD_ATTEMPTS} times in all; another HTTP error or a failed signing is not. Cancelling
     * the current {@link ProgressMonitorContext} ends it with a {@link CancellationException}.
     */
    public File downloadAsset(Assets.Asset asset, File targetFolder) throws IOException {
        if (!targetFolder.isDirectory() && !targetFolder.mkdirs()) {
            throw new IOException("Unable to create " + targetFolder);
        }
        String outputFilename = asset.getFileName();
        if(outputFilename.contains("?")) {
            outputFilename = outputFilename.substring(0, outputFilename.indexOf("?"));
        }
        final File outputFile = new File(targetFolder.getAbsolutePath(), outputFilename);

        SystemUtils.LOG.info("Downloading asset " + asset.getId() + " into " + targetFolder);
        for (int attempt = 1; ; attempt++) {
            checkNotCancelled(asset);
            try {
                return downloadOnce(asset, targetFolder, outputFile);
            } catch (FinalDownloadException e) {
                throw e;
            } catch (IOException e) {
                if (attempt >= DOWNLOAD_ATTEMPTS || Thread.currentThread().isInterrupted()) {
                    throw e;
                }
                SystemUtils.LOG.warning("Download of asset " + asset.getId() + " failed (" + e.getMessage() +
                        "); trying again");
                try {
                    Cancellation.sleep(downloadRetryDelayMs * attempt, "Download of asset " + asset.getId());
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("Download of asset " + asset.getId() + " interrupted");
                }
            }
        }
    }

    /** (an interrupted thread is reported as an InterruptedIOException instead) */
    private static void checkNotCancelled(final Assets.Asset asset) {
        Cancellation.check("Download of asset " + asset.getId());
    }

    /** a download failure that trying again would not change */
    private static final class FinalDownloadException extends IOException {
        FinalDownloadException(final String message) {
            super(message);
        }

        FinalDownloadException(final String message, final Throwable cause) {
            super(message, cause);
        }
    }

    /** for tests */
    void setDownloadRetryDelay(final long ms) {
        downloadRetryDelayMs = ms;
    }

    private File downloadOnce(final Assets.Asset asset, final File targetFolder, final File outputFile) throws IOException {
        final String downloadURL;
        try {
            downloadURL = signURL(asset);
        } catch (CancellationException e) {
            throw e;
        } catch (RuntimeException e) {
            // the signing has made its own attempts
            throw new FinalDownloadException("Unable to sign the download URL of asset " + asset.getId() + ": " +
                    e.getMessage(), e);
        }
        if (downloadURL == null) {
            throw new FinalDownloadException("Unable to sign the download URL of asset " + asset.getId());
        }
        final URLConnection connection = new URL(downloadURL).openConnection();
        connection.setConnectTimeout(DOWNLOAD_CONNECT_TIMEOUT_MS);
        connection.setReadTimeout(DOWNLOAD_READ_TIMEOUT_MS);
        if (connection instanceof HttpURLConnection) {
            final int code = ((HttpURLConnection) connection).getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                ((HttpURLConnection) connection).disconnect();
                final String message = "HTTP " + code + " downloading asset " + asset.getId();
                if (code >= 500 || code == 408 || code == 429) {
                    throw new IOException(message);
                }
                throw new FinalDownloadException(message);
            }
        }
        final long contentLength = connection.getContentLengthLong();
        final File partFile = File.createTempFile("dl_", ".part", targetFolder);
        boolean complete = false;
        try {
            long received = 0;
            try (InputStream in = new BufferedInputStream(connection.getInputStream());
                 OutputStream out = new BufferedOutputStream(new FileOutputStream(partFile))) {
                final byte[] dataBuffer = new byte[65536];
                int bytesRead;
                while ((bytesRead = in.read(dataBuffer)) != -1) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw new InterruptedIOException("Download of asset " + asset.getId() + " interrupted");
                    }
                    checkNotCancelled(asset);
                    out.write(dataBuffer, 0, bytesRead);
                    received += bytesRead;
                }
            }
            if (contentLength >= 0 && received != contentLength) {
                throw new IOException("Download of asset " + asset.getId() + " ended after " + received + " of " +
                        contentLength + " bytes");
            }
            try {
                Files.move(partFile.toPath(), outputFile.toPath(), StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                // Windows refuses to replace a file that is open, e.g. one a concurrent download of the same asset put
                // there: only a complete copy of the same size may stand in for this one
                if (!outputFile.isFile() || outputFile.length() != received) {
                    throw new FinalDownloadException("Unable to replace " + outputFile + " with the download of asset " +
                            asset.getId() + ": " + e.getMessage());
                }
            }
            complete = true;
            return outputFile;
        } finally {
            if (!complete || partFile.exists()) {
                Files.deleteIfExists(partFile.toPath());
            }
        }
    }

    public File downloadItem(StacItem item, File targetFolder) throws IOException {
        File outputFolder = new File(targetFolder, item.getId());
        outputFolder.mkdirs();
        System.out.println("Downloading STAC item " + item.getId() + " to directory " + outputFolder.getAbsolutePath());
        for (String s : item.listAssetIds()) {
            Assets.Asset curAsset = item.getAsset(s);
            downloadAsset(curAsset, outputFolder);
        }
        return outputFolder;
    }

    private JSONArray getAllFeatures(final JSONObject firstPage) throws IOException {
        final JSONArray allFeatures = new JSONArray();
        final Set<String> visited = new HashSet<>();
        JSONObject page = firstPage;
        while (page != null) {
            final Object features = page.get("features");
            if (!(features instanceof JSONArray)) {
                throw new IOException("The STAC server sent an answer without features");
            }
            allFeatures.addAll((JSONArray) features);
            final String next = getNextPage(page);
            if (next == null) {
                break;
            }
            if (!visited.add(next)) {
                throw new IOException("The STAC server repeats the pages of its answer");
            }
            Cancellation.check("Search");
            page = StacComponent.getJSONFromURLStatic(next);
        }
        return allFeatures;
    }

    private static String getNextPage(final JSONObject page) {
        final Object links = page.get(StacComponent.LINKS);
        if (links instanceof JSONArray) {
            for (Object link : (JSONArray) links) {
                if (Objects.equals("next", ((JSONObject) link).get(StacComponent.REL))) {
                    return (String) ((JSONObject) link).get(StacComponent.HREF);
                }
            }
        }
        return null;
    }
}
