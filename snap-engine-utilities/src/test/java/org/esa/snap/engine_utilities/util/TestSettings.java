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
import org.esa.snap.engine_utilities.util.Settings;
import org.esa.snap.runtime.Config;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static junit.framework.TestCase.*;

/**
 * Settings Tester.
 *
 * @author lveci
 */
public class TestSettings {

    @Before
    public void SetUp() throws IOException {
        Path propFile = SystemUtils.getApplicationHomeDir().toPath().resolve("snap-engine").resolve("etc/snap.auxdata.properties");
        if(!Files.exists(propFile)) {
            propFile = SystemUtils.getApplicationHomeDir().toPath().resolve("../etc/snap.auxdata.properties");
        }
        if(!propFile.toFile().exists()) {
            throw new IOException("Unable to locate snap.auxdata.properties");
        }
        Config.instance(Settings.SNAP_AUXDATA).load(propFile);
    }

    @Test
    public void testLoadSettings() {
        final Settings settings = Settings.instance();

        String value1 = settings.get("OrbitFiles.dorisVOROrbitPath");
        assertFalse(value1.isEmpty());
        assertFalse("variables must be expanded: " + value1, value1.contains("${"));

        String value2 = settings.get("DEM.srtm3GeoTiffDEM_FTP");
        assertFalse(value2.isEmpty());
    }

    @Test
    public void testGet() {
        String value1 = Settings.instance().get("DEM.srtm3GeoTiffDEM_FTP");
        assertEquals("xftp.jrc.it", value1);
    }

    @Test
    public void testGetAuxDataPath() {

        String value2 = Settings.instance().get("AuxDataPath");
        assertEquals(value2, SystemUtils.getAuxDataPath().toString());
    }

    @Test
    public void testVariableReplacement() {
        String value3 = Settings.instance().get("demPath");
        assertFalse(value3, value3.contains("AuxDataPath"));
    }

    @Test
    public void testGetAuxDataProperty() {
        final Settings settings = Settings.instance();

        String value = settings.get("DEM.srtm3GeoTiffDEM_FTP");
        assertFalse(value.isEmpty());
    }

    @Test
    public void testNotFound() {
        final Settings settings = Settings.instance();

        String value = settings.get("string not found");
        assertTrue(value.isEmpty());
    }

    @Test
    public void testAuxdataIsDownloadedOverHttps() throws IOException {
        final Path moduleCopy = java.nio.file.Paths.get("src/main/resources/etc/snap.auxdata.properties");
        if (!Files.exists(moduleCopy)) {
            return; // not run from the module folder
        }
        final String module = new String(Files.readAllBytes(moduleCopy), java.nio.charset.StandardCharsets.UTF_8);
        assertFalse("auxdata must be fetched over https", module.contains("http://step.esa.int"));
        // remote folders get file names appended: ".../Doris/vor" + "2008.zip" asked for ".../Doris/vor2008.zip"
        for (String line : module.split("\r?\n")) {
            final int eq = line.indexOf('=');
            if (!line.trim().startsWith("#") && eq > 0) {
                final String value = line.substring(eq + 1).trim();
                if (value.startsWith("https://") && !value.substring(value.lastIndexOf('/') + 1).contains(".")) {
                    assertTrue("a remote folder must end with '/': " + line, value.endsWith("/"));
                }
            }
        }

        final Path installedCopy = java.nio.file.Paths.get("../etc/snap.auxdata.properties");
        if (Files.exists(installedCopy)) {
            final String installed = new String(Files.readAllBytes(installedCopy), java.nio.charset.StandardCharsets.UTF_8);
            assertEquals("the module copy of snap.auxdata.properties must match etc/",
                         installed.replace("\r\n", "\n"), module.replace("\r\n", "\n"));
        }
    }

    @Test
    public void testMissingKeyIsNotTheFileSystemRoot() {
        assertEquals("", Settings.getPath("No.such.key"));
        assertEquals("used to be \"/\"", "", Settings.getPath("No.such.key"));
    }

    @Test
    public void testSystemPropertyOverridesBothGetters() {
        final String key = "Test.override." + System.nanoTime();
        System.setProperty(key, "${AuxDataPath}/override");
        try {
            final String expected = Settings.instance().get("AuxDataPath") + "/override";
            assertEquals(expected, Settings.instance().get(key));
            assertEquals(expected, Settings.instance().get(key, "default"));
            assertTrue(Settings.getPath(key).endsWith("/override/"));
        } finally {
            System.clearProperty(key);
        }
    }

    @Test
    public void testExpansionStopsOnCycles() {
        final String a = "Test.cycleA." + System.nanoTime();
        final String b = "Test.cycleB." + System.nanoTime();
        System.setProperty(a, "${" + b + "}");
        System.setProperty(b, "${" + a + "}");
        try {
            // must return (it looped forever in the preferences' own resolver)
            assertNotNull(Settings.instance().get(a));
            System.setProperty(a, "x${" + a + "}");
            assertEquals("x${" + a + "}", Settings.instance().get(a));
        } finally {
            System.clearProperty(a);
            System.clearProperty(b);
        }
    }
}
