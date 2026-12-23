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
import org.esa.snap.runtime.Config;

import java.io.File;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.prefs.Preferences;

/**
 * Access to the auxdata settings (snap.auxdata.properties).
 * <p>
 * A value can be overridden with a Java system property of the same name ({@code -DOrbitFiles.dorisVOROrbitPath=...});
 * {@code ${name}} variables in values are expanded in both cases. {@code AuxDataPath} defaults to
 * {@link SystemUtils#getAuxDataPath()} unless the user's properties or {@code -DAuxDataPath} set it.
 */
public final class Settings {

    private static volatile Settings _instance;
    static final String SNAP_AUXDATA = "snap.auxdata";
    private static final String AUX_DATA_PATH = "AuxDataPath";
    private static final int MAX_EXPANSIONS = 100;

    private final Preferences auxdataPreferences;
    private final Set<String> reportedMissingKeys = ConcurrentHashMap.newKeySet();

    /**
     * @return The unique instance of this class.
     */
    public static Settings instance() {
        Settings settings = _instance;
        if (settings == null) {
            synchronized (Settings.class) {
                settings = _instance;
                if (settings == null) {
                    // created on first use, so a failure is reported each time instead of poisoning the class
                    settings = new Settings();
                    _instance = settings;
                }
            }
        }
        return settings;
    }

    private Settings() {
        auxdataPreferences = Config.instance(SNAP_AUXDATA).load().preferences();
        final String sysAuxDataPath = System.getProperty(AUX_DATA_PATH);
        if (sysAuxDataPath != null) {
            auxdataPreferences.put(AUX_DATA_PATH, sysAuxDataPath);
        } else if (auxdataPreferences.get(AUX_DATA_PATH, null) == null) {
            // only the default: a user setting in snap.auxdata.properties is kept
            auxdataPreferences.put(AUX_DATA_PATH, SystemUtils.getAuxDataPath().toString());
        }
    }

    /**
     * @return the value of the key (system property first), with variables expanded; "" if it is not set
     */
    public String get(final String key) {
        return get(key, "");
    }

    /**
     * @return the value of the key (system property first), with variables expanded; {@code defaultValue} if it is
     * not set
     */
    public String get(final String key, final String defaultValue) {
        final String propVal = System.getProperty(key);
        if (propVal != null) {
            return expand(propVal);
        }
        return auxdataPreferences.get(key, defaultValue);
    }

    /**
     * Expands ${name} variables from the auxdata settings and system properties. Unknown variables are left as they
     * are; a cycle stops the expansion (and is logged).
     */
    String expand(String value) {
        int pos = 0;
        for (int n = 0; n < MAX_EXPANSIONS; n++) {
            final int start = value.indexOf("${", pos);
            if (start < 0) {
                return value;
            }
            final int end = value.indexOf('}', start + 2);
            if (end < 0) {
                return value;
            }
            final String name = value.substring(start + 2, end);
            String replacement = System.getProperty(name);
            if (replacement == null) {
                replacement = auxdataPreferences.get(name, null);
            }
            if (replacement == null || replacement.contains("${" + name + "}")) {
                pos = end + 1;  // unknown or self-referencing: leave it
                continue;
            }
            value = value.substring(0, start) + replacement + value.substring(end + 1);
            pos = start;
        }
        SystemUtils.LOG.warning("Too many variable expansions (a cycle?) in auxdata value '" + value + "'");
        return value;
    }

    /**
     * @return the value of the key with '/' separators and a trailing '/'; "" (and a warning, once per key) if the
     * key is not set. It used to return "/" - the file-system root - for a missing key.
     */
    public static String getPath(final String tag) {
        String path = instance().get(tag);
        if (path.trim().isEmpty()) {
            if (instance().reportedMissingKeys.add(tag)) {
                SystemUtils.LOG.warning("Auxdata setting " + tag + " is not set in snap.auxdata.properties");
            }
            return "";
        }
        path = path.replace("\\", "/");
        if (!path.endsWith("/"))
            path += "/";
        return path;
    }

    public File getAuxDataFolder() {
        return new File(auxdataPreferences.get(AUX_DATA_PATH, ""));
    }

}
