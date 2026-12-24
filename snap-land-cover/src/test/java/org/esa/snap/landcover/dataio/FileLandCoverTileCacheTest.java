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
import org.esa.snap.core.util.io.TiffFiles;
import org.esa.snap.core.dataio.AbstractProductReader;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.dataio.geotiff.GeoTiffProductReaderPlugIn;
import org.geotools.referencing.CRS;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.esa.snap.landcover.LandCoverTestFiles;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * The land-cover file cache must stay bounded and still return the values of the file (SNAP-4391, SNAP-4395).
 */
public class FileLandCoverTileCacheTest {

    private static final int WIDTH = FileLandCoverTile.BLOCK_SIZE + 44;
    private static final int HEIGHT = 4 * FileLandCoverTile.BLOCK_SIZE + 7;
    private static final int MAX_BLOCKS = 3;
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
    public void cacheIsBoundedAndEvictedBlocksAreReloadedCorrectly() throws Exception {
        final FileLandCoverTile tile = openTile();
        try {
            final double[][] s = new double[1][1];
            for (int y = 0; y < HEIGHT; y++) {
                assertTrue(tile.getSamples(new int[]{1}, new int[]{y}, s));
                assertEquals(value(1, y), s[0][0], 0.0);
            }
            final int cached = tile.getCachedBlockCount();
            assertTrue("cached blocks " + cached + " must be <= " + MAX_BLOCKS, cached <= MAX_BLOCKS);
            assertTrue("recently read blocks stay cached", cached > 0);

            // an evicted block is read again with the right content
            assertTrue(tile.getSamples(new int[]{5}, new int[]{0}, s));
            assertEquals(value(5, 0), s[0][0], 0.0);
            assertTrue(tile.getCachedBlockCount() <= MAX_BLOCKS);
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
            assertEquals(0, tile.getCachedBlockCount());
            tile.getSamples(new int[]{3}, new int[]{4}, s);
            assertEquals(value(3, 4), s[0][0], 0.0);
            assertEquals(1, tile.getCachedBlockCount());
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
            // concurrent misses may each load a block, but eviction must keep up
            assertTrue(tile.getCachedBlockCount() <= MAX_BLOCKS + futures.length);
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

    @Test
    @STTM("SNAP-4411")
    public void theLeastRecentlyUsedBlockIsEvicted() throws Exception {
        final FileLandCoverTile tile = openTile();
        try {
            final double[][] s = new double[1][1];
            final int b = FileLandCoverTile.BLOCK_SIZE;
            tile.getSamples(new int[]{1}, new int[]{0}, s);       // A
            tile.getSamples(new int[]{1}, new int[]{b}, s);       // B
            tile.getSamples(new int[]{1}, new int[]{2 * b}, s);   // C
            tile.getSamples(new int[]{2}, new int[]{1}, s);       // A again: now the most recent
            tile.getSamples(new int[]{1}, new int[]{3 * b}, s);   // D: one block too many
            assertEquals(MAX_BLOCKS, tile.getCachedBlockCount());
            assertTrue("A was used recently", tile.isBlockCached(1, 0));
            assertFalse("B is the least recently used", tile.isBlockCached(1, b));
            assertTrue(tile.isBlockCached(1, 2 * b));
            assertTrue(tile.isBlockCached(1, 3 * b));
        } finally {
            tile.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void integerTypesAreReadWithTheirSign() throws Exception {
        final int[] types = {ProductData.TYPE_UINT8, ProductData.TYPE_INT16, ProductData.TYPE_UINT16, ProductData.TYPE_INT32};
        final double[] values = {200, -300, 60000, -70000};
        for (int i = 0; i < types.length; i++) {
            final File file = LandCoverTestFiles.writeTiff(new File(dir, "type" + i + ".tif"), 4, 50, 10, types[i], null, values[i]);
            final LandCoverModel model = new FileLandCoverModel(new FileLandCoverModelDescriptor(file), new File[]{file},
                    Resampling.NEAREST_NEIGHBOUR);
            try {
                assertEquals(ProductData.getTypeString(types[i]), values[i],
                        model.getLandCover(new GeoPos(49.995, 10.005)), 0.0);
            } finally {
                model.dispose();
            }
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void aFileCutShortDoesNotOpen() throws Exception {
        final File file = LandCoverTestFiles.writeTiff(new File(dir, "cut.tif"), 600, 50, 10, ProductData.TYPE_UINT8,
                null, 1, 2, 3, 4, 5, 6, 7);
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(file, "rw")) {
            raf.setLength(raf.length() / 2);
        }
        final FileLandCoverModel model = new FileLandCoverModel(new FileLandCoverModelDescriptor(tiff), new File[]{file},
                Resampling.NEAREST_NEIGHBOUR);
        final FileLandCoverTile tile = new FileLandCoverTile(model, file, null,
                new GeoTiffProductReaderPlugIn().createReaderInstance(), ".zip");
        try {
            assertFalse("the reader would return zeros for the missing data", tile.isLoaded());
            try {
                tile.load();
                fail("IOException expected");
            } catch (java.io.IOException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("incomplete"));
            }
        } finally {
            tile.dispose();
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
        tile.setMaxCachedBlocks(MAX_BLOCKS);
        assertNotNull("the GeoTIFF must have been opened", tile.getTileGeocoding());
        return tile;
    }

    @Test
    @STTM("SNAP-4411")
    public void blocksHitSinceTheLastReadAreOrderedByUse() throws Exception {
        final FileLandCoverTile tile = openTile();
        try {
            final double[][] s = new double[1][1];
            final int b = FileLandCoverTile.BLOCK_SIZE;
            for (int block : new int[]{0, 1, 2, 1, 0, 3}) {   // hits on 1 and 0, then 3 is one too many
                tile.getSamples(new int[]{1}, new int[]{block * b}, s);
            }
            assertFalse("the least recently used", tile.isBlockCached(1, 2 * b));
            assertTrue(tile.isBlockCached(1, 0));
            assertTrue(tile.isBlockCached(1, b));
        } finally {
            tile.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void signedByteAndUnsignedIntAreReadWithTheirSign() throws Exception {
        final int[] types = {ProductData.TYPE_INT8, ProductData.TYPE_UINT32};
        final double[] values = {-100, 3_000_000_000d};
        for (int i = 0; i < types.length; i++) {
            final int type = types[i];
            final double value = values[i];
            // a product in memory: the GeoTIFF reader itself does not read unsigned 32 bit files correctly
            final ProductReader reader = new AbstractProductReader(null) {
                @Override
                protected Product readProductNodesImpl() throws IOException {
                    try {
                        final Product product = LandCoverTestFiles.createProduct(4, 50, 10);
                        final ProductData data = ProductData.createInstance(type, 16);
                        for (int k = 0; k < 16; k++) {
                            data.setElemDoubleAt(k, value);
                        }
                        product.addBand("b", type).setData(data);
                        return product;
                    } catch (Exception e) {
                        throw new IOException(e);
                    }
                }

                @Override
                protected void readBandRasterDataImpl(int x, int y, int w, int h, int stepX, int stepY, Band band, int destX,
                                                      int destY, int destW, int destH, ProductData data, ProgressMonitor pm) {
                    throw new IllegalStateException("the data is in memory");
                }
            };
            final FileLandCoverModel model = new FileLandCoverModel(new FileLandCoverModelDescriptor(tiff), new File[]{tiff},
                    Resampling.NEAREST_NEIGHBOUR);
            final FileLandCoverTile tile = new FileLandCoverTile(model, tiff, null, reader, ".zip");
            try {
                final double[][] s = new double[1][1];
                assertTrue(tile.getSamples(new int[]{1}, new int[]{1}, s));
                assertEquals(ProductData.getTypeString(type), value, s[0][0], 0.0);
            } finally {
                tile.dispose();
                model.dispose();
            }
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void scaledFilesAreReadAsPhysicalValues() throws Exception {
        final Product product = LandCoverTestFiles.createProduct(4, 50, 10);
        final Band band = product.addBand("scaled", ProductData.TYPE_UINT8);
        final byte[] raw = new byte[16];
        java.util.Arrays.fill(raw, (byte) 7);
        raw[1] = (byte) 255;
        band.setDataElems(raw);
        band.setScalingFactor(0.5);
        band.setScalingOffset(10);
        band.setNoDataValue(255);
        band.setNoDataValueUsed(true);
        final File file = new File(dir, "scaled.tif");
        ProductIO.writeProduct(product, file, "GeoTIFF", false, ProgressMonitor.NULL);
        product.dispose();

        final FileLandCoverModelDescriptor descriptor = new FileLandCoverModelDescriptor(file);
        descriptor.readFileProperties();
        assertEquals("13.5 does not fit into the file's bytes", ProductData.TYPE_FLOAT32, descriptor.getDataType());
        assertEquals(255 * 0.5 + 10, descriptor.getNoDataValue(), 0.0);
        final LandCoverModel model = descriptor.createLandCoverModel(Resampling.NEAREST_NEIGHBOUR);
        try {
            assertEquals(7 * 0.5 + 10, model.getLandCover(new GeoPos(49.995, 10.005)), 0.0);
            assertEquals(descriptor.getNoDataValue(), model.getLandCover(new GeoPos(49.995, 10.015)), 0.0);
        } finally {
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void scaledSignedBytesKeepTheirSign() throws Exception {
        final File file = new File(dir, "scaled_int8.tif");
        final Product product = LandCoverTestFiles.createProduct(4, 50, 10);
        final Band band = product.addBand("classes", ProductData.TYPE_INT8);
        band.setData(ProductData.createInstance(new byte[]{-3, 7, -128, 127, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0}));
        band.setScalingFactor(0.5);
        ProductIO.writeProduct(product, file, "GeoTIFF", false, ProgressMonitor.NULL);
        product.dispose();
        final FileLandCoverModelDescriptor descriptor = new FileLandCoverModelDescriptor(file);
        descriptor.readFileProperties();
        final LandCoverModel model = descriptor.createLandCoverModel(Resampling.NEAREST_NEIGHBOUR);
        try {
            final double[] expected = {-1.5, 3.5, -64, 63.5};
            for (int i = 0; i < 4; i++) {
                assertEquals(expected[i], model.getLandCover(new GeoPos(49.995, 10.005 + 0.01 * i)), 0.0);
            }
        } finally {
            model.dispose();
        }
    }

    /** a BigTIFF with one strip offset and one byte count */
    private static byte[] bigTiff(final long ifd, final long tags, final long count, final long dataOffset, final long dataLength) {
        final java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(100).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        b.putShort((short) 0x4949).putShort((short) 43).putShort((short) 8).putShort((short) 0).putLong(ifd);
        b.putLong(tags);
        b.putShort((short) 273).putShort((short) 16).putLong(count).putLong(dataOffset);
        b.putShort((short) 279).putShort((short) 16).putLong(1).putLong(dataLength);
        return b.array();
    }

    @Test
    @STTM("SNAP-4411")
    public void theDataEndOfABigTiffIsFoundAndDamagedHeadersAreAnIOException() throws Exception {
        final File file = new File(dir, "big.tif");
        Files.write(file.toPath(), bigTiff(16, 2, 1, 70, 30));
        assertEquals(100, TiffFiles.dataEnd(file));

        final long big = Long.MAX_VALUE / 2;
        final byte[][] damaged = {
                bigTiff(-5, 2, 1, 70, 30), bigTiff(big, 2, 1, 70, 30),            // position of the tags
                bigTiff(16, -1, 1, 70, 30), bigTiff(16, 1L << 31, 1, 70, 30), bigTiff(16, big, 1, 70, 30),   // their number
                bigTiff(16, 2, -1, 70, 30), bigTiff(16, 2, 1 << 27, 70, 30), bigTiff(16, 2, big, 70, 30),    // values of a tag
                bigTiff(16, 2, 1, -70, 30), bigTiff(16, 2, 1, Long.MAX_VALUE, 30)};                         // the data
        for (int i = 0; i < damaged.length; i++) {
            Files.write(file.toPath(), damaged[i]);
            try {
                TiffFiles.dataEnd(file);
                fail("IOException expected for case " + i);
            } catch (java.io.IOException expected) {
                // and no IllegalArgumentException or OutOfMemoryError
            }
        }
    }

    private static CrsGeoCoding utm(final int epsg, final double easting, final double northing) throws Exception {
        return new CrsGeoCoding(CRS.decode("EPSG:" + epsg), 100, 100, easting, northing, 1000, 1000, 0, 0);
    }

    /** every position of the raster must be inside its bounds, else the tile is skipped and the pixel lost */
    private static double[] assertBoundsHoldTheRaster(final GeoCoding geoCoding) {
        final double[] b = FileLandCoverTile.bounds(geoCoding, 100, 100);
        for (int y = 0; y <= 100; y += 2) {
            for (int x = 0; x <= 100; x += 2) {
                final GeoPos g = FileLandCoverModel.normalize(geoCoding.getGeoPos(new PixelPos(x, y), null));
                assertTrue(g + " outside " + java.util.Arrays.toString(b),
                        g.lat >= b[0] && g.lat <= b[1] && g.lon >= b[2] && g.lon <= b[3]);
            }
        }
        return b;
    }

    @Test
    @STTM("SNAP-4411")
    public void boundsOfProjectedRasters() throws Exception {
        final double[] utm = assertBoundsHoldTheRaster(utm(32633, 200_000, 7_800_000));   // 70 N: curved edges
        assertTrue("still a useful filter", utm[1] - utm[0] < 3 && utm[3] - utm[2] < 6);

        // zone 60 reaching over 180 E
        final double[] antimeridian = assertBoundsHoldTheRaster(utm(32660, 650_000, 5_600_000));
        assertTrue(antimeridian[2] <= -180 && antimeridian[3] >= 180);

        // polar stereographic around the poles
        final double[] north = assertBoundsHoldTheRaster(utm(3995, -50_000, 50_000));
        assertTrue(north[1] >= 90 && north[0] > 80);
        final double[] south = assertBoundsHoldTheRaster(utm(3031, -50_000, 50_000));
        assertTrue(south[0] <= -90 && south[1] < -80);
    }

    @Test
    @STTM("SNAP-4411")
    public void boundsAreTheWorldIfABorderPointIsInvalid() throws Exception {
        final GeoCoding geoCoding = new CrsGeoCoding(DefaultGeographicCRS.WGS84, 100, 100, 10, 50, 0.01, 0.01) {
            @Override
            public GeoPos getGeoPos(final PixelPos pixelPos, final GeoPos geoPos) {
                final GeoPos g = super.getGeoPos(pixelPos, geoPos);
                if (pixelPos.x == 100 && pixelPos.y == 100) {
                    g.setInvalid();
                }
                return g;
            }
        };
        assertArrayEquals(new double[]{-90, 90, -180, 180}, FileLandCoverTile.bounds(geoCoding, 100, 100), 0.0);
    }
}
