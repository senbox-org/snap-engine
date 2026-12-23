package org.esa.snap.core.dataop.dem;

import org.esa.snap.core.util.SystemUtils;

import java.io.EOFException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/**
 * Shared policy for DEM tile downloads: which failures are worth an immediate retry, and which hosts are
 * currently unreachable.
 * <p>
 * Downloads run while the owning {@link ElevationFile} is locked, so every retry stalls the threads that
 * need that tile. Only failures that are fast and usually transient (connection reset, HTTP 5xx/429,
 * truncated body) are retried. Failures that cost a full timeout or are permanent (connect/read timeout,
 * unknown host, refused connection, HTTP 4xx) are not; a connectivity failure also marks the host
 * unreachable for {@link #HOST_UNAVAILABLE_NANOS}, so the other tiles of a run skip it instead of each
 * waiting out the same timeout.
 */
public final class RemoteDemAccess {

    static final long HOST_UNAVAILABLE_NANOS = TimeUnit.MINUTES.toNanos(1);

    static long hostUnavailableNanos = HOST_UNAVAILABLE_NANOS;   // changed by tests only

    private static final Map<String, Long> unavailableUntilNanos = new ConcurrentHashMap<>();

    private RemoteDemAccess() {
    }

    /**
     * An HTTP response with an unexpected status code.
     */
    public static final class HttpStatusException extends IOException {
        private final int status;

        public HttpStatusException(final int status, final String message) {
            super(message);
            this.status = status;
        }

        public int getStatus() {
            return status;
        }
    }

    /**
     * Thrown instead of connecting when the host failed recently.
     */
    public static final class HostUnavailableException extends IOException {
        public HostUnavailableException(final String message) {
            super(message);
        }
    }

    // Cause chains are walked at most this deep, so a chain that loops back on itself cannot hang a caller
    private static final int MAX_CAUSE_DEPTH = 16;

    /**
     * @return true for fast, usually transient failures that deserve an immediate retry
     */
    public static boolean isRetryable(final Throwable failure) {
        if (isHostUnavailable(failure) || isConnectivityFailure(failure)) {
            return false;
        }
        Throwable t = failure;
        for (int depth = 0; t != null && depth < MAX_CAUSE_DEPTH; depth++, t = t.getCause()) {
            if (t instanceof HttpStatusException) {
                final int status = ((HttpStatusException) t).getStatus();
                return status == 429 || status >= 500;
            }
            if (t instanceof EOFException) {
                return true; // truncated download
            }
            if (t instanceof SocketException) {
                return true; // connection reset / aborted mid-transfer
            }
            if (t instanceof IOException && "Premature EOF".equals(t.getMessage())) {
                return true; // how HttpURLConnection reports a truncated chunked body
            }
        }
        return false;
    }

    /**
     * @return true when the attempt was skipped because the host failed recently (no request was made)
     */
    public static boolean isHostUnavailable(final Throwable failure) {
        Throwable t = failure;
        for (int depth = 0; t != null && depth < MAX_CAUSE_DEPTH; depth++, t = t.getCause()) {
            if (t instanceof HostUnavailableException) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return true when the host could not be reached at all: unknown host, refused or timed-out connect, no
     * route or network. A read timeout after connecting is not one: a slow answer from a server that is up must
     * not mark the host down for every other tile.
     */
    public static boolean isConnectivityFailure(final Throwable failure) {
        Throwable t = failure;
        for (int depth = 0; t != null && depth < MAX_CAUSE_DEPTH; depth++, t = t.getCause()) {
            if (t instanceof UnknownHostException || t instanceof ConnectException
                    || t instanceof NoRouteToHostException) {
                return true;
            }
            final String message = t.getMessage() == null ? "" : t.getMessage().toLowerCase(Locale.ROOT);
            if (t instanceof SocketTimeoutException && message.contains("connect")) {
                return true; // "Connect timed out"; "Read timed out" is not
            }
            if (t instanceof SocketException && message.contains("unreachable")) {
                return true; // "Network is unreachable" is a plain SocketException on some platforms
            }
        }
        return false;
    }

    /**
     * @throws HostUnavailableException if the host of {@code url} failed recently
     */
    public static void checkHostAvailable(final URL url) throws HostUnavailableException {
        final String host = hostKey(url);
        final Long until = unavailableUntilNanos.get(host);
        if (until != null) {
            if (System.nanoTime() - until < 0) {
                throw new HostUnavailableException("Skipping " + url + ": " + host + " was unreachable recently");
            }
            unavailableUntilNanos.remove(host, until);
        }
    }

    public static void reportFailure(final URL url, final Throwable failure) {
        if (isConnectivityFailure(failure)) {
            final String host = hostKey(url);
            if (unavailableUntilNanos.put(host, System.nanoTime() + hostUnavailableNanos) == null) {
                SystemUtils.LOG.warning("DEM host " + host + " is unreachable (" + failure
                                                + "); skipping it for one minute");
            }
        }
    }

    public static void reportSuccess(final URL url) {
        unavailableUntilNanos.remove(hostKey(url));
    }

    /**
     * Creates the file a download is written to before {@link #moveIntoPlace}. Not Files.createTempFile: that makes
     * the file readable by its owner only, and the move would keep this in an auxdata folder shared by several users.
     */
    public static Path createPartFile(final Path target) throws IOException {
        for (int attempt = 0; ; attempt++) {
            final Path part = target.resolveSibling(target.getFileName() + "."
                                                            + Long.toHexString(ThreadLocalRandom.current().nextLong()) + ".part");
            try {
                return Files.createFile(part);
            } catch (FileAlreadyExistsException e) {
                if (attempt >= 10) {
                    throw e;
                }
            }
        }
    }

    /**
     * Publishes a completed download. On Windows the move fails when another DEM instance or process already
     * has the target open; if that target has the same size as the new download it is kept (two downloads
     * of the same object racing is the realistic case).
     *
     * @return true if the temp file was moved, false if the existing target was kept (the caller deletes the temp)
     */
    public static boolean moveIntoPlace(final Path tempFile, final Path target) throws IOException {
        try {
            try {
                Files.move(tempFile, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tempFile, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (FileSystemException e) {
            if (Files.isRegularFile(target) && Files.size(target) == Files.size(tempFile)) {
                SystemUtils.LOG.fine("Keeping existing " + target.getFileName() + " (in use): " + e.getMessage());
                return false;
            }
            throw e;
        }
    }

    static void resetForTests() {
        unavailableUntilNanos.clear();
        hostUnavailableNanos = HOST_UNAVAILABLE_NANOS;
    }

    private static String hostKey(final URL url) {
        final String host = url.getHost() == null ? "" : url.getHost().toLowerCase(Locale.ROOT);
        return url.getProtocol() + "://" + host + (url.getPort() >= 0 ? ":" + url.getPort() : "");
    }
}
