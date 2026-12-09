package org.esa.snap.engine_utilities.util;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;

import static org.junit.Assert.*;

public class ProductFunctionsTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void testProcessingStatistics() {
        assertEquals("Processing completed in 10 seconds", ProductFunctions.getProcessingStatistics(10L));
        // brackets were unbalanced: "... 10 seconds (5 MB/s 3 MPixel/s)" with a missing or extra bracket
        assertEquals("Processing completed in 10 seconds (5 MB/s, 3 MPixel/s)",
                     ProductFunctions.getProcessingStatistics(10L, 50L * 1024 * 1024, 30_000_000L));
        assertEquals("Processing completed in 10 seconds (100 B/s)",
                     ProductFunctions.getProcessingStatistics(10L, 1000L, null));
        assertEquals("Processing completed in 10 seconds (500 Pixels/s)",
                     ProductFunctions.getProcessingStatistics(10L, null, 5000L));
        assertEquals("Processing completed in 0 seconds", ProductFunctions.getProcessingStatistics(null, 10L, 10L));
    }

    @Test
    public void testScanForValidProductsRecurses() throws Exception {
        final File root = tmp.newFolder("scan");
        final File sub = new File(root, "sub");
        assertTrue(sub.mkdirs());
        Files.write(new File(root, "a.dim").toPath(), new byte[0]);
        Files.write(new File(sub, "b.dim").toPath(), new byte[0]);
        Files.write(new File(sub, "LC8_info.txt").toPath(), new byte[0]);
        final ArrayList<String> found = new ArrayList<>();
        ProductFunctions.scanForValidProducts(root, found);
        assertTrue(found.toString(), found.contains(new File(sub, "b.dim").getAbsolutePath()));   // was missed
        assertTrue(found.contains(new File(root, "a.dim").getAbsolutePath()));
        assertTrue("LC8 prefix", ProductFunctions.isValidProduct(new File(sub, "LC8_info.txt")));
    }
}
