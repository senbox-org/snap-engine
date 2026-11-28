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

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.core.util.CachingObjectArray;
import org.esa.snap.core.util.ObjectArray;
import org.esa.snap.dataio.geotiff.GeoTiffProductReaderPlugIn;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * The land-cover file line cache must stay bounded, like the external-DEM one (SNAP-4391): before the
 * fix, eviction cleared the list position instead of the line number, through a setter that only fills
 * empty slots, so every line read stayed on the heap.
 */
public class FileLandCoverTileCacheTest {

    private static final int WIDTH = 16;
    private static final int HEIGHT = 3 * FileLandCoverTile.getMaxCachedLines() + 7;
    private static final double NO_DATA = -9999.0;

    private static File dir;
    private static File tiff;

    @BeforeClass
    public static void writeTiff() throws Exception {
        dir = Files.createTempDirectory("landcover-cache").toFile();
        tiff = new File(dir, "landcover.tif");
        final Product product = new Product("lc", "test", WIDTH, HEIGHT);
        final Band band = product.addBand("land_cover", ProductData.TYPE_FLOAT32);
        final float[] data = new float[WIDTH * HEIGHT];
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                data[y * WIDTH + x] = value(x, y);
            }
        }
        band.setDataElems(data);
        product.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, WIDTH, HEIGHT, 10.0, 50.0, 0.01, 0.01));
        ProductIO.writeProduct(product, tiff, "GeoTIFF", false, ProgressMonitor.NULL);
        product.dispose();
    }

    @AfterClass
    public static void deleteTiff() {
        final File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                f.delete();
            }
        }
        dir.delete();
    }

    @Test
    @STTM("SNAP-4395")
    public void lineCacheIsBoundedAndEvictedLinesAreReloadedCorrectly() throws Exception {
        final FileLandCoverTile tile = openTile();
        try {
            final double[][] s = new double[1][1];
            for (int y = 0; y < HEIGHT; y++) {
                assertTrue(tile.getSamples(new int[]{1}, new int[]{y}, s));
                assertEquals(value(1, y), s[0][0], 0.0);
            }
            final int cached = countCachedLines(tile);
            assertTrue("cached lines " + cached + " must be <= " + FileLandCoverTile.getMaxCachedLines(),
                       cached <= FileLandCoverTile.getMaxCachedLines());
            assertTrue("recently read lines stay cached", cached > 0);

            // an evicted line is read again with the right content
            assertTrue(tile.getSamples(new int[]{5}, new int[]{0}, s));
            assertEquals(value(5, 0), s[0][0], 0.0);
            assertTrue(countCachedLines(tile) <= FileLandCoverTile.getMaxCachedLines());
        } finally {
            tile.dispose();
        }
    }

    @Test
    @STTM("SNAP-4395")
    public void clearCacheEmptiesTheCache() throws Exception {
        final FileLandCoverTile tile = openTile();
        try {
            final double[][] s = new double[1][1];
            for (int y = 0; y < 10; y++) {
                tile.getSamples(new int[]{0}, new int[]{y}, s);
            }
            tile.clearCache();
            assertEquals(0, countCachedLines(tile));
            tile.getSamples(new int[]{3}, new int[]{4}, s);
            assertEquals(value(3, 4), s[0][0], 0.0);
            assertEquals(1, countCachedLines(tile));
        } finally {
            tile.dispose();
        }
    }

    @Test
    @STTM("SNAP-4395")
    public void concurrentReadsKeepTheCacheBounded() throws Exception {
        final FileLandCoverTile tile = openTile();
        final ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            final Future<?>[] futures = new Future<?>[4];
            for (int t = 0; t < futures.length; t++) {
                final int offset = t * 97;
                futures[t] = pool.submit(() -> {
                    final double[][] s = new double[1][1];
                    for (int k = 0; k < 3 * HEIGHT; k++) {
                        final int y = (offset + k * 7) % HEIGHT;
                        tile.getSamples(new int[]{2}, new int[]{y}, s);
                        assertEquals(value(2, y), s[0][0], 0.0);
                    }
                    return null;
                });
            }
            for (Future<?> f : futures) {
                f.get(60, TimeUnit.SECONDS);
            }
            // concurrent misses may each load a line, but eviction must keep up: at most one extra line per thread
            assertTrue(countCachedLines(tile) <= FileLandCoverTile.getMaxCachedLines() + futures.length);
        } finally {
            pool.shutdownNow();
            tile.dispose();
        }
    }

    @Test
    @STTM("SNAP-4395")
    public void noDataSamplesAreReportedAsNaN() throws Exception {
        final FileLandCoverTile tile = openTile();
        try {
            final double[][] s = new double[2][2];
            // value(x, y) is NO_DATA where x == 7 and y % 10 == 3
            assertFalse(tile.getSamples(new int[]{6, 7}, new int[]{3, 4}, s));
            assertEquals(value(6, 3), s[0][0], 0.0);
            assertTrue(Double.isNaN(s[0][1]));
            assertEquals(value(6, 4), s[1][0], 0.0);
            assertEquals(value(7, 4), s[1][1], 0.0);
        } finally {
            tile.dispose();
        }
    }

    @Test
    @STTM("SNAP-4395")
    public void fileLandCoverModelReturnsTheFileValues() throws Exception {
        final LandCoverModel model = new FileLandCoverModel(new FileLandCoverModelDescriptor(tiff), new File[]{tiff},
                                                            Resampling.NEAREST_NEIGHBOUR);
        try {
            for (int y = 0; y < HEIGHT; y += 13) {
                // centre of pixel (5, y): this CrsGeoCoding constructor puts (easting, northing) at the centre of pixel (0, 0)
                final GeoPos geoPos = new GeoPos(50.0 - y * 0.01, 10.0 + 5 * 0.01);
                final double expected = value(5, y);
                assertEquals("line " + y, expected, model.getLandCover(geoPos), 0.0);
            }
        } finally {
            model.dispose();
        }
    }

    private static float value(int x, int y) {
        if (x == 7 && y % 10 == 3) {
            return (float) NO_DATA;
        }
        return x + 100f * y;
    }

    private static FileLandCoverTile openTile() throws Exception {
        final FileLandCoverModel model = new FileLandCoverModel(new FileLandCoverModelDescriptor(tiff), new File[]{tiff},
                                                                Resampling.NEAREST_NEIGHBOUR);
        final FileLandCoverTile tile = new FileLandCoverTile(model, tiff, null,
                                                             new GeoTiffProductReaderPlugIn().createReaderInstance(), ".zip");
        assertNotNull("the GeoTIFF must have been opened", tile.getTileGeocoding());
        return tile;
    }

    private static int countCachedLines(FileLandCoverTile tile) throws Exception {
        final CachingObjectArray linesCache = (CachingObjectArray) field(FileLandCoverTile.class, "linesCache").get(tile);
        final ObjectArray objectArray = (ObjectArray) field(CachingObjectArray.class, "objectArray").get(linesCache);
        int count = 0;
        for (int i = objectArray.getMinIndex(); i <= objectArray.getMaxIndex(); i++) {
            if (objectArray.getObject(i) != null) {
                count++;
            }
        }
        return count;
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        final Field f = type.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }
}
