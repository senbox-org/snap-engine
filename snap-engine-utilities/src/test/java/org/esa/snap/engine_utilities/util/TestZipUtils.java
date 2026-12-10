/*
 * Copyright (C) 2026 SkyWatch Space Applications Inc. https://www.skywatch.com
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

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** The zip probes release the file: reader plugins call them on every qualification (Windows locks open files). */
public class TestZipUtils {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private File zip() throws Exception {
        final File zip = tmp.newFile("PRODUCT.zip");
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(zip))) {
            out.putNextEntry(new ZipEntry("PRODUCT/VOL-ALPSRP001.vol"));
            out.write("x".getBytes(StandardCharsets.US_ASCII));
            out.closeEntry();
        }
        return zip;
    }

    @Test
    public void findInZipFindsAndReleasesTheZip() throws Exception {
        final File zip = zip();
        assertNotNull(ZipUtils.findInZip(zip, "", ".vol", "vol-alp"));
        assertNull(ZipUtils.findInZip(zip, "", ".xml", ""));
        // on Windows the delete fails while any handle is open
        Files.delete(zip.toPath());
        assertFalse(zip.exists());
    }

    @Test
    public void getRootFolderReleasesTheZip() throws Exception {
        final File zip = zip();
        assertEquals("PRODUCT/", ZipUtils.getRootFolder(zip, ".vol"));
        // the header name is matched case-insensitively, as the entry name already was
        assertEquals("PRODUCT/", ZipUtils.getRootFolder(zip, ".VOL"));
        Files.delete(zip.toPath());
        assertTrue(!zip.exists());
    }
}
