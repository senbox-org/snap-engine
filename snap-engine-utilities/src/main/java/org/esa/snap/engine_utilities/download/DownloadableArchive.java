/*
 * Copyright (C) 2015 by Array Systems Computing Inc. http://www.array.ca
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

import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.util.ZipUtils;

import java.io.EOFException;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.URL;
import java.nio.file.NoSuchFileException;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/**
 * Used for retrieving a single file from a remote server
 */
public class DownloadableArchive extends DownloadableContentImpl {

    private final File localFile;

    public DownloadableArchive(final File localFile, final URL remotePath) {
        super(localFile, remotePath, ".zip");
        this.localFile = localFile;
    }

    /**
     * Extracts the archive next to it and deletes it, downloading it first if needed. A damaged archive (e.g. the HTML
     * page of a proxy saved as .zip) is discarded; if it was already on disk, it is downloaded again once.
     */
    public void getContentFiles() throws Exception {
        for (int attempt = 0; attempt < 2; attempt++) {
            final File archiveFile = (File) getContentFile();
            if (archiveFile == null || !archiveFile.isFile() || !ZipUtils.isZip(archiveFile)) {
                return;
            }
            try {
                checkHasEntries(archiveFile);
                ZipUtils.unzip(archiveFile.toPath(), localFile.getParentFile().toPath(), true);
                archiveFile.delete();
                return;
            } catch (ZipException | EOFException e) {
                SystemUtils.LOG.warning("Damaged archive " + archiveFile + ": " + e.getMessage());
                discardDamagedArchive(archiveFile);
            } catch (FileNotFoundException | NoSuchFileException e) {
                if (archiveFile.exists()) {
                    throw e;    // e.g. locked
                }
                return;         // extracted and deleted by another thread or process in the meantime
            }
        }
    }

    private static void checkHasEntries(final File archiveFile) throws IOException {
        try (ZipFile zip = new ZipFile(archiveFile)) {
            if (zip.size() == 0) {
                throw new ZipException("the archive is empty");
            }
        }
    }

    protected DownloadableFile createContentFile(final File dataFile) {
        return new DownloadableArchiveFile(dataFile);
    }
}
