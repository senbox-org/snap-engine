package org.esa.snap.dem.dataio.copernicus.copernicus90m;

import org.esa.snap.core.util.SystemUtils;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.BitSet;

final class Copernicus90mMissingTileIndex {

    private static final String RESOURCE_NAME = "missing-tiles.txt";
    private static final int NUM_LATS = 180;
    private static final int NUM_LONS = 360;
    private static final BitSet MISSING_TILES = loadMissingTiles();

    private Copernicus90mMissingTileIndex() {
    }

    static boolean isMissing(final String latToken, final String lonToken) {
        final int idx = bitIndex(latToken, lonToken);
        return idx >= 0 && MISSING_TILES.get(idx);
    }

    private static int bitIndex(final String latToken, final String lonToken) {
        if (latToken == null || lonToken == null || latToken.length() < 2 || lonToken.length() < 2) {
            return -1;
        }
        final int lat = parseSigned(latToken, 'S', 'N');
        final int lon = parseSigned(lonToken, 'W', 'E');
        if (lat < -90 || lat >= 90 || lon < -180 || lon >= 180) {
            return -1;
        }
        return (lat + 90) * NUM_LONS + (lon + 180);
    }

    private static int parseSigned(final String token, final char negPrefix, final char posPrefix) {
        final char prefix = token.charAt(0);
        if (prefix != negPrefix && prefix != posPrefix) {
            return Integer.MIN_VALUE;
        }
        try {
            final int mag = Integer.parseInt(token, 1, token.length(), 10);
            return prefix == negPrefix ? -mag : mag;
        } catch (NumberFormatException e) {
            return Integer.MIN_VALUE;
        }
    }

    private static BitSet loadMissingTiles() {
        final BitSet missingTiles = new BitSet(NUM_LATS * NUM_LONS);
        final InputStream stream = Copernicus90mMissingTileIndex.class.getResourceAsStream(RESOURCE_NAME);
        if (stream == null) {
            SystemUtils.LOG.warning("Copernicus 90m missing tile index resource not found: " + RESOURCE_NAME);
            return missingTiles;
        }

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                final String tileName = line.trim();
                if (!tileName.isEmpty() && !tileName.startsWith("#")) {
                    final int sep = tileName.indexOf('_');
                    if (sep > 0) {
                        final int idx = bitIndex(tileName.substring(0, sep), tileName.substring(sep + 1));
                        if (idx >= 0) {
                            missingTiles.set(idx);
                        }
                    }
                }
            }
        } catch (IOException e) {
            SystemUtils.LOG.warning("Unable to read Copernicus 90m missing tile index: " + e.getMessage());
            missingTiles.clear();
        }
        return missingTiles;
    }
}
