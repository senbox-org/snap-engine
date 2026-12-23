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
package org.esa.snap.core.dataop.dem;

import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.dataio.ProductReaderPlugIn;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.dataop.downloadable.DownloadStatusManager;
import org.esa.snap.core.dataop.downloadable.StatusProgressMonitor;
import org.esa.snap.core.dataop.downloadable.FtpDownloader;
import eu.esa.snap.core.util.ProgressMonitorContext;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.core.util.io.FileUtils;
import org.esa.snap.core.util.io.TiffFiles;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketException;
import java.net.URL;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipEntry;
import java.util.logging.Level;
import java.util.zip.ZipFile;

/**
 * Holds information about a dem file.
 * <p>
 * {@link #getTile()} returns null only where there is no DEM tile (the server says so, or the file is disposed). A
 * tile that exists but could not be fetched or read is an IOException, also while no new attempt is made, so that a
 * failure never ends up as no-data in a product.
 */
public abstract class ElevationFile {

    private static final long TRANSIENT_FAILURE_BACKOFF_NANOS = TimeUnit.MINUTES.toNanos(1);
    private static final int MAX_HTTP_REDIRECTS = 5;
    // Immediate retries for fast transient failures only (see RemoteDemAccess.isRetryable)
    private static final long[] REMOTE_RETRY_DELAYS_MILLIS = {1000L, 3000L};
    // After this many failed fetch attempts (each followed by the backoff) the file stops trying for good
    static final int MAX_FAILED_REMOTE_CYCLES = 3;
    // ... and in any case once it has kept failing this long, attempts skipped for an unreachable host included
    private static final long GIVE_UP_AFTER_NANOS = TimeUnit.MINUTES.toNanos(10);

    protected File localFile;
    protected File localZipFile;
    protected final ProductReader productReader;
    private volatile boolean localFileExists = false;
    protected volatile boolean remoteFileExists = true;
    // volatile: getTile() reads it without a lock on every DEM sample, from many threads
    protected volatile ElevationTile tile = null;
    private volatile boolean disposed = false;
    private volatile long lastFailureTimeNanos = Long.MIN_VALUE;
    private FtpDownloader ftp = null;
    private Map<String, Long> fileSizeMap = null;
    private boolean unrecoverableError = false;
    private int failedRemoteCycles = 0;
    private long firstFailedCycleNanos = Long.MIN_VALUE;
    private long lastFailedCycleNanos = Long.MIN_VALUE;
    // an unreadable cached file renamed to <name>.bad while a fresh copy is downloaded (see discardUnreadableLocalFile)
    private boolean cachedCopySetAside = false;
    // Counts discards that led to a new copy, or whose file could not be replaced: an offline session must not use
    // them up
    private int discardedLocalFiles = 0;
    // When a set-aside copy was put back after a failed re-download: until the backoff is over it is served as it is
    private long restoredAtNanos = Long.MIN_VALUE;
    // Why there is no tile although there should be one; null if there is a tile or none exists. Guarded by this;
    // threads without the lock get it from noTile
    private IOException failure = null;
    // What getTile() answers without taking the lock while there is no tile. Published as one object when an attempt
    // has ended, so no thread can see half of a state change and take a failed tile for a missing one
    private volatile NoTile noTile = null;
    // While a download is to replace a local copy: "not found" then does not mean that there is no tile
    private volatile boolean replacingLocalCopy = false;
    private volatile boolean closing = false;
    private boolean completenessChecked = false;
    // Set-aside copies of files being downloaded again by some model of this session: not stranded ones
    private static final Set<Path> SET_ASIDE_IN_USE = ConcurrentHashMap.newKeySet();
    // A re-downloaded file that is unreadable again points at the server copy: stop after this many
    static final int MAX_DISCARDED_LOCAL_FILES = 2;

    public ElevationFile(final File localFile, final ProductReader reader) {
        this.localFile = localFile;
        this.localZipFile = new File(localFile.getParentFile(),
                FileUtils.getFilenameWithoutExtension(localFile) + ".zip");
        this.productReader = reader;
    }

    public void dispose() {
        closing = true;   // ends a running download, which holds the lock
        disposeLocked();
    }

    private synchronized void disposeLocked() {
        disposed = true;
        // a re-download that never finished (cancelled run, closed session) must not leave the cached copy aside
        restoreSetAsideCopy(false);
        try {
            if (ftp != null) {
                ftp.disconnect();
                ftp = null;
            }
        } catch (Exception e) {
            SystemUtils.LOG.fine("Error disconnecting FTP for " + getFileName() + ": " + e.getMessage());
        }
        final ElevationTile current = tile;
        if (current != null) {
            tile = null;
            try {
                current.dispose();
            } catch (Exception e) {
                SystemUtils.LOG.fine("Error disposing tile " + getFileName() + ": " + e.getMessage());
            }
        }
    }

    public String getFileName() {
        return localFile.getName();
    }

    public final ElevationTile getTile() throws IOException {
        // Hot path, called per DEM sample: no cancellation check when nothing has to be loaded.
        final ElevationTile loaded = tile;
        final NoTile state = noTile;   // read once: another thread may load the tile meanwhile
        if (loaded != null ? !loaded.isDisposed() : disposed || answers(state)) {
            return loaded != null ? loaded : absentOrFailed(state);
        }
        return getTile(ProgressMonitorContext.getCurrentProgressMonitor());
    }

    public final ElevationTile getTile(ProgressMonitor progressMonitor) throws IOException {
        // Cancellation is checked where the time goes: when a tile has to be found, downloaded or read.
        final ElevationTile loaded = tile;
        final NoTile state = noTile;   // read once: another thread may load the tile meanwhile
        if (loaded != null ? !loaded.isDisposed() : disposed || answers(state)) {
            return loaded != null ? loaded : absentOrFailed(state);
        }
        // A tile may have been disposed by BaseElevationModel#updateCache's LRU
        // eviction while this ElevationFile still holds a reference to it. Treat
        // the disposed reference as absent and reload, otherwise getSample() reads
        // through a Band whose backing Product is gone — yielding garbage.
        try (ProgressMonitorContext.Scope ignored = ProgressMonitorContext.use(progressMonitor)) {
            ProgressMonitorContext.checkCanceled(progressMonitor);
            return reloadIfAbsentOrDisposed(progressMonitor);
        }
    }

    // One lock for the check, the reset and the load, and the result returned from a local: done
    // unlocked, a second thread that also saw the disposed tile could reset the field after the first
    // thread had loaded the new tile, and the first would return null - "no DEM here" - for a tile
    // that exists.
    private synchronized ElevationTile reloadIfAbsentOrDisposed(ProgressMonitor progressMonitor) throws IOException {
        if (disposed) {
            return null;
        }
        final ElevationTile current = tile;
        if (current != null && !current.isDisposed()) {
            return current;
        }
        tile = null;
        if (answers(noTile)) {
            return absentOrFailed(noTile);
        }
        try {
            getFile(progressMonitor);
        } finally {
            replacingLocalCopy = false;
            final boolean forGood = !remoteFileExists && !localFileExists;
            noTile = tile == null && (forGood || lastFailureTimeNanos != Long.MIN_VALUE)
                    ? new NoTile(failure, forGood, lastFailureTimeNanos) : null;
        }
        return tile != null ? tile : absentOrFailed(new NoTile(failure, false, 0));
    }

    private static final class NoTile {
        /** null if there is no tile here at all */
        private final IOException failure;
        private final boolean forGood;
        private final long sinceNanos;

        private NoTile(final IOException failure, final boolean forGood, final long sinceNanos) {
            this.failure = failure;
            this.forGood = forGood;
            this.sinceNanos = sinceNanos;
        }
    }

    /** @return true if no new attempt is made (yet) to get the tile */
    private boolean answers(final NoTile state) {
        return state != null && (state.forGood || System.nanoTime() - state.sinceNanos < getFailureBackoffNanos());
    }

    /** @return null if there is no tile here; throws if there should be one */
    private ElevationTile absentOrFailed(final NoTile state) throws IOException {
        final IOException e = state != null ? state.failure : null;
        if (e != null && !disposed) {
            throw new IOException("DEM tile " + getFileName() + " is not available: " + e.getMessage(), e);
        }
        return null;
    }

    /**
     * @return how long a file whose fetch failed keeps failing before it is tried again
     */
    protected long getFailureBackoffNanos() {
        return TRANSIENT_FAILURE_BACKOFF_NANOS;
    }

    protected ElevationTile createTile(final Product product) throws IOException {
        return null;
    }

    protected boolean findLocalFile() {
        return (localFile.exists() && localFile.isFile()) || (localZipFile.exists() && localZipFile.isFile());
    }

    private synchronized void getFile(ProgressMonitor progressMonitor) throws IOException {
        Exception localError = null;
        boolean downloaded = false;
        failure = null;
        try {
            if (tile != null) return;
            if (!localFileExists) {
                // looked at again in every attempt: it may be repaired, and as long as it is there the tile exists
                adoptStrandedCopies();
                localFileExists = findLocalFile();
            }
            ProgressMonitorContext.checkCanceled(progressMonitor);
            if (localFileExists) {
                try {
                    getLocalFile();
                } catch (IOException | RuntimeException e) {
                    if (e instanceof CancellationException || !remoteFileExists || isProgrammingError(e)) {
                        throw e;
                    }
                    SystemUtils.LOG.warning("Cached DEM file " + localFile.getName() + " is unreadable ("
                                                    + e.getMessage() + "); downloading it again");
                    localError = e;
                    failure = asIOException(e);   // stays the reason if the download finds nothing to fetch
                }
                if (tile == null && remoteFileExists) {
                    // unreadable cached copy (e.g. truncated by an older downloader): replace it now
                    // instead of serving no-data until the next cycle
                    localFileExists = false;
                }
            }
            if (tile == null && !localFileExists && remoteFileExists) {
                replacingLocalCopy = localError != null || cachedCopySetAside;
                if (getRemoteFileRetrying(progressMonitor)) {
                    downloaded = true;
                    completenessChecked = false;
                    getLocalFile();
                } else if (replacingLocalCopy) {
                    // The server has no such tile, but there is one: no no-data tile may stand in for it
                    tile = null;
                    if (remoteFileExists) {
                        // "not found" is told by remoteFileExists; this was a failure, e.g. of an FTP transfer
                        throw new IOException("the download failed", localError);
                    }
                    if (cachedCopySetAside) {
                        failure = new IOException("its local file is damaged, and the server does not have it");
                        restoreSetAsideCopy(false);
                        getLocalFile();   // its other blocks are good, the damaged one stays an error
                    }
                }
            }
            if (tile != null) {
                failure = null;
                lastFailureTimeNanos = Long.MIN_VALUE;
                if (downloaded || restoredAtNanos == Long.MIN_VALUE) {
                    // a cached copy put back after a failed download is no success of the download
                    failedRemoteCycles = 0;
                    firstFailedCycleNanos = Long.MIN_VALUE;
                    restoredAtNanos = Long.MIN_VALUE;
                }
                if (cachedCopySetAside) {
                    if (localFile.exists() || localZipFile.exists()) {
                        discardedLocalFiles++;
                        dropSetAsideCopy();
                    } else {
                        // served without a local file (e.g. a no-data tile for "not found"): keep the cached copy
                        restoreSetAsideCopy(false);
                    }
                }
            } else {
                if (!remoteFileExists && localFileExists) {
                    SystemUtils.LOG.severe("Unable to read product " + localFile.getAbsolutePath());
                    failure = new IOException("unable to read " + localFile);
                } else if (remoteFileExists) {
                    failure = new IOException("the download gave no readable file", localError);
                    recordFailedCycle(true);
                }
                // else with a localError: nothing to download, but the local data is unreadable, not missing
                localFileExists = false;
                restoreSetAsideCopy(downloaded);
            }
        } catch (CancellationException e) {
            restoreSetAsideCopy(downloaded); // a cancelled re-download must not cost the cached copy
            throw e;
        } catch (IOException | RuntimeException e) {
            // RuntimeException too: a corrupt file can make a reader throw one, and it must count as a failure
            // (backoff, then give up) instead of being read again on every sample
            tile = null;
            localFileExists = false;
            failure = asIOException(e);
            if (closing) {
                restoreSetAsideCopy(downloaded);   // dispose() does not know that the new copy is no good
                return;
            }
            if (isProgrammingError(e)) {
                // a bug, not a bad file: downloading again cannot help, so fail once, loudly
                SystemUtils.LOG.log(Level.SEVERE, "DEM tile " + getFileName() + " cannot be read", e);
                remoteFileExists = false;
                lastFailureTimeNanos = Long.MIN_VALUE;
            } else if (RemoteDemAccess.isHostUnavailable(e)) {
                SystemUtils.LOG.fine("DEM tile " + getFileName() + ": " + e.getMessage());
            } else if (e instanceof RuntimeException) {
                SystemUtils.LOG.log(Level.SEVERE, "DEM tile " + getFileName() + ": " + e, e);
            } else {
                SystemUtils.LOG.severe("DEM tile " + getFileName() + ": " + e.getMessage());
            }
            if (remoteFileExists) {
                // an attempt skipped because the host is down is no real try: it counts only towards the deadline
                recordFailedCycle(!RemoteDemAccess.isHostUnavailable(e));
            }
            restoreSetAsideCopy(downloaded);
            if (e.getCause() instanceof UnsupportedOperationException) {
                unrecoverableError = true;
            }
            if (unrecoverableError) {
                throw e;
            }
        }
    }

    /**
     * Starts the backoff after a failed fetch, or gives up on the file for good after
     * {@link #MAX_FAILED_REMOTE_CYCLES} failed attempts in a row, or once it has kept failing for
     * {@link #getGiveUpAfterNanos()}, so an unreachable tile is not retried forever. Attempts skipped while the
     * host is marked down are not counted, so a short outage does not use up a tile's attempts, but the
     * deadline still ends them.
     */
    private void recordFailedCycle(final boolean realAttempt) {
        final long now = System.nanoTime();
        if (firstFailedCycleNanos == Long.MIN_VALUE
                || now - lastFailedCycleNanos > getGiveUpAfterNanos()) {
            // first failure, or the previous one is so long ago that this is a new outage: the deadline starts
            // again, but real attempts keep counting until one succeeds, so a rarely used tile cannot retry forever
            firstFailedCycleNanos = now;
        }
        lastFailedCycleNanos = now;
        if (realAttempt) {
            failedRemoteCycles++;
        }
        if (failedRemoteCycles >= MAX_FAILED_REMOTE_CYCLES || now - firstFailedCycleNanos >= getGiveUpAfterNanos()) {
            remoteFileExists = false;
            lastFailureTimeNanos = Long.MIN_VALUE;
            SystemUtils.LOG.warning("Giving up on DEM tile " + getFileName() + " after "
                                            + (failedRemoteCycles >= MAX_FAILED_REMOTE_CYCLES
                                               ? failedRemoteCycles + " failed attempts"
                                               : TimeUnit.NANOSECONDS.toMinutes(now - firstFailedCycleNanos)
                                                 + " minutes of failures (host unreachable)")
                                            + "; it is not tried again in this session");
        } else {
            lastFailureTimeNanos = now;
        }
    }

    /**
     * @return how long a file may keep failing before it gives up, whatever the number of attempts
     */
    protected long getGiveUpAfterNanos() {
        return GIVE_UP_AFTER_NANOS;
    }

    /**
     * Retries a failed download immediately only for fast transient failures (connection reset, HTTP 5xx/429,
     * truncated body), at most {@code REMOTE_RETRY_DELAYS_MILLIS.length} times. Timeouts, unreachable hosts and
     * permanent HTTP errors are not retried here: the retries run while this file is locked, so they would
     * stall every thread that needs the tile. "Not found" (false) is final.
     */
    private Boolean getRemoteFileRetrying(final ProgressMonitor progressMonitor) throws IOException {
        for (int attempt = 0; ; attempt++) {
            try {
                return getRemoteFile(progressMonitor);
            } catch (IOException e) {
                if (attempt >= REMOTE_RETRY_DELAYS_MILLIS.length || !remoteFileExists || closing
                        || e.getCause() instanceof UnsupportedOperationException || !RemoteDemAccess.isRetryable(e)) {
                    throw e;
                }
                SystemUtils.LOG.warning("Retrying download of " + getFileName() + " after: " + e.getMessage());
                try {
                    Thread.sleep(REMOTE_RETRY_DELAYS_MILLIS[attempt]);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
                ProgressMonitorContext.checkCanceled(progressMonitor);
            }
        }
    }

    /**
     * Called when the tile built from the cached file fails to read data although its header was fine (e.g. a
     * damaged one). Disposes the tile and sets the cached file aside as {@code <name>.bad} so the next access
     * downloads it again, instead of every run failing on the same block. If that download fails the cached copy is
     * put back; once a new copy is in place the old one is deleted. Gives up after
     * {@link #MAX_DISCARDED_LOCAL_FILES} new copies. When there is nothing to download, or a download has just failed,
     * the tile stays in use: its other blocks are good. Local-only DEM files are never touched.
     *
     * @param failedTile the tile whose read failed: a late report about a tile that was already replaced is
     *                   ignored, so it cannot discard a freshly downloaded good file
     */
    protected synchronized void discardUnreadableLocalFile(final ElevationTile failedTile, final Exception cause) {
        if (disposed || failedTile == null || failedTile != tile) {
            return;
        }
        if (!remoteFileExists) {
            SystemUtils.LOG.severe("DEM file " + localFile.getAbsolutePath() + " is partly unreadable: " + cause);
            return;
        }
        if (restoredAtNanos != Long.MIN_VALUE && System.nanoTime() - restoredAtNanos < getFailureBackoffNanos()) {
            return;
        }
        if (discardedLocalFiles >= MAX_DISCARDED_LOCAL_FILES) {
            remoteFileExists = false;
            SystemUtils.LOG.warning("Giving up on DEM tile " + getFileName() + ": unreadable again after "
                                            + MAX_DISCARDED_LOCAL_FILES + " downloads (" + cause + ")");
            return;
        }
        final ElevationTile current = tile;
        tile = null;
        try {
            current.dispose();
        } catch (Exception e) {
            SystemUtils.LOG.fine("Error disposing tile " + getFileName() + ": " + e.getMessage());
        }
        localFileExists = false;
        boolean inUse = false;
        // Set aside, not deleted: if the new download fails (offline, server down) the old copy is put back, so a
        // read error that was transient (network share, antivirus lock) cannot cost a good cached file.
        for (File f : new File[]{localFile, localZipFile}) {
            if (f.exists()) {
                try {
                    SET_ASIDE_IN_USE.add(setAsidePath(f));
                    Files.move(f.toPath(), setAsidePath(f), StandardCopyOption.REPLACE_EXISTING);
                    cachedCopySetAside = true;
                } catch (IOException e) {
                    SET_ASIDE_IN_USE.remove(setAsidePath(f));
                    SystemUtils.LOG.warning("Unable to set aside unreadable DEM file " + f + ": " + e.getMessage());
                    inUse = true;
                }
            }
        }
        if (inUse) {
            // e.g. open in another DEM model on Windows: a download could not replace it either. Go on with the
            // file, whose other blocks are good, and count this so that it ends
            restoreSetAsideCopy(false);
            localFileExists = true;
            restoredAtNanos = System.nanoTime();
            discardedLocalFiles++;
        } else {
            SystemUtils.LOG.warning("DEM tile " + getFileName() + " is unreadable (" + cause + "); downloading it again");
        }
    }

    private static Path setAsidePath(final File f) {
        return new File(f.getAbsoluteFile().getParentFile(), f.getName() + ".bad").toPath();
    }

    /**
     * After a failed re-download: put the set-aside copy back (unless a new one arrived), to be read again later.
     *
     * @param replaceDownload true if a new copy was downloaded but cannot be read: the old one replaces it
     */
    private void restoreSetAsideCopy(final boolean replaceDownload) {
        if (!cachedCopySetAside) {
            return;
        }
        cachedCopySetAside = false;
        boolean restored = false;
        for (File f : new File[]{localFile, localZipFile}) {
            final Path aside = setAsidePath(f);
            try {
                if (!Files.exists(aside)) {
                    continue;
                }
                if (f.exists() && !replaceDownload) {
                    Files.delete(aside);
                } else {
                    Files.move(aside, f.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    restored = true;
                }
            } catch (IOException e) {
                SystemUtils.LOG.warning("Unable to restore DEM file " + f + ": " + e.getMessage());
            } finally {
                SET_ASIDE_IN_USE.remove(aside);
            }
        }
        if (restored) {
            localFileExists = true;
            completenessChecked = false;
            restoredAtNanos = System.nanoTime();
            // read it again right away: the backoff is for the download, and the file is back on disk
            lastFailureTimeNanos = Long.MIN_VALUE;
            SystemUtils.LOG.warning("Could not download DEM tile " + getFileName() + " again; keeping the cached copy");
        }
    }

    /**
     * Puts back a copy left set aside by an earlier session that ended during its re-download (killed JVM), so it
     * is not lost when the main file is missing; a set-aside copy next to a present main file is deleted.
     */
    private void adoptStrandedCopies() {
        for (File f : new File[]{localFile, localZipFile}) {
            final Path aside = setAsidePath(f);
            if (!Files.exists(aside) || SET_ASIDE_IN_USE.contains(aside)) {
                continue;
            }
            try {
                if (f.exists()) {
                    Files.delete(aside);
                } else {
                    Files.move(aside, f.toPath());
                    SystemUtils.LOG.info("Recovered set-aside DEM file " + f);
                }
            } catch (IOException e) {
                SystemUtils.LOG.fine("Unable to recover " + aside + ": " + e.getMessage());
            }
        }
    }

    private void dropSetAsideCopy() {
        if (!cachedCopySetAside) {
            return;
        }
        cachedCopySetAside = false;
        for (File f : new File[]{localFile, localZipFile}) {
            try {
                Files.deleteIfExists(setAsidePath(f));
            } catch (IOException e) {
                SystemUtils.LOG.fine("Unable to delete " + setAsidePath(f) + ": " + e.getMessage());
            } finally {
                SET_ASIDE_IN_USE.remove(setAsidePath(f));
            }
        }
    }

    /** A failure that comes from a bug, not from the file's content: reading or downloading again cannot help. */
    private static boolean isProgrammingError(final Throwable e) {
        return e instanceof NullPointerException || e instanceof ClassCastException;
    }

    private static IOException asIOException(final Exception e) {
        return e instanceof IOException ? (IOException) e : new IOException(e.toString(), e);
    }

    /**
     * Checks a TIFF file for missing data, once per file: the readers return zeros for it instead of failing.
     */
    protected final void checkComplete(final File file) throws IOException {
        if (!completenessChecked && TiffFiles.isTiffName(file)) {
            TiffFiles.checkComplete(file);
        }
        completenessChecked = true;
    }

    /**
     * A reader of its own for every load: disposing an evicted tile closes its reader, possibly after another
     * thread has loaded the tile again.
     */
    private ProductReader createReader() {
        final ProductReaderPlugIn plugIn = productReader.getReaderPlugIn();
        final ProductReader reader = plugIn != null ? plugIn.createReaderInstance() : null;
        return reader != null ? reader : productReader;
    }

    protected void getLocalFile() throws IOException {
        if (localFile.exists()) {
            try {
                checkComplete(localFile);
                readTile(localFile);
                return;
            } catch (IOException | RuntimeException e) {
                if (e instanceof CancellationException || isProgrammingError(e)
                        || localFile.equals(localZipFile) || !localZipFile.exists()) {
                    throw e;
                }
                // e.g. a damaged unpacked file next to the archive that was downloaded to replace it
                SystemUtils.LOG.warning("DEM file " + localFile + " is unreadable (" + e.getMessage() + "); using "
                                                + localZipFile.getName());
            }
        }
        if (localZipFile.exists()) {
            readTile(localZipFile);
        }
    }

    private void readTile(final File file) throws IOException {
        final ProductReader reader = createReader();
        final Product product;
        try {
            product = reader.readProductNodes(file, null);
        } catch (IOException | RuntimeException e) {
            if (reader != productReader) {
                try {
                    reader.close();   // not every reader releases the file when it fails
                } catch (IOException | RuntimeException ignored) {
                }
            }
            throw e;
        }
        if (product != null) {
            try {
                tile = createTile(product);
            } catch (IOException | RuntimeException e) {
                product.dispose();
                throw e;
            }
        }
    }

    /** @return true once the DEM is being closed: a running download should end */
    protected final boolean isClosing() {
        return closing;
    }

    /**
     * To be called by {@link #getRemoteFile} when the server has no such tile and a no-data tile shall stand for it.
     * It does not where there is a local copy, however damaged.
     */
    protected final void setMissingOnServer(final ElevationTile noDataTile) {
        remoteFileExists = false;
        if (!replacingLocalCopy) {
            tile = noDataTile;
        }
    }

    protected abstract Boolean getRemoteFile() throws IOException;

    protected Boolean getRemoteFile(ProgressMonitor progressMonitor) throws IOException {
        return getRemoteFile();
    }

    protected Boolean getRemoteHttpFile(final String baseUrl) throws IOException {
        return getRemoteHttpFile(baseUrl, ProgressMonitorContext.getCurrentProgressMonitor());
    }

    protected Boolean getRemoteHttpFile(final String baseUrl, ProgressMonitor progressMonitor) throws IOException {
        final String remotePath = baseUrl + localZipFile.getName();
        SystemUtils.LOG.info("http retrieving " + remotePath);
        try {
            downloadFile(new URL(remotePath), localZipFile, progressMonitor, () -> closing);

            return true;
        } catch (FileNotFoundException e) {
            // no need to alarm the user. Tiles may not be found because they are in the ocean or outside valid areas
            SystemUtils.LOG.warning("http error:" + e.getMessage() + " on " + remotePath);
            remoteFileExists = false;
        } catch (CancellationException e) {
            throw e;
        }
        return false;
    }

    /**
     * Downloads a file from the specified URL to the specified local target directory.
     * The method uses a Swing progress monitor to visualize the download process.
     *
     * @param fileUrl      the URL of the file to be downloaded
     * @param localZipFile the target file
     * @return File the downloaded file
     * @throws IOException if an I/O error occurs
     */
    private static File downloadFile(final URL fileUrl, final File localZipFile) throws IOException {
        return downloadFile(fileUrl, localZipFile, ProgressMonitorContext.getCurrentProgressMonitor(), () -> false);
    }

    private static URLConnection openConnectionFollowingRedirects(final URL initialUrl) throws IOException {
        URL currentUrl = initialUrl;
        for (int redirect = 0; redirect <= MAX_HTTP_REDIRECTS; redirect++) {
            final URLConnection conn = currentUrl.openConnection();
            conn.setConnectTimeout(30000);
            conn.setReadTimeout(60000);
            if (!(conn instanceof HttpURLConnection)) {
                return conn;
            }
            final HttpURLConnection http = (HttpURLConnection) conn;
            http.setInstanceFollowRedirects(false);
            final int status = http.getResponseCode();
            if (status == HttpURLConnection.HTTP_MOVED_PERM || status == HttpURLConnection.HTTP_MOVED_TEMP
                    || status == HttpURLConnection.HTTP_SEE_OTHER || status == 307 || status == 308) {
                final String location = http.getHeaderField("Location");
                http.disconnect();
                if (location == null || location.isEmpty()) {
                    throw new IOException("HTTP " + status + " redirect without Location header for " + currentUrl);
                }
                currentUrl = new URL(currentUrl, location);
                continue;
            }
            if (status == HttpURLConnection.HTTP_NOT_FOUND || status == HttpURLConnection.HTTP_GONE) {
                http.disconnect();
                throw new FileNotFoundException(currentUrl.toString());
            }
            if (status < 200 || status >= 300) {
                http.disconnect();
                throw new RemoteDemAccess.HttpStatusException(status, "HTTP " + status + " retrieving " + currentUrl);
            }
            return http;
        }
        throw new IOException("Too many redirects retrieving " + initialUrl);
    }

    private static File downloadFile(final URL fileUrl, final File localZipFile, ProgressMonitor progressMonitor,
                                     final BooleanSupplier closing) throws IOException {
        final File parentDir = localZipFile.getParentFile();
        if (parentDir != null && !parentDir.isDirectory()) {
            Files.createDirectories(parentDir.toPath());
        }
        final File outputFile = new File(parentDir, new File(fileUrl.getFile()).getName());

        DownloadStatusManager statusManager = DownloadStatusManager.getInstance();
        statusManager.setDownloading(true, localZipFile.getName());

        final StatusProgressMonitor status = new StatusProgressMonitor(StatusProgressMonitor.TYPE.DATA_TRANSFER);
        Path tempFile = null;
        URLConnection urlConnection = null;
        try (ProgressMonitorContext.Scope ignored = ProgressMonitorContext.use(progressMonitor)) {
            ProgressMonitorContext.checkCanceled(progressMonitor);
            RemoteDemAccess.checkHostAvailable(fileUrl);
            try {
                urlConnection = openConnectionFollowingRedirects(fileUrl);
            } catch (FileNotFoundException e) {
                RemoteDemAccess.reportSuccess(fileUrl); // the host answered
                throw e;
            } catch (IOException e) {
                RemoteDemAccess.reportFailure(fileUrl, e);
                throw e;
            }
            final long contentLength = urlConnection.getContentLengthLong();
            status.beginTask("Downloading " + localZipFile.getName() + "... ",
                             contentLength > 0 && contentLength <= Integer.MAX_VALUE
                                     ? (int) contentLength : ProgressMonitor.UNKNOWN);

            tempFile = RemoteDemAccess.createPartFile(outputFile.toPath());
            long totalRead = 0;
            try (final InputStream is = new BufferedInputStream(urlConnection.getInputStream());
                 final OutputStream os = new BufferedOutputStream(Files.newOutputStream(tempFile))) {

                final int size = 32768;
                final byte[] buf = new byte[size];
                int n;
                ProgressMonitorContext.checkCanceled(progressMonitor);
                while ((n = is.read(buf, 0, size)) > -1) {
                    ProgressMonitorContext.checkCanceled(progressMonitor);
                    if (closing.getAsBoolean()) {
                        throw new IOException("the DEM was closed during the download of " + fileUrl);
                    }
                    os.write(buf, 0, n);
                    totalRead += n;
                    if (contentLength > 0 && contentLength <= Integer.MAX_VALUE) {
                        status.worked(n);
                    }
                }
            }
            if (contentLength >= 0 && totalRead != contentLength) {
                throw new EOFException("Truncated download for " + fileUrl + ": expected " + contentLength
                                               + " bytes, got " + totalRead);
            }
            RemoteDemAccess.reportSuccess(fileUrl);
            if (RemoteDemAccess.moveIntoPlace(tempFile, outputFile.toPath())) {
                tempFile = null;
            }
        } finally {
            if (tempFile != null) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException ignored) {
                }
            }
            if (urlConnection instanceof HttpURLConnection) {
                ((HttpURLConnection) urlConnection).disconnect();
            }
            status.done();
            statusManager.setDownloading(false, "");
        }
        return outputFile;
    }

    protected Boolean getRemoteFTPFile(final String remoteFTP, final String remotePath) throws IOException {
        return getRemoteFTPFile(remoteFTP, remotePath, ProgressMonitorContext.getCurrentProgressMonitor());
    }

    protected Boolean getRemoteFTPFile(final String remoteFTP, final String remotePath, ProgressMonitor progressMonitor) throws IOException {
        try {
            if (ftp == null) {
                ftp = new FtpDownloader(remoteFTP);
                fileSizeMap = FtpDownloader.readRemoteFileList(ftp, remoteFTP, remotePath);
            }

            final String remoteFileName = localZipFile.getName();
            final Long fileSize = fileSizeMap.get(remoteFileName);

            final FtpDownloader.FTPError result = ftp.retrieveFile(remotePath + remoteFileName, localZipFile, fileSize, progressMonitor);
            if (result == FtpDownloader.FTPError.OK) {
                return true;
            } else {
                if (result == FtpDownloader.FTPError.FILE_NOT_FOUND) {
                    remoteFileExists = false;
                } else {
                    resetFtpConnection();
                }
                localZipFile.delete();
            }
            return false;
        } catch (SocketException e) {
            unrecoverableError = true;
            throw e;
        } catch (CancellationException e) {
            localZipFile.delete();
            throw e;
        } catch (Exception e) {
            SystemUtils.LOG.info(e.getMessage());

            if (ftp == null) {
                unrecoverableError = false;      // allow to continue
                failure = new IOException("Failed to connect to FTP " + remoteFTP +
                        '\n' + e.getMessage(), e);
                remoteFileExists = false;
                throw failure;
            }
            resetFtpConnection();
        }
        return false;
    }

    // Drops only the FTP connection after a transient error; dispose() would retire the whole file for good.
    private void resetFtpConnection() {
        try {
            if (ftp != null) {
                ftp.disconnect();
            }
        } catch (Exception e) {
            SystemUtils.LOG.fine("Error disconnecting FTP for " + getFileName() + ": " + e.getMessage());
        }
        ftp = null;
    }

    protected InputStream getZipInputStream(final File dataFile) throws IOException {
        final String ext = FileUtils.getExtension(dataFile.getName());
        if (ext != null && ext.equalsIgnoreCase(".zip")) {
            final String baseName = localFile.getName();

            ZipFile zipFile = null;
            try {
                zipFile = new ZipFile(dataFile);
                ZipEntry zipEntry = zipFile.getEntry(baseName);
                if (zipEntry == null) {
                    zipEntry = zipFile.getEntry(baseName.toLowerCase());
                    if (zipEntry == null) {
                        final String folderName = FileUtils.getFilenameWithoutExtension(dataFile.getName());
                        zipEntry = zipFile.getEntry(folderName + '/' + localFile.getName());
                        if (zipEntry == null) {
                            localFileExists = false;
                            throw new IOException("Entry '" + baseName + "' not found in zip file.");
                        }
                    }
                }

                final ZipFile ownedZip = zipFile;
                final InputStream entryStream = ownedZip.getInputStream(zipEntry);
                zipFile = null;
                return new FilterInputStream(entryStream) {
                    @Override
                    public void close() throws IOException {
                        try {
                            super.close();
                        } finally {
                            ownedZip.close();
                        }
                    }
                };
            } finally {
                if (zipFile != null) {
                    zipFile.close();
                }
            }
        }
        return null;
    }
}
