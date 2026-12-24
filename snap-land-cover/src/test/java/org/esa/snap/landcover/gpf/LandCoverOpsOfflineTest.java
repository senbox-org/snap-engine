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
package org.esa.snap.landcover.gpf;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.ProgressMonitor;
import eu.esa.snap.core.util.ProgressMonitorContext;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.GPF;
import org.esa.snap.core.gpf.OperatorCancelException;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.landcover.LandCoverTestFiles;
import org.esa.snap.landcover.dataio.AbstractLandCoverModelDescriptor;
import org.esa.snap.landcover.dataio.FileLandCoverModel;
import org.esa.snap.landcover.dataio.LandCoverModel;
import org.esa.snap.landcover.dataio.LandCoverModelDescriptor;
import org.esa.snap.landcover.dataio.LandCoverModelRegistry;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import static org.junit.Assert.*;

/** AddLandCover and Land-Cover-Mask with a local file, through GPF */
public class LandCoverOpsOfflineTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private Product source;
    private File landCover;

    @BeforeClass
    public static void loadOperators() {
        GPF.getDefaultInstance().getOperatorSpiRegistry().loadOperatorSpis();
    }

    @Before
    public void setUp() throws Exception {
        source = LandCoverTestFiles.createProduct(4, 50, 10);
        final Band band = source.addBand("data", ProductData.TYPE_INT16);
        final short[] values = new short[16];
        for (int i = 0; i < 16; i++) {
            values[i] = (short) (i + 1);
        }
        band.setData(ProductData.createInstance(values));
        band.setScalingFactor(0.1);
        band.setNoDataValue(-1);
        band.setNoDataValueUsed(true);
        landCover = LandCoverTestFiles.writeTiff(tmp.newFile("lc.tif"), 4, 50, 10, ProductData.TYPE_UINT8, 255.0, 10, 20, 30, 255);
    }

    private static Map<String, Object> params(Object... keysAndValues) {
        final Map<String, Object> map = new HashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return map;
    }

    private Product addLandCover() {
        return GPF.createProduct("AddLandCover", params("externalFiles", new File[]{landCover}), source);
    }

    private static double[] read(final Band band) throws Exception {
        return band.readPixels(0, 0, 4, 1, new double[4], ProgressMonitor.NULL);
    }

    private static void assertFails(final String message, final String op, final Map<String, Object> params, final Product product) {
        try {
            GPF.createProduct(op, params, product);
        } catch (OperatorException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(message));
            return;
        }
        fail("OperatorException expected: " + message);
    }

    @Test
    @STTM("SNAP-4411")
    public void testExternalFile() throws Exception {
        final Product target = addLandCover();
        assertEquals("only the external file, not the default model", 2, target.getNumBands());
        final Band band = target.getBand("land_cover_lc.tif");
        assertEquals(ProductData.TYPE_UINT8, band.getDataType());
        assertEquals(255.0, band.getNoDataValue(), 0.0);
        assertArrayEquals(new double[]{10, 20, 30, 255}, read(band), 0.0);
        target.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testDisposeClosesTheLandCoverFile() throws Exception {
        final AddLandCoverOp op = new AddLandCoverOp();
        op.setParameterDefaultValues();
        op.setSourceProduct(source);
        op.setParameter("externalFiles", new File[]{landCover});
        read(op.getTargetProduct().getBand("land_cover_lc.tif"));
        op.dispose();
        assertTrue("the file is closed", landCover.delete());
    }

    @Test
    @STTM("SNAP-4411")
    public void testLandCoverReachesOperatorsThatCopyTheBand() throws Exception {
        final Product withLandCover = addLandCover();
        final Product masked = GPF.createProduct("Land-Cover-Mask", params("landCoverBand", "land_cover_lc.tif",
                "validLandCoverClasses", new int[]{10, 30}, "includeOtherBands", true), withLandCover);
        // the copied band is read first: its image used to stay empty (zeros)
        assertArrayEquals(new double[]{10, 20, 30, 255}, read(masked.getBand("land_cover_lc.tif")), 0.0);
        final Band band = masked.getBand("data_masked");
        assertNull(masked.getBand("land_cover_lc.tif_masked"));
        assertEquals(0.1, band.getScalingFactor(), 0.0);
        assertArrayEquals("scaled values are kept", new double[]{0.1, -0.1, 0.3, -0.1}, read(band), 1e-6);
        assertFalse(band.isPixelValid(1, 0));
        masked.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testMaskWithExpressionWritesTheData() throws Exception {
        final Product masked = GPF.createProduct("Land-Cover-Mask", params("validPixelExpression", "data > 0.25"), source);
        assertArrayEquals(new double[]{-0.1, -0.1, 0.3, 0.4}, read(masked.getBand("data_masked")), 1e-6);
        masked.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testMaskExpressionMustBeACondition() throws Exception {
        // it used to give the output value: used as a condition, this would be true everywhere and mask nothing
        assertFails("must be a condition", "Land-Cover-Mask", params("validPixelExpression", "data > 0.25 ? data : -9999"), source);
        assertFails("must be a condition", "Land-Cover-Mask", params("validPixelExpression", "data"), source);

        source.addMask("m", "data > 0.25", "", java.awt.Color.RED, 0.5);
        for (String condition : new String[]{"m", "!m == false", "data > 0.25 ? true : false", "data > 0.25 && !(data > 9)"}) {
            final Product masked = GPF.createProduct("Land-Cover-Mask", params("validPixelExpression", condition), source);
            assertArrayEquals(condition, new double[]{-0.1, -0.1, 0.3, 0.4}, read(masked.getBand("data_masked")), 1e-6);
            masked.dispose();
        }
        // with classes the expression is not used, whatever it is (the dialog writes both)
        final Product withLandCover = addLandCover();
        GPF.createProduct("Land-Cover-Mask", params("landCoverBand", "land_cover_lc.tif", "validLandCoverClasses",
                new int[]{10}, "validPixelExpression", "data"), withLandCover).dispose();
        withLandCover.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testPixelsInvalidInTheSourceStayInvalid() throws Exception {
        final Band band = source.addBand("unscaled", ProductData.TYPE_FLOAT32);
        band.setData(ProductData.createInstance(new float[]{1, 2, 3, 4, 1, 2, 3, 4, 1, 2, 3, 4, 1, 2, 3, 4}));
        band.setNoDataValue(-5);
        band.setNoDataValueUsed(true);
        band.setValidPixelExpression("unscaled != 2");
        final Product masked = GPF.createProduct("Land-Cover-Mask", params("validPixelExpression", "data < 0.35"), source);
        assertArrayEquals(new double[]{1, -5, 3, -5}, read(masked.getBand("unscaled_masked")), 0.0);
        masked.dispose();
    }

    /** e.g. a band subset that dropped the flag band: such products could be masked before the expression was used */
    @Test
    @STTM("SNAP-4411")
    public void testValidPixelExpressionWithoutItsBandIsIgnored() throws Exception {
        final Band band = source.addBand("dangling", ProductData.TYPE_FLOAT32);
        band.setData(ProductData.createInstance(new float[]{1, 2, 3, 4, 1, 2, 3, 4, 1, 2, 3, 4, 1, 2, 3, 4}));
        band.setNoDataValue(-5);
        band.setNoDataValueUsed(true);
        band.setValidPixelExpression("!flags.INVALID");
        final Product masked = GPF.createProduct("Land-Cover-Mask", params("validPixelExpression", "data < 0.35"), source);
        assertArrayEquals(new double[]{1, 2, 3, -5}, read(masked.getBand("dangling_masked")), 0.0);
        masked.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testZeroStaysAValueWhenTheSourceHasNoNoData() throws Exception {
        source.addBand("plain", ProductData.TYPE_FLOAT32)
                .setData(ProductData.createInstance(new float[]{0, 2, 0, 4, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0}));
        final Product masked = GPF.createProduct("Land-Cover-Mask", params("validPixelExpression", "data < 0.35"), source);
        final Band band = masked.getBand("plain_masked");
        assertArrayEquals(new double[]{0, 2, 0, Double.NaN}, read(band), 0.0);
        assertTrue(band.isPixelValid(0, 0));
        assertFalse(band.isPixelValid(3, 0));
        masked.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testBandsNamedByTheUserAreMasked() throws Exception {
        final Product withLandCover = addLandCover();
        final Product masked = GPF.createProduct("Land-Cover-Mask", params("validPixelExpression", "data < 0.25",
                "sourceBands", new String[]{"land_cover_lc.tif"}), withLandCover);
        assertArrayEquals(new double[]{10, 20, 255, 255}, read(masked.getBand("land_cover_lc.tif_masked")), 0.0);
        masked.dispose();
        assertFails("No band to mask", "Land-Cover-Mask", params("landCoverBand", "land_cover_lc.tif",
                "validLandCoverClasses", new int[]{10}, "sourceBands", new String[]{"land_cover_lc.tif"}), withLandCover);
        withLandCover.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testTruncatedExternalFileIsAnErrorNotClassZero() throws Exception {
        final byte[] bytes = Files.readAllBytes(landCover.toPath());
        final int end = (int) org.esa.snap.core.util.io.TiffFiles.dataEnd(landCover);
        Files.write(landCover.toPath(), java.util.Arrays.copyOf(bytes, end - 8));
        try {
            final Product target = addLandCover();
            read(target.getBandAt(target.getNumBands() - 1));
            fail("an exception is expected");
        } catch (Exception e) {
            assertTrue(e.getMessage(), e.getMessage().contains("incomplete"));
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testMaskParameterErrors() {
        assertFails("Select land cover classes", "Land-Cover-Mask", params(), source);
        assertFails("not found", "Land-Cover-Mask",
                params("landCoverBand", "nope", "validLandCoverClasses", new int[]{1}), source);
        assertFails("Could not parse", "Land-Cover-Mask", params("validPixelExpression", "nope > 1"), source);
    }

    @Test
    @STTM("SNAP-4411")
    public void testAddLandCoverParameterErrors() throws Exception {
        assertFails("nope", "AddLandCover", params("landCoverNames", new String[]{"nope"}), source);
        assertFails("nonsense", "AddLandCover",
                params("externalFiles", new File[]{landCover}, "resamplingMethod", "nonsense"), source);
        assertFails("not found", "AddLandCover", params("externalFiles", new File[]{new File("missing.tif")}), source);
        assertFails("No land cover", "AddLandCover", params("landCoverNames", new String[0]), source);
        assertFails("not set", "AddLandCover", params("externalFiles", new File[]{landCover, null}), source);

        final Product noGeoCoding = new Product("p", "t", 4, 4);
        noGeoCoding.addBand("b", ProductData.TYPE_INT8);
        assertFails("no geocoding", "AddLandCover", params("externalFiles", new File[]{landCover}), noGeoCoding);
    }

    /** a land cover that reads 7, but fails west of 10.02 E (the two western columns of the source product) */
    private static final class FailingLandCover extends AbstractLandCoverModelDescriptor {
        final AtomicInteger reads = new AtomicInteger();

        FailingLandCover(final String name) {
            this.name = name;
            this.isInstalled = true;
        }

        @Override
        public LandCoverModel createLandCoverModel(final Resampling resampling) {
            final LandCoverModelDescriptor descriptor = this;
            return new FileLandCoverModel(this, new File[0], resampling) {
                @Override
                public double getLandCover(final GeoPos geoPos) throws Exception {
                    reads.incrementAndGet();
                    if (geoPos.lon < 10.02) {
                        throw new IOException("disk gone");
                    }
                    return 7;
                }

                @Override
                public LandCoverModelDescriptor getDescriptor() {
                    return descriptor;
                }
            };
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testUnreadableLandCoverIsAnErrorNotNoData() throws Exception {
        final FailingLandCover failing = new FailingLandCover("Failing test land cover");
        LandCoverModelRegistry.getInstance().addDescriptor(failing);
        final List<LogRecord> severe = new ArrayList<>();
        final Handler handler = new Handler() {
            @Override
            public void publish(final LogRecord record) {
                if (record.getLevel() == Level.SEVERE) {
                    severe.add(record);
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        SystemUtils.LOG.addHandler(handler);
        try {
            final Product target = GPF.createProduct("AddLandCover",
                    params("landCoverNames", new String[]{failing.getName()}), source);
            final Band band = target.getBandAt(target.getNumBands() - 1);
            assertEquals(failing.getName(), band.getDescription());
            String message = null;
            try {
                read(band);
            } catch (Exception e) {
                message = String.valueOf(e.getMessage());
            }
            assertNotNull("an exception is expected, not no-data", message);
            assertTrue("tells the reason: " + message, message.contains("disk gone"));

            // the next tile fails with the same error, without reading or logging again
            final int reads = failing.reads.get();
            try {
                band.readPixels(0, 3, 4, 1, new double[4], ProgressMonitor.NULL);
                fail("the operator has failed");
            } catch (Exception e) {
                assertTrue(e.getMessage(), e.getMessage().contains("disk gone"));
            }
            assertEquals("no more reads after the failure", reads, failing.reads.get());
            assertEquals("logged once: " + severe, 1, severe.stream()
                    .filter(r -> r.getMessage() != null && r.getMessage().contains("disk gone")).count());
            target.dispose();
        } finally {
            SystemUtils.LOG.removeHandler(handler);
            LandCoverModelRegistry.getInstance().removeDescriptor(failing);
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testNamedLandCoverIsKeptWithExternalFiles() throws Exception {
        // a model named with external files is added too, even the operator's default one
        final FailingLandCover named = new FailingLandCover(AddLandCoverOp.DEFAULT_LAND_COVER + " test");
        LandCoverModelRegistry.getInstance().addDescriptor(named);
        try {
            final Product target = GPF.createProduct("AddLandCover", params(
                    "landCoverNames", new String[]{named.getName()}, "externalFiles", new File[]{landCover}), source);
            assertEquals(3, target.getNumBands());
            assertNotNull(target.getBand("land_cover_lc.tif"));
            target.dispose();
        } finally {
            LandCoverModelRegistry.getInstance().removeDescriptor(named);
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testStaticAddLandCover() throws Exception {
        for (int i = 0; i < 2; i++) {
            AddLandCoverOp.AddLandCover(source, new AddLandCoverOp.LandCoverParameters("lc", landCover, null));
        }
        assertArrayEquals(new double[]{10, 20, 30, 255}, read(source.getBand("land_cover_lc")), 0.0);
        assertArrayEquals(new double[]{10, 20, 30, 255}, read(source.getBand("land_cover_lc_2")), 0.0);
        source.dispose();
        assertTrue("the file is closed", landCover.delete());
    }

    @Test
    @STTM("SNAP-4411")
    public void testCancelledReadOfAStaticLandCoverIsACancellation() throws Exception {
        for (RuntimeException cancellation : new RuntimeException[]{
                new java.util.concurrent.CancellationException("stop"), new OperatorCancelException("stop")}) {
            try (TestLandCover landCover = new TestLandCover("Static test land cover", null, pos -> {
                throw cancellation;
            })) {
                final Product product = LandCoverTestFiles.createProduct(4, 50, 10);
                AddLandCoverOp.AddLandCover(product, new AddLandCoverOp.LandCoverParameters(landCover.getName(), null));
                assertSame(cancellation, readFails(product.getBandAt(product.getNumBands() - 1), 0));
                product.dispose();
            }
        }
    }

    /** a registered land cover whose values come from the test; it counts its models and reads */
    private static final class TestLandCover extends AbstractLandCoverModelDescriptor implements AutoCloseable {
        interface Reader {
            double read(GeoPos pos) throws Exception;
        }

        final AtomicInteger reads = new AtomicInteger();
        final AtomicInteger models = new AtomicInteger();
        final AtomicInteger prepared = new AtomicInteger();
        volatile Runnable onPrepare = () -> { };
        private final Reader reader;
        private final IOException modelError;

        TestLandCover(final String name, final IOException modelError, final Reader reader) {
            this.name = name;
            this.isInstalled = true;
            this.modelError = modelError;
            this.reader = reader;
            LandCoverModelRegistry.getInstance().addDescriptor(this);
        }

        @Override
        public LandCoverModel createLandCoverModel(final Resampling resampling) throws IOException {
            models.incrementAndGet();
            if (modelError != null) {
                throw modelError;
            }
            return new FileLandCoverModel(this, new File[0], resampling) {
                @Override
                public void prepare() {
                    prepared.incrementAndGet();
                    onPrepare.run();
                }

                @Override
                public double getLandCover(final GeoPos geoPos) throws Exception {
                    reads.incrementAndGet();
                    return reader.read(geoPos);
                }
            };
        }

        @Override
        public void close() {
            LandCoverModelRegistry.getInstance().removeDescriptor(this);
        }
    }

    /** counts the SEVERE log records with a text */
    private static final class SevereLog extends Handler implements AutoCloseable {
        private final String text;
        final AtomicInteger count = new AtomicInteger();

        SevereLog(final String text) {
            this.text = text;
            SystemUtils.LOG.addHandler(this);
        }

        @Override
        public void publish(final LogRecord record) {
            if (record.getLevel() == Level.SEVERE && record.getMessage() != null && record.getMessage().contains(text)) {
                count.incrementAndGet();
            }
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
            SystemUtils.LOG.removeHandler(this);
        }
    }

    private static Throwable readFails(final Band band, final int y) {
        try {
            band.readPixels(0, y, 4, 1, new double[4], ProgressMonitor.NULL);
        } catch (Exception e) {
            return e;
        }
        fail("an exception is expected");
        return null;
    }

    private Product addLandCover(final LandCoverModelDescriptor descriptor) {
        return GPF.createProduct("AddLandCover", params("landCoverNames", new String[]{descriptor.getName()}), source);
    }

    @Test
    @STTM("SNAP-4411")
    public void testLandCoversAreDownloadedInDoExecuteNotInitialize() throws Exception {
        // only doExecute gets a progress monitor that can be cancelled; Graph Builder calls initialize to validate
        try (TestLandCover landCover = new TestLandCover("Prepared test land cover", null, pos -> 7)) {
            final AddLandCoverOp op = createOp(landCover);
            final Product target = op.getTargetProduct();
            assertEquals(0, landCover.prepared.get());
            op.execute(ProgressMonitor.NULL);
            assertEquals(1, landCover.prepared.get());
            assertEquals(0, landCover.reads.get());
            assertArrayEquals(new double[]{7, 7, 7, 7}, read(target.getBandAt(target.getNumBands() - 1)), 0.0);
            target.dispose();
        }
    }

    private AddLandCoverOp createOp(final LandCoverModelDescriptor descriptor) {
        final AddLandCoverOp op = new AddLandCoverOp();
        op.setParameterDefaultValues();
        op.setSourceProduct(source);
        op.setParameter("landCoverNames", new String[]{descriptor.getName()});
        return op;
    }

    @Test
    @STTM("SNAP-4411")
    public void testCancelledDownloadStaysCancelled() throws Exception {
        assertStaysCancelled(true);
    }

    @Test
    @STTM("SNAP-4411")
    public void testCancelNotNoticedByTheLastDownload() throws Exception {
        assertStaysCancelled(false);
    }

    private void assertStaysCancelled(final boolean noticedByDownload) throws Exception {
        try (TestLandCover landCover = new TestLandCover("Cancelled download", null, pos -> 7);
             SevereLog log = new SevereLog("cancelled")) {
            final AddLandCoverOp op = createOp(landCover);
            final Product target = op.getTargetProduct();
            final ProgressMonitor pm = new com.bc.ceres.core.NullProgressMonitor() {
                private volatile boolean canceled = false;

                @Override
                public boolean isCanceled() {
                    return canceled;
                }

                @Override
                public void setCanceled(boolean canceled) {
                    this.canceled = canceled;
                }
            };
            landCover.onPrepare = () -> {
                // the user cancels during the download, which checks the current monitor
                pm.setCanceled(true);
                if (noticedByDownload) {
                    ProgressMonitorContext.checkCanceled();
                }
            };
            try {
                op.execute(pm);
                fail("OperatorCancelException expected");
            } catch (OperatorCancelException e) {
                // expected
            }
            assertFalse("the context is restored", ProgressMonitorContext.isCancellationRequested());

            // SNAP Desktop drops that exception and writes the product, with another monitor
            for (int i = 0; i < 2; i++) {
                try {
                    op.execute(ProgressMonitor.NULL);
                    fail("OperatorCancelException expected");
                } catch (OperatorCancelException e) {
                    // expected
                }
            }
            assertTrue(readFails(target.getBandAt(1), 0) instanceof OperatorCancelException);
            assertEquals("the download is not started again", 1, landCover.prepared.get());
            assertEquals("not logged as an error", 0, log.count.get());
            op.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testDamagedExternalFileFailsBeforeTheFirstTile() throws Exception {
        final AddLandCoverOp op = new AddLandCoverOp();
        op.setParameterDefaultValues();
        op.setSourceProduct(source);
        op.setParameter("externalFiles", new File[]{landCover});
        op.getTargetProduct();
        Files.write(landCover.toPath(), new byte[]{1, 2, 3});   // after initialize
        try {
            op.doExecute(ProgressMonitor.NULL);
            fail("OperatorException expected");
        } catch (OperatorException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("lc.tif"));
        }
        op.dispose();
    }

    @Test
    @STTM("SNAP-4411")
    public void testFailedSetupIsNotRepeatedForEveryTile() throws Exception {
        try (TestLandCover landCover = new TestLandCover("Broken test land cover", new IOException("server gone"), pos -> 7);
             SevereLog log = new SevereLog("server gone")) {
            final AddLandCoverOp op = new AddLandCoverOp();
            op.setParameterDefaultValues();
            op.setSourceProduct(source);
            op.setParameter("landCoverNames", new String[]{landCover.getName()});
            final Band band = op.getTargetProduct().getBandAt(1);
            for (int y = 0; y < 4; y++) {
                final Throwable e = readFails(band, y);
                assertTrue(e.getMessage(), e.getMessage().contains("server gone"));
            }
            assertEquals("set up once", 1, landCover.models.get());
            assertEquals("logged once", 1, log.count.get());
            op.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testNaNIsNoData() throws Exception {
        try (TestLandCover landCover = new TestLandCover("NaN test land cover", null,
                pos -> pos.lon < 10.02 ? Double.NaN : 7)) {
            final Product target = addLandCover(landCover);
            final Band band = target.getBandAt(target.getNumBands() - 1);
            assertArrayEquals(new double[]{-9999, -9999, 7, 7}, read(band), 0.0);
            assertFalse(band.isPixelValid(0, 0));
            target.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testCancellationIsNotAFailure() throws Exception {
        final boolean[] cancelled = {true};
        try (TestLandCover landCover = new TestLandCover("Cancelled test land cover", null, pos -> {
            if (cancelled[0]) {
                throw new OperatorCancelException("stop it");
            }
            return 7;
        }); SevereLog log = new SevereLog("stop it")) {
            final Product target = addLandCover(landCover);
            final String bandName = target.getBandAt(target.getNumBands() - 1).getName();
            final Product masked = GPF.createProduct("Land-Cover-Mask",
                    params("landCoverBand", bandName, "validLandCoverClasses", new int[]{7}), target);
            for (Band band : new Band[]{target.getBand(bandName), masked.getBand("data_masked")}) {
                final Throwable e = readFails(band, 0);
                assertTrue("still a cancellation: " + e, e instanceof OperatorCancelException);
            }
            assertEquals("not logged as an error", 0, log.count.get());
            cancelled[0] = false;
            assertArrayEquals("not remembered as a failure", new double[]{7, 7, 7, 7}, read(target.getBand(bandName)), 0.0);
            masked.dispose();
            target.dispose();
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testMaskDoesNotLogTheFailureOfItsSourceForEveryTile() throws Exception {
        try (TestLandCover landCover = new TestLandCover("Unreadable test land cover", null, pos -> {
            throw new IOException("disk gone");
        }); SevereLog log = new SevereLog("disk gone")) {
            final Product target = addLandCover(landCover);
            final Product masked = GPF.createProduct("Land-Cover-Mask", params("landCoverBand",
                    target.getBandAt(target.getNumBands() - 1).getName(), "validLandCoverClasses", new int[]{7}), target);
            for (int y = 0; y < 4; y++) {
                final Throwable e = readFails(masked.getBand("data_masked"), y);
                assertTrue(e.getMessage(), e.getMessage().contains("disk gone"));
            }
            assertEquals("logged once, by AddLandCover", 1, log.count.get());
            masked.dispose();
            target.dispose();
        }
    }
}
