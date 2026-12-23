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
package org.esa.snap.engine_utilities.download;

import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.dataop.downloadable.StatusProgressMonitor;
import org.esa.snap.core.dataop.downloadable.FtpDownloader;
import org.esa.snap.core.util.DefaultPropertyMap;
import org.esa.snap.core.util.PropertyMap;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.core.util.io.FileUtils;

import java.io.BufferedInputStream;
import java.io.FileNotFoundException;
import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketException;
import java.net.URL;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/**
 * Retrieves downloadable content
 */
public abstract class DownloadableContentImpl implements DownloadableContent {

    private static final int CONNECT_TIMEOUT_MS = 30000;
    private static final int READ_TIMEOUT_MS = 60000;
    private static final int MAX_REDIRECTS = 5;
    /** after a failed attempt (download error, unusable archive, unreadable file), wait this long before trying again */
    static final long RETRY_DELAY_MS = 60_000;

    /** serialises access to the version files of one folder (shared by every instance using that folder) */
    private static final Map<String, Object> FOLDER_LOCKS = new ConcurrentHashMap<>();

    private File localFile;
    private final File localZipFile;
    private boolean localFileExists = false;   // as found by the last attempt
    private boolean remoteFileExists = true;
    private volatile DownloadableFile contentFile = null;
    private FtpDownloader ftp = null;
    private Map<String, Long> fileSizeMap = null;
    private boolean unrecoverableError = false;
    /** this instance downloaded the archive, so it may delete it when it turns out to be unreadable */
    private boolean downloadedArchive = false;
    /** time of the last attempt that ended without a content file; 0 = none */
    private long lastFailedAttempt = 0;

    private final URL remoteURL;

    private int remoteVersion = 0;

    private final static String versionFileName = "contentVersion.txt";

    public DownloadableContentImpl(final File localFile,
                                   final URL remoteURL, final String archiveExt) {
        this.remoteURL = asFolderURL(remoteURL);

        this.localFile = localFile;
        this.localZipFile = FileUtils.exchangeExtension(localFile, archiveExt);
    }

    /**
     * The remote URL is a folder: file names are appended to it. A configured path without the trailing '/'
     * (e.g. ".../orbits/Doris/vor") made ".../Doris/vor2008.zip", which does not exist. URLs with a query (signed
     * URLs) or whose last segment looks like a file name (STAC asset URLs) are left alone.
     */
    static URL asFolderURL(final URL url) {
        if (url == null || url.getQuery() != null || url.getPath().endsWith("/")) {
            return url;
        }
        final String path = url.getPath();
        if (path.substring(path.lastIndexOf('/') + 1).contains(".")) {
            return url;
        }
        try {
            return new URL(url.toString() + '/');
        } catch (java.net.MalformedURLException e) {
            return url;
        }
    }

    public void dispose() {
        try {
            if (ftp != null)
                ftp.disconnect();
            ftp = null;
            if (contentFile != null) {
                contentFile.dispose();
            }
            contentFile = null;
        } catch (Exception e) {
            //
        }
    }

    public final DownloadableFile getContentFile() throws IOException {
        if (contentFile == null) {
            findFile();   // cheap while a recent attempt failed (see RETRY_DELAY_MS)
        }
        return contentFile;
    }

    /** for tests: as if {@link #RETRY_DELAY_MS} had passed since the last failed attempt */
    protected synchronized void forgetFailedAttempt() {
        lastFailedAttempt = 0;
    }

    public String getFileName() {
        return localFile.getName();
    }

    /**
     * @return true if the last attempt found no local copy and the server answered that the file does not exist
     * (HTTP 404/410 or FTP file-not-found): the content is not available, as opposed to a download that failed
     */
    protected final synchronized boolean isRemoteFileMissing() {
        return !remoteFileExists && !localFileExists;
    }

    protected abstract DownloadableFile createContentFile(final File dataFile);

    private boolean findLocalFile() {
        return (localFile.exists() && localFile.isFile()) || (localZipFile.exists() && localZipFile.isFile());
    }

    private boolean getRemoteFile() throws IOException {
        if(remoteURL == null) {
            throw new IOException("DownloadableContent: Remote archive url not set");
        }
        if (remoteURL.getProtocol().contains("http")) {
            try {
                boolean newVersionAvailable = checkForNewRemoteHttpFile(remoteURL, localZipFile);
                if(newVersionAvailable) {
                    // the version is recorded only after a complete download: a failed download must not make
                    // the next run believe it already has this version
                    downloadFile(new URL(remoteURL.toString() + localZipFile.getName()), localZipFile);
                    downloadedArchive = true;
                    saveNewVersion(localZipFile);
                    return true;
                }
            } catch (RemoteNotFoundException e) {
                SystemUtils.LOG.warning("Not found: " + remoteURL + localZipFile.getName());
                remoteFileExists = false;
                return false;
            } catch (Exception e) {
                // network trouble, server error, a local I/O error, ...: try again later (see findFile), not never
                SystemUtils.LOG.warning("http error:" + e.getMessage() + " on " + remoteURL.toString() + localZipFile.getName());
                return false;
            }
        } else {
            return getRemoteFTPFile(remoteURL);
        }
        return false;
    }

    private static Object folderLock(final File folder) {
        return FOLDER_LOCKS.computeIfAbsent(folder.getAbsolutePath(), k -> new Object());
    }

    /**
     * Fetches the remote version list into a temporary file of its own (no lock is held during the network request:
     * with a stalled network the tiles of one folder used to wait for each other, up to 90 s each) and compares it
     * with the recorded local version.
     */
    private boolean checkForNewRemoteHttpFile(final URL remoteURL, final File localZipFile) throws IOException {
        final File folder = localZipFile.getAbsoluteFile().getParentFile();
        if (!folder.isDirectory() && !folder.mkdirs()) {
            throw new IOException("Unable to create " + folder);
        }
        final File remoteVersionFile = File.createTempFile("remote_", ".txt", folder);
        try {
            try {
                downloadTo(new URL(remoteURL.toString() + "remote_" + versionFileName), remoteVersionFile);
            } catch (Exception e) {
                // no remote version list: treat the archive as new
                return true;
            }
            final PropertyMap remoteVersionMap = new DefaultPropertyMap();
            remoteVersionMap.load(remoteVersionFile.toPath());
            remoteVersion = remoteVersionMap.getPropertyInt(localZipFile.getName());

            final int localVersion;
            synchronized (folderLock(folder)) {   // saveNewVersion writes it under the same lock
                final File localVersionFile = new File(folder, versionFileName);
                if (!localVersionFile.exists()) {
                    return true;
                }
                final PropertyMap localVersionMap = new DefaultPropertyMap();
                localVersionMap.load(localVersionFile.toPath());
                localVersion = localVersionMap.getPropertyInt(localZipFile.getName());
            }
            // the recorded version only counts while the archive is still there (it may have been discarded as
            // unreadable, renamed to *.corrupt or deleted by the user)
            return !(remoteVersion != 0 && localVersion != 0 && remoteVersion == localVersion && localZipFile.isFile());
        } finally {
            Files.deleteIfExists(remoteVersionFile.toPath());
        }
    }

    private void saveNewVersion(final File localZipFile) throws IOException {
        if(remoteVersion == 0)
            return;
        synchronized (folderLock(localZipFile.getParentFile())) {
            saveNewVersionLocked(localZipFile);
        }
    }

    private void saveNewVersionLocked(final File localZipFile) throws IOException {

        final File localVersionFile = new File(localZipFile.getParent(), versionFileName);
        final PropertyMap localVersionMap = new DefaultPropertyMap();
        if(localVersionFile.exists()) {
            localVersionMap.load(localVersionFile.toPath());
        }

        localVersionMap.setPropertyInt(localZipFile.getName(), remoteVersion);
        localVersionMap.store(localVersionFile.toPath(), "");
    }

    private synchronized void findFile() throws IOException {
        if (contentFile != null) return;
        if (lastFailedAttempt != 0 && System.currentTimeMillis() - lastFailedAttempt < RETRY_DELAY_MS) {
            // failed a moment ago (download error, unusable archive, unreadable file): don't download or probe again
            // for every tile or pixel that asks
            return;
        }
        try {
            // the local folder first, on every attempt: another instance (or the user) may have put the file there
            // since the last one failed
            localFileExists = findLocalFile();
            if (localFileExists) {
                getLocalFile();
            }
            if (contentFile == null && remoteFileExists && getRemoteFile()) {
                getLocalFile();
            }
            if (contentFile == null && !remoteFileExists && localFileExists) {
                SystemUtils.LOG.warning("Unable to read product " + localFile.getAbsolutePath());
            }
        } catch (Exception e) {
            SystemUtils.LOG.warning(e.getMessage());
            contentFile = null;
            if (unrecoverableError) {
                throw new IOException(e);
            }
        } finally {
            if (contentFile == null) {
                // also after an Error (e.g. OutOfMemoryError from a reader): retried in a minute, not per pixel
                lastFailedAttempt = System.currentTimeMillis();
            }
        }
    }

    private void getLocalFile() throws IOException {
        File dataFile = localFile;
        if (!dataFile.exists())
            dataFile = getFileFromZip(localZipFile);
        if (dataFile != null) {
            contentFile = createContentFile(dataFile);
        }
    }

    /**
     * Downloads {@code remoteURL + localZipFile.getName()} next to {@code localZipFile}.
     *
     * @return the downloaded file, or null if the download failed (the failure is logged)
     */
    public static File getRemoteHttpFile(final URL remoteURL, final File localZipFile) throws IOException {
        final String remotePath = remoteURL.toString() + localZipFile.getName();
        SystemUtils.LOG.info("http retrieving " + remotePath);
        try {
            return downloadFile(new URL(remotePath), localZipFile);
        } catch (IOException e) {
            SystemUtils.LOG.log(Level.SEVERE, "Failed to download remote file " + remotePath, e);
            return null;
        }
    }

    /**
     * Downloads a file from the specified URL to the specified local target directory.
     * The method uses a progress monitor to visualize the download process.
     * <p>
     * The data is written to a temporary file next to the target and moved into place only when complete, so
     * another thread or process never sees a partial file under the final name. A download that ends before
     * the announced Content-Length is reported as an error.
     *
     * @param fileUrl      the URL of the file to be downloaded
     * @param localZipFile the target file
     * @return File the downloaded file
     * @throws java.io.IOException if an I/O error occurs
     */
    static File downloadFile(final URL fileUrl, final File localZipFile) throws IOException {
        return downloadTo(fileUrl, new File(localZipFile.getParentFile(), new File(fileUrl.getFile()).getName()));
    }

    /** downloads to exactly {@code outputFile} (see {@link #downloadFile}) */
    static File downloadTo(final URL fileUrl, final File outputFile) throws IOException {
        final File outputDir = outputFile.getParentFile();
        if (!outputDir.exists() && !outputDir.mkdirs()) {
            SystemUtils.LOG.severe("Unable to create folders in " + outputDir);
        }
        final URLConnection urlConnection = openFollowingRedirects(fileUrl);
        final long contentLength = urlConnection.getContentLengthLong();   // -1 when not announced

        // a short temporary name: <name><random>.part could exceed the 255 character limit for long names
        final File partFile = File.createTempFile("dl_", ".part", outputDir);
        final StatusProgressMonitor pm = new StatusProgressMonitor(StatusProgressMonitor.TYPE.DATA_TRANSFER);
        boolean complete = false;
        try {
            pm.beginTask("Downloading " + outputFile.getName() + "... ",
                    contentLength > 0 && contentLength <= Integer.MAX_VALUE ? (int) contentLength : ProgressMonitor.UNKNOWN);
            long received = 0;
            try (InputStream is = new BufferedInputStream(urlConnection.getInputStream());
                 OutputStream os = new BufferedOutputStream(new FileOutputStream(partFile))) {
                final byte[] buf = new byte[32768];
                int n;
                while ((n = is.read(buf)) > -1) {
                    os.write(buf, 0, n);
                    received += n;
                    pm.worked(n);
                }
            }
            if (contentLength >= 0 && received != contentLength) {
                throw new IOException("Download of " + fileUrl + " ended after " + received + " of " +
                        contentLength + " bytes");
            }
            moveIntoPlace(partFile, outputFile);
            complete = true;
        } finally {
            if (!complete) {
                partFile.delete();
            }
            pm.done();
        }
        return outputFile;
    }

    /**
     * Opens the URL with timeouts. For http(s), the response must be 200 (404/410 give FileNotFoundException, other
     * codes an IOException), and redirects are followed also from http to https, which HttpURLConnection does not do
     * by itself - the redirect page used to be saved as the file.
     */
    static URLConnection openFollowingRedirects(final URL fileUrl) throws IOException {
        URL url = fileUrl;
        for (int i = 0; i <= MAX_REDIRECTS; i++) {
            final URLConnection connection = url.openConnection();
            // without timeouts a stalled server or proxy blocks every caller waiting for this file
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            if (!(connection instanceof HttpURLConnection)) {
                return connection;
            }
            final HttpURLConnection http = (HttpURLConnection) connection;
            http.setInstanceFollowRedirects(false);
            final int code = http.getResponseCode();
            if (code == HttpURLConnection.HTTP_OK) {
                return http;
            }
            if (code >= 300 && code < 400 && http.getHeaderField("Location") != null) {
                final URL next = new URL(url, http.getHeaderField("Location"));
                final String scheme = next.getProtocol().toLowerCase(java.util.Locale.ROOT);
                // never to file:, jar:, ftp:, ... (a file://host/share redirect would also make Windows send the
                // user's credentials to that host), and never from https down to http
                if (!scheme.equals("http") && !scheme.equals("https")) {
                    throw new IOException("Refusing redirect to " + next);
                }
                if (url.getProtocol().equals("https") && !scheme.equals("https")) {
                    throw new IOException("Refusing redirect from https to " + next);
                }
                http.disconnect();
                url = next;
                continue;
            }
            http.disconnect();
            if (code == HttpURLConnection.HTTP_NOT_FOUND || code == HttpURLConnection.HTTP_GONE) {
                throw new RemoteNotFoundException(url + " (HTTP " + code + ")");
            }
            throw new IOException(url + ": HTTP " + code);
        }
        throw new IOException("Too many redirects for " + fileUrl);
    }

    /** the server says the file does not exist (HTTP 404/410), as opposed to a local FileNotFoundException */
    static final class RemoteNotFoundException extends FileNotFoundException {
        RemoteNotFoundException(final String message) {
            super(message);
        }
    }

    /**
     * The cache folder for the content extracted from the archives of one local folder: named after the folder and a
     * hash of its full path, so two datasets with equally named folders and tiles don't share extracted files.
     */
    static File cacheFolderFor(final File localFile) {
        final File parent = localFile.getAbsoluteFile().getParentFile();
        if (parent == null) {
            return new File(SystemUtils.getCacheDir(), "content");
        }
        return new File(SystemUtils.getCacheDir(),
                parent.getName() + '-' + Integer.toHexString(parent.getPath().hashCode()));
    }

    private static void moveIntoPlace(final File partFile, final File outputFile) throws IOException {
        try {
            Files.move(partFile.toPath(), outputFile.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            // e.g. Windows refuses to replace a file another process has open: a concurrent download of the
            // same file finished first, so use that one
            if (outputFile.isFile()) {
                SystemUtils.LOG.warning("Could not replace " + outputFile + " with the new download (" + e +
                        "); using the existing file");
                Files.deleteIfExists(partFile.toPath());
            } else {
                throw e;
            }
        }
    }

    private boolean getRemoteFTPFile(final URL remoteURL) throws IOException {
        try {
            if (ftp == null) {
                ftp = new FtpDownloader(remoteURL.getHost());
                fileSizeMap = FtpDownloader.readRemoteFileList(ftp, remoteURL.getHost(), remoteURL.getPath());
            }

            final String remoteFileName = localZipFile.getName();
            final Long fileSize = fileSizeMap.get(remoteFileName);

            final FtpDownloader.FTPError result = ftp.retrieveFile(remoteURL.getPath() + remoteFileName, localZipFile, fileSize);
            if (result == FtpDownloader.FTPError.OK) {
                return true;
            } else {
                if (result == FtpDownloader.FTPError.FILE_NOT_FOUND) {
                    remoteFileExists = false;
                } else {
                    resetFtp();
                }
                localZipFile.delete();
            }
            return false;
        } catch (SocketException e) {
            resetFtp();
            unrecoverableError = true;
            throw e;
        } catch (Exception e) {
            SystemUtils.LOG.warning(e.getMessage());
            if (ftp == null) {
                // allow to continue; not "the file does not exist": tried again later, see findFile
                unrecoverableError = false;
                throw new IOException("Failed to connect to FTP " + remoteURL.getHost() + '\n' + e.getMessage());
            }
            resetFtp();
        }
        return false;
    }

    // Only the connection, for the next attempt: subclasses may take dispose() as their end
    private void resetFtp() {
        try {
            if (ftp != null) {
                ftp.disconnect();
            }
        } catch (Exception e) {
            SystemUtils.LOG.fine("Error closing the FTP connection: " + e.getMessage());
        }
        ftp = null;
    }

    /**
     * Extracts the content file from the zip into the cache folder (a subfolder per content folder, so datasets with
     * the same tile names don't collide). The extraction goes to a temporary file that is moved into place only when
     * complete: a failure never leaves an empty or partial file that later calls would take as valid. The zip is
     * deleted only when it is unreadable and this instance downloaded it; a zip that was already on disk is renamed
     * to *.corrupt instead, so it can be downloaded again without destroying the user's file.
     */
    private File getFileFromZip(final File dataFile) throws IOException {
        final String ext = FileUtils.getExtension(dataFile.getName());
        if (".zip".equalsIgnoreCase(ext)) {
            final String baseName = localFile.getName();
            final File cacheFolder = cacheFolderFor(localFile);
            final File newFile = new File(cacheFolder, baseName);
            // reuse an earlier extraction only if it is not older than the archive (a new version may have been
            // downloaded since)
            if (newFile.isFile() && newFile.length() > 0 && newFile.lastModified() >= dataFile.lastModified())
                return newFile;

            final ZipFile zipFile;
            try {
                zipFile = new ZipFile(dataFile);
            } catch (ZipException e) {
                // only a damaged archive is discarded; any other error (locked, too many open files, ...) says nothing
                // about the archive: findFile logs it and tries again later
                SystemUtils.LOG.warning("Unreadable archive " + dataFile + ": " + e.getMessage());
                discardUnreadableArchive(dataFile);
                return null;
            }
            try (ZipFile zip = zipFile) {
                ZipEntry zipEntry = zip.getEntry(baseName);
                if (zipEntry == null) {
                    zipEntry = zip.getEntry(baseName.toLowerCase(java.util.Locale.ROOT));
                    if (zipEntry == null) {
                        final String folderName = FileUtils.getFilenameWithoutExtension(dataFile.getName());
                        zipEntry = zip.getEntry(folderName + '/' + localFile.getName());
                    }
                }
                if (zipEntry == null) {
                    localFileExists = false;
                    SystemUtils.LOG.warning("Entry '" + baseName + "' not found in zip file " + dataFile);
                    return null;
                }

                if (!cacheFolder.isDirectory() && !cacheFolder.mkdirs()) {
                    throw new IOException("Unable to create " + cacheFolder);
                }
                final File partFile = File.createTempFile("unz", ".part", cacheFolder);
                boolean complete = false;
                try {
                    // ZipFile, unlike ZipInputStream, does not compare the checksum
                    final CRC32 crc = new CRC32();
                    try (InputStream zipInputStream = new CheckedInputStream(zip.getInputStream(zipEntry), crc)) {
                        Files.copy(zipInputStream, partFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    }
                    if (zipEntry.getCrc() != -1 && zipEntry.getCrc() != crc.getValue()) {
                        throw new ZipException("wrong checksum");
                    }
                    moveIntoPlace(partFile, newFile);
                    complete = true;
                } finally {
                    if (!complete) {
                        partFile.delete();
                    }
                }
                return newFile;
            } catch (ZipException | EOFException e) {
                // a damaged entry
                SystemUtils.LOG.warning("Unable to extract " + baseName + " from " + dataFile + ": " + e.getMessage());
                discardUnreadableArchive(dataFile);
                return null;
            } catch (IOException e) {
                // e.g. the cache disk is full or not writable: the archive is good, keep it and don't download it again
                throw new IOException("Unable to extract " + baseName + " from " + dataFile + " to " + cacheFolder + ": "
                        + e.getMessage(), e);
            }
        }
        return dataFile;
    }

    /**
     * For content that is the archive itself: the archive turned out to be damaged. Discards it, so that
     * {@link #getContentFile()} can download it again: at once if it was already on disk, after
     * {@link #RETRY_DELAY_MS} if this instance has just downloaded it (the server would send the same again).
     */
    final synchronized void discardDamagedArchive(final File archive) {
        contentFile = null;
        lastFailedAttempt = downloadedArchive ? System.currentTimeMillis() : 0;
        discardUnreadableArchive(archive);
    }

    private void discardUnreadableArchive(final File archive) {
        try {
            if (downloadedArchive) {
                Files.deleteIfExists(archive.toPath());
            } else {
                final File corrupt = new File(archive.getPath() + ".corrupt");
                // replaces an older *.corrupt: a failed rename would keep the damaged archive in use forever
                Files.move(archive.toPath(), corrupt.toPath(), StandardCopyOption.REPLACE_EXISTING);
                SystemUtils.LOG.warning("Renamed unreadable " + archive + " to " + corrupt.getName());
            }
        } catch (IOException e) {
            SystemUtils.LOG.warning("Unable to discard the unreadable archive " + archive + ": " + e);
        }
    }
}
