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

import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.core.util.io.FileUtils;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * For zipping and unzipping compressed files
 */
public class ZipUtils {

    private final static String[] extList = {".zip", ".gz", ".z"};
    private static final int BUFFER_SIZE = 64 * 1024;
    private static final int MOVE_ATTEMPTS = 10;

    public static boolean isZipped(final File file) {
        final String name = file.getName().toLowerCase(Locale.ROOT);
        for (String ext : extList) {
            if (name.endsWith(ext))
                return true;
        }
        return false;
    }

    public static boolean isZipped(final Path path) {
        if(path.getFileName() == null)
            return false;
        final String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        for (String ext : extList) {
            if (name.endsWith(ext))
                return true;
        }
        return false;
    }

    public static boolean isZip(final File inputFile) {
        return inputFile.getName().toLowerCase(Locale.ROOT).endsWith(".zip");
    }

    public static boolean isZip(final Path inputPath) {
        return inputPath.getFileName() != null && inputPath.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip");
    }

    @Deprecated
    public static boolean findInZip(final File file, final String prefix, final String suffix) {
        return findInZip(file, prefix, suffix, "") != null;
    }

    /**
     * Finds the first file entry whose lower-cased name starts with {@code prefix}, ends with {@code suffix} and
     * contains {@code contains} (all compared case-insensitively).
     *
     * @return the entry, or null if none matches or the file cannot be read as a zip
     */
    public static ZipEntry findInZip(final File file, final String prefix, final String suffix, final String contains) {
        final String lowerPrefix = prefix.toLowerCase(Locale.ROOT);
        final String lowerSuffix = suffix.toLowerCase(Locale.ROOT);
        final String lowerContains = contains.toLowerCase(Locale.ROOT);
        try {
            final File cachedFile = FileUtils.getCachedFile(file);
            // closed on return: reader-plugin probes called this per qualification and left the zip locked (Windows)
            // until GC
            try (ZipFile productZip = new ZipFile(cachedFile, ZipFile.OPEN_READ)) {
                final Optional<? extends ZipEntry> result = productZip.stream()
                        .filter(ze -> !ze.isDirectory())
                        .filter(ze -> {
                            final String name = ze.getName().toLowerCase(Locale.ROOT);
                            return name.endsWith(lowerSuffix) && name.startsWith(lowerPrefix) && name.contains(lowerContains);
                        })
                        .findFirst();
                return result.orElse(null);
            }
        } catch (Exception e) {
            SystemUtils.LOG.warning("unable to read zip file " + file + ": " + e.getMessage());
        }
        return null;
    }

    /**
     * @return the folder (ending in '/') holding the first entry whose name ends with {@code headerFileName}
     * (case-insensitive), or "" if it is at the root or not found
     */
    public static String getRootFolder(final File file, final String headerFileName) throws IOException {
        final String lowerHeader = headerFileName.toLowerCase(Locale.ROOT);
        try (ZipFile productZip = new ZipFile(file, ZipFile.OPEN_READ)) {
            final Optional<? extends ZipEntry> result = productZip.stream()
                    .filter(ze -> !ze.isDirectory())
                    .filter(ze -> ze.getName().toLowerCase(Locale.ROOT).endsWith(lowerHeader))
                    .findFirst();
            if (result.isPresent()) {
                final String path = result.get().getName();
                final int sepIndex = path.lastIndexOf('/');
                if (sepIndex > 0) {
                    return path.substring(0, sepIndex) + '/';
                }
            }
            return "";
        }
    }

    /**
     * Checks that the file is a readable zip archive with at least one entry. Only the central directory is read,
     * so this is cheap for large archives; a truncated download has no central directory and is reported invalid.
     * Damage inside an entry's data is detected later, when the entry is read.
     */
    public static boolean isValid(final File file) {
        try (ZipFile zipfile = new ZipFile(file)) {
            return zipfile.entries().hasMoreElements();
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Extracts a zip archive.
     * <p>
     * Every entry must resolve inside {@code destination} (entries with {@code ..} or absolute paths are rejected with
     * an IOException). Files that already exist with the entry's size are kept. All others are first written to a
     * temporary folder in {@code destination}, where their checksums are verified, and only moved into place when the
     * whole archive is good: a damaged one (ZipException) leaves nothing behind. Several threads or processes may
     * extract the same archive at the same time.
     * Total size and entry count are limited by {@link ExtractionLimits}.
     *
     * @param keepFolderStructure true to recreate the archive's folders; false to put every file directly into
     *                            {@code destination} (two entries with the same file name are then an error)
     */
    public static void unzip(Path sourceFile, Path destination, boolean keepFolderStructure) throws IOException {
        unzip(sourceFile, destination, keepFolderStructure, ExtractionLimits.fromSystemProperties());
    }

    static void unzip(Path sourceFile, Path destination, boolean keepFolderStructure, ExtractionLimits limits)
            throws IOException {
        if (sourceFile == null || destination == null) {
            throw new IllegalArgumentException("One of the arguments is null");
        }
        Files.createDirectories(destination);
        final byte[] buffer = new byte[BUFFER_SIZE];
        final Set<Path> written = new HashSet<>();
        final List<Path> folders = new ArrayList<>();
        final Map<Path, Path> extracted = new LinkedHashMap<>();   // target -> temporary file
        Path staging = null;
        try (ZipFile zipFile = new ZipFile(sourceFile.toFile())) {
            final Enumeration<? extends ZipEntry> entries = zipFile.entries();
            while (entries.hasMoreElements()) {
                final ZipEntry entry = entries.nextElement();
                limits.addEntry(entry.getName());
                // validate every entry, also the ones that are skipped or flattened
                final Path entryPath;
                try {
                    entryPath = PathUtils.resolveWithin(destination, entry.getName());
                } catch (java.nio.file.InvalidPathException e) {
                    throw new IOException("Zip entry name not valid on this file system: " + entry.getName(), e);
                }
                if (entry.isDirectory()) {
                    if (keepFolderStructure) {
                        folders.add(entryPath);
                    }
                    continue;
                }
                final Path target = keepFolderStructure ? entryPath
                        : PathUtils.resolveWithin(destination, entryPath.getFileName().toString());
                if (!written.add(target)) {
                    throw new IOException("Two zip entries extract to the same file " + target + " in " + sourceFile);
                }
                if (Files.isRegularFile(target) && entry.getSize() >= 0 && Files.size(target) == entry.getSize()) {
                    limits.addBytes(entry.getSize());
                    continue;
                }
                if (staging == null) {
                    staging = Files.createTempDirectory(destination, "unz");
                }
                // not Files.createTempFile: its owner-only permissions would stay on the extracted file
                final Path tmp = staging.resolve(Integer.toString(extracted.size()));
                extracted.put(target, tmp);
                final CRC32 crc = new CRC32();
                try (InputStream inputStream = zipFile.getInputStream(entry);
                     OutputStream out = Files.newOutputStream(tmp)) {
                    int read;
                    while ((read = inputStream.read(buffer)) > 0) {
                        limits.addBytes(read);
                        crc.update(buffer, 0, read);
                        out.write(buffer, 0, read);
                    }
                }
                // ZipFile, unlike ZipInputStream, does not compare it
                if (entry.getCrc() != -1 && entry.getCrc() != crc.getValue()) {
                    throw new ZipException("Wrong checksum of entry " + entry.getName() + " in " + sourceFile);
                }
            }
            for (Path folder : folders) {
                Files.createDirectories(folder);
            }
            for (Map.Entry<Path, Path> e : extracted.entrySet()) {
                Files.createDirectories(e.getKey().getParent());
                moveIntoPlace(e.getValue(), e.getKey());
            }
        } finally {
            if (staging != null) {
                for (Path tmp : extracted.values()) {
                    deleteTemporary(tmp);
                }
                deleteTemporary(staging);
            }
        }
    }

    /** a file that can't be deleted, e.g. held by a virus scanner, must not hide the result of the extraction */
    private static void deleteTemporary(final Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            SystemUtils.LOG.warning("Unable to delete temporary " + path + ": " + e);
        }
    }

    /**
     * Moves a complete file to its place, where another thread or process may be putting the same file: on Windows
     * the move then fails, although the file is (or in a moment will be) there.
     */
    private static void moveIntoPlace(final Path source, final Path target) throws IOException {
        final long size = Files.size(source);
        for (int attempt = 1; ; attempt++) {
            if (Files.isRegularFile(target) && Files.size(target) == size) {
                return;
            }
            try {
                try {
                    // never a moment without the file, for those who already use it
                    Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
                }
                return;
            } catch (IOException e) {
                if (attempt == MOVE_ATTEMPTS || Files.isDirectory(target)) {
                    throw e;
                }
                try {
                    Thread.sleep(10L * attempt);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    public static void zipFile(final File file, final File outputZipFile) throws IOException {

        try (ZipOutputStream zipStream = new ZipOutputStream(new FileOutputStream(outputZipFile))) {
            addToZipFile(file, zipStream);
        }
    }

    private static void addToZipFile(File file, ZipOutputStream zipStream) throws IOException {

        try (FileInputStream inputStream = new FileInputStream(file.getPath())) {

            ZipEntry entry = new ZipEntry(file.getName());
            entry.setCreationTime(FileTime.fromMillis(file.lastModified()));
            zipStream.putNextEntry(entry);

            final byte[] readBuffer = new byte[BUFFER_SIZE];
            int amountRead;

            while ((amountRead = inputStream.read(readBuffer)) > 0) {
                zipStream.write(readBuffer, 0, amountRead);
            }
            zipStream.closeEntry();
        }
    }
}
