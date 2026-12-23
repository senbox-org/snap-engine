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
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.landcover.LandCoverTestFiles;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.sun.net.httpserver.HttpServer;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.*;

public class FileLandCoverModelTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    // pixels (0,0) and (1,0) of a file at (50, 10)
    private static final GeoPos PIXEL_0 = new GeoPos(49.995, 10.005);
    private static final GeoPos PIXEL_1 = new GeoPos(49.995, 10.015);

    private static FileLandCoverModel model(FileLandCoverModelDescriptor descriptor, File... files) {
        return new FileLandCoverModel(descriptor, files, Resampling.NEAREST_NEIGHBOUR);
    }

    @Test
    @STTM("SNAP-4411")
    public void testNoDataOfTheFileIsUsed() throws Exception {
        final File file = LandCoverTestFiles.writeTiff(tmp.newFile("a.tif"), 4, 50, 10, ProductData.TYPE_UINT8, 255.0, 7, 255);
        final FileLandCoverModelDescriptor descriptor = new FileLandCoverModelDescriptor(file);
        descriptor.readFileProperties();
        assertEquals(255.0, descriptor.getNoDataValue(), 0.0);
        assertEquals(ProductData.TYPE_UINT8, descriptor.getDataType());

        final LandCoverModel model = descriptor.createLandCoverModel(Resampling.BILINEAR_INTERPOLATION);
        assertSame("class codes are not interpolated", Resampling.NEAREST_NEIGHBOUR, model.getResampling());
        assertEquals(7.0, model.getLandCover(PIXEL_0), 0.0);
        assertEquals(255.0, model.getLandCover(PIXEL_1), 0.0);
        assertEquals("outside", 255.0, model.getLandCover(new GeoPos(0, 0)), 0.0);
        model.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testNoDataOfTheFileIsMappedToTheDescriptorValue() throws Exception {
        final File file = LandCoverTestFiles.writeTiff(tmp.newFile("a.tif"), 4, 50, 10, ProductData.TYPE_UINT8, 255.0, 7, 255);
        final FileLandCoverModel model = model(new FileLandCoverModelDescriptor(file), file);
        assertEquals(-9999.0, model.getLandCover(PIXEL_1), 0.0);
        model.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testLongitudeAbove180IsNormalizedAndCallerPositionUnchanged() throws Exception {
        final File file = LandCoverTestFiles.writeTiff(tmp.newFile("a.tif"), 4, 50, -100, ProductData.TYPE_UINT8, null, 7);
        final FileLandCoverModel model = model(new FileLandCoverModelDescriptor(file), file);
        final GeoPos pos = new GeoPos(49.995, 260.005);
        assertEquals(7.0, model.getLandCover(pos), 0.0);
        assertEquals(260.005, pos.lon, 0.0);
        model.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testUnreadableFileIsAnErrorNotNoData() throws Exception {
        final File good = LandCoverTestFiles.writeTiff(tmp.newFile("a.tif"), 4, 50, 10, ProductData.TYPE_UINT8, null, 7);
        final File bad = tmp.newFile("bad.tif");
        Files.write(bad.toPath(), new byte[]{1, 2, 3});
        final FileLandCoverModel model = model(new FileLandCoverModelDescriptor(good), good, bad);
        assertEquals("covered by the readable file", 7.0, model.getLandCover(PIXEL_0), 0.0);
        for (int i = 0; i < 2; i++) {
            try {
                model.getLandCover(new GeoPos(0, 0));
                fail("IOException expected");
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("bad.tif"));
            }
        }
        model.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testMissingFileAndFileWithoutExtension() throws Exception {
        for (String name : new String[]{"missing.tif", "noextension"}) {
            final File file = new File(tmp.getRoot(), name);
            final FileLandCoverModel model = model(new FileLandCoverModelDescriptor(file), file);
            try {
                model.getLandCover(PIXEL_0);
                fail("IOException expected for " + name);
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().contains(name));
            }
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testFileThatFailedIsTriedAgain() throws Exception {
        final File good = LandCoverTestFiles.writeTiff(tmp.newFile("a.tif"), 4, 50, 10, ProductData.TYPE_UINT8, null, 7);
        final File later = tmp.newFile("later.tif");
        Files.write(later.toPath(), new byte[]{1, 2, 3});
        final FileLandCoverModel model = model(new FileLandCoverModelDescriptor(good), good, later);
        final GeoPos inLater = new GeoPos(39.995, 10.005);
        try {
            model.getLandCover(inLater);
            fail("IOException expected");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("later.tif"));
        }
        // the file becomes readable (e.g. the network is back); once the retry delay has passed it is used
        LandCoverTestFiles.writeTiff(later, 4, 40, 10, ProductData.TYPE_UINT8, null, 9);
        model.getTile(later).retryNow();
        assertEquals(9.0, model.getLandCover(inLater), 0.0);
        assertEquals(7.0, model.getLandCover(PIXEL_0), 0.0);
        model.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testFileWithoutReaderDoesNotReopenTheOthers() throws Exception {
        final File good = LandCoverTestFiles.writeTiff(tmp.newFile("a.tif"), 4, 50, 10, ProductData.TYPE_UINT8, null, 7);
        final File odd = tmp.newFile("odd.xyz");
        Files.write(odd.toPath(), new byte[]{1, 2, 3});
        final FileLandCoverModel model = model(new FileLandCoverModelDescriptor(good), good, odd);
        assertEquals(7.0, model.getLandCover(PIXEL_0), 0.0);
        final FileLandCoverTile tile = model.getTile(good);
        for (int i = 0; i < 2; i++) {
            try {
                model.getLandCover(new GeoPos(0, 0));
                fail("IOException expected");
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("odd.xyz"));
            }
        }
        assertSame("opened once", tile, model.getTile(good));
        assertEquals(7.0, model.getLandCover(PIXEL_0), 0.0);
        model.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testWhereFilesOverlapTheFirstWithDataWins() throws Exception {
        // same area: the first file has no data in its pixel 0, the second has 8 everywhere
        final File first = LandCoverTestFiles.writeTiff(tmp.newFile("first.tif"), 4, 50, 10, ProductData.TYPE_UINT8, 255.0, 255, 5);
        final File second = LandCoverTestFiles.writeTiff(tmp.newFile("second.tif"), 4, 50, 10, ProductData.TYPE_UINT8, 255.0, 8);
        final FileLandCoverModel model = model(new FileLandCoverModelDescriptor(first), first, second);
        for (int i = 0; i < 2; i++) {   // whatever was read before
            assertEquals("falls through to the second file", 8.0, model.getLandCover(PIXEL_0), 0.0);
            assertEquals("the first file has data", 5.0, model.getLandCover(PIXEL_1), 0.0);
        }
        model.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testNotOnTheServerIsNoDataAndAServerErrorIsAnError() throws Exception {
        final HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/lc/", exchange -> {
            final int code = exchange.getRequestURI().getPath().contains("broken") ? 500 : 404;
            exchange.sendResponseHeaders(code, -1);
            exchange.close();
        });
        server.start();
        try {
            final String root = "http://" + server.getAddress().getAddress().getHostAddress() + ":" +
                    server.getAddress().getPort() + "/lc/";
            final AbstractLandCoverModelDescriptor descriptor = new AbstractLandCoverModelDescriptor() {
                {
                    name = "remote test";
                    remotePath = root;
                    installDir = tmp.getRoot();
                }

                @Override
                public LandCoverModel createLandCoverModel(final Resampling resampling) {
                    return null;
                }
            };
            final FileLandCoverModel missing = new FileLandCoverModel(descriptor,
                    new File[]{new File(tmp.getRoot(), "missing.tif")}, Resampling.NEAREST_NEIGHBOUR);
            assertEquals("no coverage", -9999.0, missing.getLandCover(PIXEL_0), 0.0);
            missing.dispose();

            final FileLandCoverModel broken = new FileLandCoverModel(descriptor,
                    new File[]{new File(tmp.getRoot(), "broken.tif")}, Resampling.NEAREST_NEIGHBOUR);
            try {
                broken.getLandCover(PIXEL_0);
                fail("IOException expected: HTTP 500 is not 'no coverage'");
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("broken.tif"));
            }
            broken.dispose();
        } finally {
            server.stop(0);
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testDisposeBeforeUseAndUseAfterDispose() throws Exception {
        final File file = new File(tmp.getRoot(), "never_read.tif");
        final FileLandCoverModel model = model(new FileLandCoverModelDescriptor(file), file);
        model.dispose();
        model.dispose();
        try {
            model.getLandCover(PIXEL_0);
            fail("IOException expected");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("disposed"));
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testConcurrentReads() throws Exception {
        final File file = LandCoverTestFiles.writeTiff(tmp.newFile("a.tif"), 300, 50, 10, ProductData.TYPE_INT16, null,
                1, 2, 3, 4, 5, 6, 7);
        final FileLandCoverModel model = model(new FileLandCoverModelDescriptor(file), file);
        final ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            final List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                final int offset = t * 37;
                futures.add(pool.submit(() -> {
                    for (int k = 0; k < 90000; k += 11) {
                        final int i = (k + offset) % 90000;
                        final GeoPos pos = new GeoPos(50 - (i / 300 + 0.5) * 0.01, 10 + (i % 300 + 0.5) * 0.01);
                        assertEquals(1 + i % 7, model.getLandCover(pos), 0.0);
                    }
                    return null;
                }));
            }
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
            model.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testUTMZones() {
        assertEquals(1, FileLandCoverUTMModel.getZoneOfFile("LCV_UTM1_AAFC.zip"));
        assertEquals(10, FileLandCoverUTMModel.getZoneOfFile("LCV_UTM10_AAFC.zip"));
        assertEquals(0, FileLandCoverUTMModel.getZoneOfFile("LCV_AAFC.zip"));

        assertEquals(1, FileLandCoverUTMModel.getUTMZone(50, -180));
        assertEquals(1, FileLandCoverUTMModel.getUTMZone(50, 180));
        assertEquals(60, FileLandCoverUTMModel.getUTMZone(50, 179.99));
        assertEquals(17, FileLandCoverUTMModel.getUTMZone(45, -79));
        assertEquals("Norway", 32, FileLandCoverUTMModel.getUTMZone(60, 4));
        assertEquals("Svalbard", 33, FileLandCoverUTMModel.getUTMZone(78, 10));
        assertEquals(0, FileLandCoverUTMModel.getUTMZone(85, 10));
        assertEquals(0, FileLandCoverUTMModel.getUTMZone(-81, 10));
        assertEquals(0, FileLandCoverUTMModel.getUTMZone(Double.NaN, 10));
    }

    @Test
    @STTM("SNAP-4411")
    public void testUTMModelOpensOnlyTheFileOfTheZone() throws Exception {
        final File zone32 = LandCoverTestFiles.writeTiff(tmp.newFile("lc_UTM32_x.tif"), 4, 50, 10, ProductData.TYPE_UINT8, null, 7);
        final File zone33 = new File(tmp.getRoot(), "lc_UTM33_x.tif");   // does not exist
        final FileLandCoverUTMModel model = new FileLandCoverUTMModel(new FileLandCoverModelDescriptor(zone32),
                new File[]{zone33, zone32}, Resampling.NEAREST_NEIGHBOUR);
        assertEquals(7.0, model.getLandCover(PIXEL_0), 0.0);
        assertEquals("polar", -9999.0, model.getLandCover(new GeoPos(88, 10)), 0.0);
        assertEquals("zone without a file", -9999.0, model.getLandCover(new GeoPos(50, -179)), 0.0);
        try {
            model.getLandCover(new GeoPos(50, 15));
            fail("the file of zone 33 cannot be read");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("UTM33"));
        }
        model.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testFileLoadedBetweenTheTwoPassesIsRead() throws Exception {
        // "first" can't be opened; when the second pass asks for it, "later" becomes readable (as by another thread)
        final File first = new File(tmp.getRoot(), "first.tif");
        final File later = tmp.newFile("later.tif");
        Files.write(later.toPath(), new byte[]{1, 2, 3});
        final boolean[] repaired = {false};
        final FileLandCoverModel model = new FileLandCoverModel(new FileLandCoverModelDescriptor(first),
                new File[]{first, later}, Resampling.NEAREST_NEIGHBOUR) {
            @Override
            protected FileLandCoverTile openTile(final File file, final String archiveExt) throws IOException {
                if (!file.equals(first)) {
                    return super.openTile(file, archiveExt);
                }
                return new FileLandCoverTile(this, file, createReader(file), archiveExt) {
                    @Override
                    public boolean load() throws IOException {
                        if (repaired[0]) {
                            final FileLandCoverTile other = getTile(later);
                            other.retryNow();
                            assertTrue(other.load());
                        }
                        return false;
                    }
                };
            }
        };
        try {
            model.getLandCover(new GeoPos(39.995, 10.005));
            fail("later.tif is not readable yet");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("later.tif"));
        }
        LandCoverTestFiles.writeTiff(later, 4, 40, 10, ProductData.TYPE_UINT8, null, 9);
        repaired[0] = true;
        assertEquals("not a silent no-data", 9.0, model.getLandCover(new GeoPos(39.995, 10.005)), 0.0);
        model.dispose();
    }

    private static void assertDisposed(final LandCoverModel model, final GeoPos... positions) throws Exception {
        for (GeoPos pos : positions) {
            try {
                model.getLandCover(pos);
                fail("IOException expected at " + pos);
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("disposed"));
            }
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testReadAfterDisposeOfOpenFiles() throws Exception {
        final File file = LandCoverTestFiles.writeTiff(tmp.newFile("lc_UTM32_x.tif"), 4, 50, 10, ProductData.TYPE_UINT8, null, 7);
        final GeoPos outside = new GeoPos(0, 0);
        final FileLandCoverModel[] models = {model(new FileLandCoverModelDescriptor(file), file),
                new FileLandCoverUTMModel(new FileLandCoverModelDescriptor(file), new File[]{file}, Resampling.NEAREST_NEIGHBOUR)};
        for (FileLandCoverModel model : models) {
            assertEquals(7.0, model.getLandCover(PIXEL_0), 0.0);
            assertEquals(-9999.0, model.getLandCover(outside), 0.0);
            model.dispose();
            assertDisposed(model, PIXEL_0, outside, new GeoPos(88, 10));
        }
        assertTrue("the file is closed", file.delete());
    }
}
