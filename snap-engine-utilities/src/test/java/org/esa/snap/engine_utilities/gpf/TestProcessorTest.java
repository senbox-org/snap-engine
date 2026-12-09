package org.esa.snap.engine_utilities.gpf;

import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.core.gpf.annotations.SourceProduct;
import org.esa.snap.core.gpf.annotations.TargetProduct;
import org.esa.snap.core.util.ProductUtils;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.Assert.*;

/**
 * The test harness itself: every product in a folder tree is processed, an unknown format processes nothing, subsets
 * have the requested size, a source without data is detected, and RecursiveProcessor disposes what it reads.
 * (Closing a reader after a failed read and disposing the operator are not observable from here.)
 */
public class TestProcessorTest {

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    static final List<String> PROCESSED = Collections.synchronizedList(new ArrayList<>());

    @OperatorMetadata(alias = "TestProcessorTestPass", internal = true)
    public static class PassOp extends Operator {
        @SourceProduct
        Product sourceProduct;
        @TargetProduct
        Product target;

        @Override
        public void initialize() {
            target = new Product("t", sourceProduct.getProductType(), sourceProduct.getSceneRasterWidth(), sourceProduct.getSceneRasterHeight());
            ProductUtils.copyProductNodes(sourceProduct, target);
            for (Band b : sourceProduct.getBands()) {
                ProductUtils.copyBand(b.getName(), sourceProduct, target, true);
            }
            PROCESSED.add(sourceProduct.getFileLocation().getName() + ' ' + sourceProduct.getSceneRasterWidth() + 'x'
                    + sourceProduct.getSceneRasterHeight());
        }

        public static class Spi extends OperatorSpi {
            public Spi() {
                super(PassOp.class);
            }
        }
    }

    @Before
    public void clear() {
        PROCESSED.clear();
    }

    private static Product createProduct(final String name, final int w, final int h, final float value) {
        final Product p = new Product(name, "TEST_TYPE", w, h);
        p.setStartTime(ProductData.UTC.create(new java.util.Date(0), 0));
        p.setEndTime(ProductData.UTC.create(new java.util.Date(1000), 0));
        final Band b = p.addBand("b", ProductData.TYPE_FLOAT32);
        final float[] data = new float[w * h];
        Arrays.fill(data, value);
        b.setRasterData(ProductData.createInstance(data));
        b.setUnit("intensity");
        return p;
    }

    private static void write(final Product p, final File file) throws IOException {
        ProductIO.writeProduct(p, file, "BEAM-DIMAP", false);
        p.dispose();
    }

    @Test
    public void testEveryProductInTheTreeIsProcessedWithItsOwnReader() throws Exception {
        final File root = tmp.newFolder("data");
        final File sub = new File(root, "sub");
        assertTrue(sub.mkdirs());
        write(createProduct("a", 30, 20, 1f), new File(root, "a.dim"));
        write(createProduct("b", 300, 250, 2f), new File(sub, "b.dim"));
        write(createProduct("c", 8, 8, Float.NaN), new File(root, "c.dim"));   // all no-data: band data not verified
        Files.write(new File(root, "notes.txt").toPath(), "x".getBytes(StandardCharsets.UTF_8));

        final TestProcessor processor = new TestProcessor(100, 100, 100, 100, 0, true, true);
        processor.testProcessAllInPath(new PassOp.Spi(), new File[]{root}, null, null);

        final Set<String> processed = new TreeSet<>(PROCESSED);
        // a: smaller than the subset, used whole; b: the 100x100 subset at (100,100); c: processed although empty
        assertEquals(new TreeSet<>(Arrays.asList("a.dim 30x20", "b.dim 100x100", "c.dim 8x8")), processed);
    }

    @Test
    public void testFormatRestrictsTheProducts() throws Exception {
        final File root = tmp.newFolder("fmt");
        write(createProduct("a", 10, 10, 1f), new File(root, "a.dim"));
        new TestProcessor(0, 0, 5, 5, 0, true, true)
                .testProcessAllInPath(new PassOp.Spi(), new File[]{root}, "BEAM-DIMAP", null, null);
        assertEquals(Collections.singletonList("a.dim 5x5"), PROCESSED);

        PROCESSED.clear();
        new TestProcessor(0, 0, 5, 5, 0, true, true)
                .testProcessAllInPath(new PassOp.Spi(), new File[]{root}, "NO-SUCH-FORMAT", null, null);
        assertTrue(PROCESSED.isEmpty());
    }

    @Test
    public void testMaxIterationAndDisabledProcessing() throws Exception {
        final File root = tmp.newFolder("max");
        write(createProduct("a", 10, 10, 1f), new File(root, "a.dim"));
        write(createProduct("b", 10, 10, 1f), new File(root, "b.dim"));
        new TestProcessor(0, 0, 5, 5, 1, true, true).testProcessAllInPath(new PassOp.Spi(), new File[]{root}, null, null);
        assertEquals(1, PROCESSED.size());

        PROCESSED.clear();
        new TestProcessor(0, 0, 5, 5, 0, true, false).testProcessAllInPath(new PassOp.Spi(), new File[]{root}, null, null);
        assertTrue(PROCESSED.isEmpty());
    }

    @Test
    public void testCreateSubsetProduct() throws Exception {
        final TestProcessor processor = new TestProcessor(100, 100, 100, 100, 1, false, false);
        final Product big = createProduct("big", 300, 250, 1f);
        try (Product subset = processor.createSubsetProduct(big)) {
            assertEquals(100, subset.getSceneRasterWidth());
            assertEquals(100, subset.getSceneRasterHeight());
        }
        final Product small = createProduct("small", 30, 20, 1f);
        try (Product subset = processor.createSubsetProduct(small)) {
            assertEquals(30, subset.getSceneRasterWidth());
            assertEquals(20, subset.getSceneRasterHeight());
        }
        // the subset is moved back inside the image when it would run over the edge
        final Product edge = createProduct("edge", 150, 150, 1f);
        try (Product subset = processor.createSubsetProduct(edge)) {
            assertEquals(100, subset.getSceneRasterWidth());
            assertEquals(100, subset.getSceneRasterHeight());
        }
    }

    @Test
    public void testHasData() throws Exception {
        assertTrue(TestProcessor.hasData(createProduct("d", 4, 4, 3f)));
        assertTrue("zero is data", TestProcessor.hasData(createProduct("z", 4, 4, 0f)));
        assertFalse(TestProcessor.hasData(createProduct("n", 4, 4, Float.NaN)));

        final Product noData = createProduct("nd", 4, 4, -1f);
        noData.getBand("b").setNoDataValue(-1);
        noData.getBand("b").setNoDataValueUsed(true);
        assertFalse(TestProcessor.hasData(noData));
    }

    @Test
    public void testRecursiveProcessorDisposesEveryProduct() throws Exception {
        final File root = tmp.newFolder("rec");
        final File sub = new File(root, "sub");
        assertTrue(sub.mkdirs());
        write(createProduct("a", 10, 10, 1f), new File(root, "a.dim"));
        write(createProduct("b", 10, 10, 1f), new File(sub, "b.dim"));

        final List<Product> seen = new ArrayList<>();
        final RecursiveProcessor processor = new RecursiveProcessor() {
            @Override
            protected void process(final Product sourceProduct) {
                assertNotNull(sourceProduct.getProductReader());
                seen.add(sourceProduct);
            }
        };
        assertEquals(2, processor.recurseProcessFolder(root, 0, 0, null, null));
        assertEquals(2, seen.size());
        for (Product p : seen) {
            assertNull("disposed after processing", p.getProductReader());
        }
        // product type exemptions are not processed and not counted
        seen.clear();
        assertEquals(0, processor.recurseProcessFolder(root, 0, 0, new String[]{"TEST"}, null));
        assertTrue(seen.isEmpty());
    }
}
