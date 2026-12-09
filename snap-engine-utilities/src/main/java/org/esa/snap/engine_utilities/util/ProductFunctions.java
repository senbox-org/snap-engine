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
package org.esa.snap.engine_utilities.util;

import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.dataio.dimap.DimapProductConstants;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.VirtualBand;
import org.esa.snap.engine_utilities.eo.Constants;

import java.io.File;
import java.util.ArrayList;

/**

 */
public class ProductFunctions {

    private final static String[] validExtensions = {".dim", ".safe", ".n1", ".e1", ".e2", ".h5", ".zip"};
    private final static String[] xmlPrefix = {"product", "tsx1_sar", "tsx2_sar", "tdx1_sar", "tdx2_sar", "tdm1_sar",
            "xfdumanifest", "metadata"};
    private final static String[] txtPrefix = {"lc8"};   // compared with lower-cased names
    // valid but not products
    private static final String[] excludedExtensions = {};

    private static final String[] nonValidExtensions = {"xsd", "xsl", "xls", "pdf", "doc", "docx", "ps", "db", "rtf",
            "ief", "ord", "rrd", "lbl", "aux", "ovr", "brs",
            "self", "report", "raw", "tgz", "pox", "img", "hdr", "ras", "ntf",
            "tfw", "gif", "jpg", "jgw", "log", "html", "htm", "png", "bmp", "kml", "kmz",
            "sav", "7z", "z", "gz", "tar", "exe", "so", "dll", "bat", "sh",
            "prj", "dbf", "shx", "shp", "ace", "ace2", "tooldes"};
    private static final String[] nonValidprefixes = {"led", "trl", "tra_", "nul", "lea", "dat", "img", "imop", "sarl",
            "sart", "par_", "dfas", "dfdn", "lut",
            "readme", "l1b_iif", "dor_vor", "imagery_", "browse"};

    final static String[] invalidFolders = {"annotation", "measurement", "auxraster", "auxfiles", "imagedata", "preview",
            "support", "quality", "source_images", "schemas", "aux_data", "granule", "datastrip", "rep_info",
            "html", "iif", "tools"};

    public static boolean isValidProduct(final File file) {
        final String name = file.getName().toLowerCase(java.util.Locale.ROOT);
        for (String str : validExtensions) {
            if (name.endsWith(str)) {
                return true;
            }
        }
        if (name.endsWith("xml")) {
            for (String str : xmlPrefix) {
                if (name.contains(str)) {
                    return true;
                }
            }
        } else if (name.endsWith("txt")) {
            for (String str : txtPrefix) {
                if (name.startsWith(str)) {
                    return true;
                }
            }
        }

        // test with readers
        final ProductReader reader = ProductIO.getProductReaderForInput(file);
        return reader != null;
    }

    /**
     * recursively scan a folder for valid files and put them in pathList
     *
     * @param inputFolder starting folder
     * @param pathList    list of products found
     */
    public static void scanForValidProducts(final File inputFolder, final ArrayList<String> pathList) {
        // the product filter rejects folders, so the folders to descend into are listed separately (DIMAP .data and
        // the inside of products excluded); symbolic links are not followed
        final File[] files = inputFolder.listFiles(new ValidProductFileFilter());
        if (files != null) {
            for (File file : files) {
                if (isValidProduct(file)) {
                    pathList.add(file.getAbsolutePath());
                }
            }
        }
        final File[] folders = inputFolder.listFiles(directoryFileFilter);
        if (folders != null) {
            for (File folder : folders) {
                if (!java.nio.file.Files.isSymbolicLink(folder.toPath())) {
                    scanForValidProducts(folder, pathList);
                }
            }
        }
    }

    /**
     * any files (not folders) that could be products
     */
    public static class ValidProductFileFilter implements java.io.FileFilter {
        private final boolean includeFolders;

        public ValidProductFileFilter() {
            this.includeFolders = false;
        }

        public ValidProductFileFilter(final boolean includeFolders) {
            this.includeFolders = includeFolders;
        }

        public boolean accept(final File file) {
            if (file.isDirectory())
                return includeFolders;

            final String name = file.getName().toLowerCase(java.util.Locale.ROOT);
            for (String ext : validExtensions) {
                if (name.endsWith(ext)) {
                    return true;
                }
            }
            if (name.endsWith("xml")) {
                for (String str : xmlPrefix) {
                    if (name.contains(str)) {
                        return true;
                    }
                }
            } else if (name.endsWith("txt")) {
                for (String str : txtPrefix) {
                    if (name.startsWith(str)) {
                        return true;
                    }
                }
            }
            for (String pre : nonValidprefixes) {
                if (name.startsWith(pre))
                    return false;
            }
            for (String ext : excludedExtensions) {
                if (name.endsWith(ext))
                    return false;
            }
            for (String ext : nonValidExtensions) {
                if (name.endsWith(ext))
                    return false;
            }
            return true;
        }
    }

    public final static DirectoryFileFilter directoryFileFilter = new DirectoryFileFilter();

    /**
     * collect valid folders to scan
     */
    public static class DirectoryFileFilter implements java.io.FileFilter {

        public boolean accept(final File file) {
            if (!file.isDirectory()) return false;
            final String name = file.getName().toLowerCase(java.util.Locale.ROOT);
            if (name.endsWith(DimapProductConstants.DIMAP_DATA_DIRECTORY_EXTENSION))
                return false;
            if (name.endsWith("safe"))
                return true;
            for (String foldername : invalidFolders) {
                if (name.endsWith(foldername))
                    return false;
            }
            return true;
        }
    }

    /**
     * Gets a quicker estimate than product.getRawStorageSize, raw storage size in bytes of this product node.
     *
     * @return the size in bytes.
     */
    public static long getRawStorageSize(final Product product) {
        long size = 0;
        if (product != null) {
            for (Band band : product.getBands()) {
                size += band.getRawStorageSize(null);
            }
        }
        return size;
    }

    public static long getTotalPixels(final Product product) {
        long size = 0;
        for (Band band : product.getBands()) {
            if (!(band instanceof VirtualBand)) {
                size += (long) band.getRasterWidth() * band.getRasterHeight();
            }
        }
        return size;
    }

    public static String getProcessingStatistics(final Long totalSeconds) {
        return getProcessingStatistics(totalSeconds, null, null);
    }

    /**
     * @return e.g. "Processing completed in 10 seconds (5 MB/s, 3 MPixel/s)"; data rates in binary units
     * (1 MB = 1024^2 bytes), pixel rates in decimal units
     */
    public static String getProcessingStatistics(final Long totalSeconds, final Long totalBytes, final Long totalPixels) {
        final long seconds = totalSeconds == null ? 0 : totalSeconds;

        String durationStr;
        if (seconds > 120) {
            final float minutes = seconds / 60f;
            durationStr = minutes + " minutes";
        } else {
            durationStr = seconds + " seconds";
        }

        final java.util.List<String> rates = new java.util.ArrayList<>(2);
        if (totalBytes != null && totalBytes > 0 && seconds > 0) {
            final double bytesPerSec = totalBytes / (double) seconds;
            if (bytesPerSec >= 1024.0 * 1024.0 * 1024.0) {
                rates.add(Math.round(bytesPerSec / (1024.0 * 1024.0 * 1024.0)) + " GB/s");
            } else if (bytesPerSec >= 1024.0 * 1024.0) {
                rates.add(Math.round(bytesPerSec / (1024.0 * 1024.0)) + " MB/s");
            } else {
                rates.add(Math.round(bytesPerSec) + " B/s");
            }
        }
        if (totalPixels != null && totalPixels > 0 && seconds > 0) {
            final double pixelsPerSec = totalPixels / (double) seconds;
            if (pixelsPerSec >= Constants.oneBillion) {
                rates.add(Math.round(pixelsPerSec / Constants.oneBillion) + " GPixel/s");
            } else if (pixelsPerSec >= Constants.oneMillion) {
                rates.add(Math.round(pixelsPerSec / Constants.oneMillion) + " MPixel/s");
            } else {
                rates.add(Math.round(pixelsPerSec) + " Pixels/s");
            }
        }

        final String ratesStr = rates.isEmpty() ? "" : " (" + String.join(", ", rates) + ")";
        return "Processing completed in " + durationStr + ratesStr;
    }
}
