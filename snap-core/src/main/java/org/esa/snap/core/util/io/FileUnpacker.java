/*
 * Copyright (C) 2010 Brockmann Consult GmbH (info@brockmann-consult.de)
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
package org.esa.snap.core.util.io;

import javax.swing.ProgressMonitor;
import java.awt.Component;
import java.awt.GraphicsEnvironment;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * A utility class for unpacking file archives.
 *
 * @author Norman Fomferra
 */
public class FileUnpacker {

    // todo (nf) - dont use progress monitor directly, use an observer instead

    /**
     * Unpacks the given archive file which is in ZIP format to the specified target directory.
     * The method uses a Swing progress monitor to visualize the unpack process.
     *
     * @param archiveFile the ZIP file
     * @param targetDir  the target directory
     * @param parentComponent the parent component to be used by the progress monitor
     * @throws IOException if an I/O error occurs
     */
    public static void unpackZip(final File archiveFile,
                                 final File targetDir,
                                 final Component parentComponent) throws IOException {
        final ZipFile zipFile = new ZipFile(archiveFile);
        final List entryList = extractZipEntries(zipFile);
        final List createdFileList = new ArrayList(entryList.size());
        final List createdDirList = new ArrayList(entryList.size());
        final String message = "Unpacking data from " + archiveFile; /*I18N*/
        final ProgressMonitor progressMonitor = !GraphicsEnvironment.isHeadless() && parentComponent != null
                ? new ProgressMonitor(parentComponent, message, "", 0, Math.max(0, entryList.size() - 1))
                : null;
        try {
            extractZipEntries(zipFile, targetDir, progressMonitor,
                    entryList, createdFileList, createdDirList);
        } catch (IOException e) {
            deleteFilesInList(createdFileList);
            deleteFilesInList(createdDirList);
            throw e;
        } finally {
            if (progressMonitor != null) {
                progressMonitor.close();
            }
            zipFile.close();
        }
    }

    private static List extractZipEntries(final ZipFile zipFile) {
        final List entryList = new ArrayList(100);
        final Enumeration enumeration = zipFile.entries();
        while (enumeration.hasMoreElements()) {
            entryList.add(enumeration.nextElement());
        }
        return entryList;
    }

    private static void extractZipEntries(final ZipFile zipFile,
                                          final File targetDir,
                                          final ProgressMonitor progressMonitor,
                                          final List entryList,
                                          final List createdFileList,
                                          final List createdDirList) throws IOException {

        final String canonicalTargetPath = targetDir.getCanonicalPath();
        final String canonicalTargetPrefix = canonicalTargetPath.endsWith(File.separator)
                ? canonicalTargetPath : canonicalTargetPath + File.separator;

        if (progressMonitor != null) {
            progressMonitor.setProgress(0);
        }
        for (int i = 0; i < entryList.size(); i++) {
            final ZipEntry zipEntry = (ZipEntry) entryList.get(i);

            if (progressMonitor != null && progressMonitor.isCanceled()) {
                throw new InterruptedIOException();
            }

            final String zipName = zipEntry.getName().replace('/', File.separatorChar);
            final File outputFile = new File(targetDir, zipName);
            final String canonicalOutputPath = outputFile.getCanonicalPath();
            if (!canonicalOutputPath.equals(canonicalTargetPath)
                    && !canonicalOutputPath.startsWith(canonicalTargetPrefix)) {
                throw new IOException("Zip entry escapes target directory: " + zipEntry.getName());
            }
            if (zipEntry.isDirectory()) {
                ensureExistingDir(outputFile, createdDirList);
            } else {
                final String note = "Writing file " + outputFile;   /*I18N*/
                if (progressMonitor != null) {
                    progressMonitor.setNote(note);
                }
                final File parentDir = outputFile.getParentFile();
                if (parentDir != null) {
                    ensureExistingDir(parentDir, createdDirList);
                }
                writeOutputFile(zipFile, zipEntry, outputFile, createdFileList);
            }

            if (progressMonitor != null) {
                progressMonitor.setProgress(i);
            }
        }
    }

    private static void writeOutputFile(final ZipFile zipFile,
                                        final ZipEntry zipEntry,
                                        final File outputFile,
                                        final List createdFileList) throws IOException {
        final boolean outputFileExists = outputFile.exists();
        // to a file of its own first: a failure must not damage an existing output file
        final File partFile = File.createTempFile("unzip_", ".part", outputFile.getAbsoluteFile().getParentFile());
        try {
            final CheckedInputStream is = new CheckedInputStream(zipFile.getInputStream(zipEntry), new CRC32());
            IOUtils.copyBytesAndClose(new BufferedInputStream(is),
                                      new BufferedOutputStream(new FileOutputStream(partFile)));
            // ZipFile, unlike ZipInputStream, does not check these itself
            if (zipEntry.getSize() >= 0 && zipEntry.getSize() != partFile.length()
                    || zipEntry.getCrc() >= 0 && zipEntry.getCrc() != is.getChecksum().getValue()) {
                throw new IOException("Damaged zip entry " + zipEntry.getName() + " in " + zipFile.getName());
            }
            try {
                Files.move(partFile.toPath(), outputFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } catch (FileSystemException e) {
                // on Windows a file in use cannot be replaced, and need not be if it is the same
                if (!outputFile.isFile() || Files.mismatch(partFile.toPath(), outputFile.toPath()) != -1) {
                    throw e;
                }
            }
            if (!outputFileExists) {
                createdFileList.add(outputFile);
            }
        } finally {
            partFile.delete();
        }
    }

    private static void ensureExistingDir(final File outputDir,
                                          final List createdDirList) throws IOException {
        final boolean created = IOUtils.createDir(outputDir);
        if (created) {
            createdDirList.add(outputDir);
        }
    }

    private static void deleteFilesInList(final List createdFileList) {
        for (int i = createdFileList.size() - 1; i >= 0; i--) {
            File outputFile = (File) createdFileList.get(i);
            outputFile.delete();
        }
    }
}
