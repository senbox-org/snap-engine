package org.esa.snap.dem.dataio.copernicus;

import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.dataop.dem.RemoteDemAccess;
import org.esa.snap.core.dataop.downloadable.DownloadStatusManager;
import eu.esa.snap.core.util.ProgressMonitorContext;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

public class CopernicusDownloader {

    private static final String DEFAULT_S3_PREFIX_30M = "https://copernicus-dem-30m.s3.eu-central-1.amazonaws.com";
    private static final String DEFAULT_S3_PREFIX_90M = "https://copernicus-dem-90m.s3.eu-central-1.amazonaws.com";
    private static final int BUFFER_SIZE = 65536;

    private final File installDir;
    private final String s3Prefix30m;
    private final String s3Prefix90m;
    private final BooleanSupplier closing;

    public CopernicusDownloader(File installDir) {
        this(installDir, () -> false);
    }

    /** @param closing true once a running download shall end */
    public CopernicusDownloader(File installDir, BooleanSupplier closing) {
        this(installDir, DEFAULT_S3_PREFIX_30M, DEFAULT_S3_PREFIX_90M, closing);
    }

    CopernicusDownloader(File installDir, String s3Prefix30m, String s3Prefix90m) {
        this(installDir, s3Prefix30m, s3Prefix90m, () -> false);
    }

    CopernicusDownloader(File installDir, String s3Prefix30m, String s3Prefix90m, BooleanSupplier closing) {
        this.closing = closing;
        this.installDir = installDir;
        this.s3Prefix30m = s3Prefix30m;
        this.s3Prefix90m = s3Prefix90m;
    }

    public static String createTileFilename(int minLat, int minLon, String arcseconds) {
        final StringBuilder name = new StringBuilder("Copernicus_DSM_COG_" + arcseconds + "_");
        name.append(minLat < 0 ? "S" : "N");
        String latString = String.valueOf(Math.abs(minLat));
        while (latString.length() < 2) {
            latString = '0' + latString;
        }
        name.append(latString);

        name.append("_00_");

        name.append(minLon < 0 ? "W" : "E");
        String lonString = String.valueOf(Math.abs(minLon));
        while (lonString.length() < 3) {
            lonString = '0' + lonString;
        }
        name.append(lonString);
        name.append("_00_DEM");

        return name.toString();
    }

    public boolean downloadTiles(double lat, double lon, int resolution) throws Exception {
        return downloadTiles(lat, lon, resolution, ProgressMonitorContext.getCurrentProgressMonitor());
    }

    public boolean downloadTiles(double lat, double lon, int resolution, ProgressMonitor progressMonitor) throws Exception {
        final String download_path;
        final String target_filename;

        final int latRounded = (int) Math.floor(lat);
        final int lonRounded = (int) Math.floor(lon);

        if (resolution == 30) {
            String name = createTileFilename(latRounded, lonRounded, "10");
            download_path = s3Prefix30m + "/" + name + "/" + name + ".tif";
            target_filename = name + ".tif";
        } else if (resolution == 90) {
            String name = createTileFilename(latRounded, lonRounded, "30");
            download_path = s3Prefix90m + "/" + name + "/" + name + ".tif";
            target_filename = name + ".tif";
        } else {
            throw new IllegalArgumentException("Unsupported Copernicus DEM resolution: " + resolution);
        }

        DownloadStatusManager statusManager = DownloadStatusManager.getInstance();
        statusManager.setDownloading(true, target_filename);

        final String installDirAbsolutePath = installDir.getAbsolutePath();
        final Path installDirPath = Paths.get(installDirAbsolutePath);
        final Path targetPath = Paths.get(installDirAbsolutePath, target_filename);
        Path tempPath = null;
        URLConnection urlConnection = null;
        try (ProgressMonitorContext.Scope ignored = ProgressMonitorContext.use(progressMonitor)) {
            ProgressMonitorContext.checkCanceled(progressMonitor);
            if (Files.notExists(installDirPath)) {
                Files.createDirectories(installDirPath);
            }

            final URL url = new URL(download_path);
            RemoteDemAccess.checkHostAvailable(url);
            try {
                urlConnection = url.openConnection();
                urlConnection.setConnectTimeout(30000);
                urlConnection.setReadTimeout(60000);
                if (urlConnection instanceof HttpURLConnection) {
                    final HttpURLConnection http = (HttpURLConnection) urlConnection;
                    final int status = http.getResponseCode();
                    if (status == HttpURLConnection.HTTP_NOT_FOUND) {
                        RemoteDemAccess.reportSuccess(url); // the host answered
                        throw new FileNotFoundException("Tile does not exist: " + download_path);
                    }
                    if (status < 200 || status >= 300) {
                        throw new RemoteDemAccess.HttpStatusException(status, "HTTP " + status + " downloading " + download_path);
                    }
                }
            } catch (FileNotFoundException e) {
                throw e;
            } catch (IOException e) {
                RemoteDemAccess.reportFailure(url, e);
                throw e;
            }

            final long expectedLength = urlConnection.getContentLengthLong();
            tempPath = RemoteDemAccess.createPartFile(targetPath);
            long totalRead = 0;
            try (BufferedInputStream is = new BufferedInputStream(urlConnection.getInputStream(), BUFFER_SIZE);
                 OutputStream os = new BufferedOutputStream(Files.newOutputStream(tempPath), BUFFER_SIZE)) {
                byte[] dataBuffer = new byte[BUFFER_SIZE];
                int bytesRead;
                ProgressMonitorContext.checkCanceled(progressMonitor);
                while ((bytesRead = is.read(dataBuffer, 0, dataBuffer.length)) != -1) {
                    ProgressMonitorContext.checkCanceled(progressMonitor);
                    if (closing.getAsBoolean()) {
                        throw new IOException("the DEM was closed during the download of " + download_path);
                    }
                    os.write(dataBuffer, 0, bytesRead);
                    totalRead += bytesRead;
                }
            }
            if (expectedLength >= 0 && totalRead != expectedLength) {
                throw new EOFException("Truncated download for " + download_path + ": expected "
                                               + expectedLength + " bytes, got " + totalRead);
            }
            RemoteDemAccess.reportSuccess(url);
            if (RemoteDemAccess.moveIntoPlace(tempPath, targetPath)) {
                tempPath = null;
            }
        } catch (CancellationException e) {
            throw e;
        } finally {
            if (tempPath != null) {
                try {
                    Files.deleteIfExists(tempPath);
                } catch (IOException ignored) {
                }
            }
            if (urlConnection instanceof HttpURLConnection) {
                ((HttpURLConnection) urlConnection).disconnect();
            }
            statusManager.setDownloading(false, "");
        }
        return true;
    }
}
