/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package org.esa.snap.landcover.dataio;

import org.esa.snap.core.util.SystemUtils;
import org.json.simple.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.Iterator;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

/**
 * The files found by the STAC searches of a land cover, one entry per area, kept in its install folder. Failing to read
 * or write it is never an error: the land cover then just needs its catalog.
 */
final class StacSearchMemory {

    static final String FILE_NAME = "stac_searches.properties";
    static final int MAX_SEARCHES = 1000;
    private static final String SEPARATOR = "|";   // not allowed in file names

    private StacSearchMemory() {
    }

    private static String key(final JSONObject aoi) {
        // the order of the members of a JSONObject may vary, that of its arrays doesn't
        final String area = aoi.get("type") + " " + aoi.get("coordinates");
        return UUID.nameUUIDFromBytes(area.getBytes(StandardCharsets.UTF_8)).toString();
    }

    /** @return the file names of an earlier search of the area; empty if there is none */
    static synchronized List<String> load(final File folder, final JSONObject aoi) {
        final String names = read(folder).getProperty(key(aoi));
        return names == null || names.isEmpty() ? Collections.emptyList() : Arrays.asList(names.split("\\|"));
    }

    static synchronized void save(final File folder, final JSONObject aoi, final List<String> fileNames) {
        final Properties searches = read(folder);
        final String names = String.join(SEPARATOR, fileNames);
        if (names.equals(searches.setProperty(key(aoi), names))) {
            return;
        }
        if (searches.size() > MAX_SEARCHES) {
            final String current = key(aoi);
            // first the searches whose files are gone, then any
            searches.entrySet().removeIf(e -> !e.getKey().equals(current)
                    && Arrays.stream(e.getValue().toString().split("\\|")).anyMatch(n -> !new File(folder, n).isFile()));
            for (Iterator<Object> it = searches.keySet().iterator(); it.hasNext() && searches.size() > MAX_SEARCHES; ) {
                if (!it.next().equals(current)) {
                    it.remove();
                }
            }
        }
        Path part = null;
        try {
            // java.io: a file made by Files.createTempFile could be read by its owner only
            part = File.createTempFile("stac_searches", ".part", folder).toPath();
            try (Writer writer = Files.newBufferedWriter(part, StandardCharsets.UTF_8)) {
                searches.store(writer, "The files of each area searched, used when the catalog can't be reached");
            }
            Files.move(part, folder.toPath().resolve(FILE_NAME), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            SystemUtils.LOG.fine("Unable to save " + FILE_NAME + " in " + folder + ": " + e.getMessage());
            if (part != null) {
                part.toFile().delete();
            }
        }
    }

    private static Properties read(final File folder) {
        final Properties searches = new Properties();
        final File file = new File(folder, FILE_NAME);
        if (file.isFile()) {
            try (Reader reader = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
                searches.load(reader);
            } catch (IOException | IllegalArgumentException e) {
                SystemUtils.LOG.fine("Unable to read " + file + ": " + e.getMessage());
                searches.clear();
            }
        }
        return searches;
    }
}
