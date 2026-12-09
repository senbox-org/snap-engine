package org.esa.snap.engine_utilities.commons;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

public class VirtualZipPathTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private Path createZip() throws IOException {
        final Path zip = tmp.getRoot().toPath().resolve("p.zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            out.putNextEntry(new ZipEntry("PROD/"));
            out.closeEntry();
            out.putNextEntry(new ZipEntry("PROD/meta.xml"));
            out.write("<m/>".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            out.putNextEntry(new ZipEntry("PROD/data/img.bin"));
            out.write(new byte[100_000]);
            out.closeEntry();
        }
        return zip;
    }

    @Test
    public void testGetFileOnDirectoryEntryCopiesTheSubtree() throws Exception {
        final VirtualZipPath dir = new VirtualZipPath(createZip(), true);
        try {
            final File prod = dir.getFile("PROD");
            assertTrue(prod.isDirectory());
            assertTrue(new File(prod, "meta.xml").isFile());
            assertEquals(100_000, new File(prod, "data/img.bin").length());
        } finally {
            dir.close();
        }
    }

    @Test
    public void testGetFileWithoutLocalCopyGivesAClearError() throws Exception {
        final VirtualZipPath dir = new VirtualZipPath(createZip(), false);
        try {
            dir.getFile("PROD/meta.xml");
            fail("an entry inside a zip is not a java.io.File");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("not copied to the local disk"));
        } finally {
            dir.close();
        }
    }

    @Test
    public void testLeadingSlashStaysInsideTheTempFolder() throws Exception {
        final VirtualZipPath dir = new VirtualZipPath(createZip(), true);
        try {
            final File meta = dir.getFile("/PROD/meta.xml");
            assertTrue(meta.toPath().startsWith(dir.getTempDir().toPath()));
        } finally {
            dir.close();
        }
    }

    @Test
    public void testConcurrentGetFileOfTheSameEntry() throws Exception {
        final VirtualZipPath dir = new VirtualZipPath(createZip(), true);
        final ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            final List<Future<Long>> sizes = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                sizes.add(pool.submit(() -> dir.getFile("PROD/data/img.bin").length()));
            }
            for (Future<Long> f : sizes) {
                assertEquals(100_000L, (long) f.get());
            }
        } finally {
            pool.shutdownNow();
            dir.close();
        }
    }

    @Test
    public void testStripLeadingSeparators() {
        assertEquals("a/b", AbstractVirtualPath.stripLeadingSeparators("//a/b"));
        assertEquals("a", AbstractVirtualPath.stripLeadingSeparators("a"));
        assertEquals("", AbstractVirtualPath.stripLeadingSeparators("/"));
    }

    @Test
    public void testUseAfterCloseLeavesNoTemporaryFolder() throws Exception {
        final VirtualZipPath dir = new VirtualZipPath(createZip(), true);
        final File copy = dir.getFile("PROD/meta.xml");
        final File tempDir = dir.getTempDir();
        assertTrue(copy.isFile());
        dir.close();
        assertFalse(tempDir.exists());
        try {
            dir.getFile("PROD/meta.xml");
            fail("used to copy the entry into a new temporary folder that was never deleted");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("closed"));
        }
        assertNull(dir.getTempDir());
    }

    @Test
    public void testCopiesAreLimited() throws Exception {
        final Path zip = createZip();   // meta.xml 4 bytes, img.bin 100,000 bytes
        final String previous = System.getProperty(org.esa.snap.engine_utilities.util.ExtractionLimits.MAX_BYTES_PROPERTY);
        System.setProperty(org.esa.snap.engine_utilities.util.ExtractionLimits.MAX_BYTES_PROPERTY, "50000");
        final VirtualZipPath dir = new VirtualZipPath(zip, true);
        try {
            for (int i = 0; i < 20; i++) {
                // a budget per request: a long-lived instance never runs out (20 x 4 bytes, each request well within)
                assertTrue(dir.getFile("PROD/meta.xml").isFile());
            }
            try {
                dir.getFile("PROD");   // the directory copy takes the whole subtree
                fail("100,000 bytes with a 50,000 byte limit");
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().contains(org.esa.snap.engine_utilities.util.ExtractionLimits.MAX_BYTES_PROPERTY));
            }
            assertFalse("no partial file under the final name", new File(dir.getTempDir(), "PROD/data/img.bin").exists());
            try (java.util.stream.Stream<Path> files = Files.walk(dir.getTempDir().toPath())) {
                assertFalse("no temporary .part file left", files.anyMatch(p -> p.toString().endsWith(".part")));
            }
            assertTrue("still usable after a refused request", dir.getFile("PROD/meta.xml").isFile());
        } finally {
            if (previous == null) {
                System.clearProperty(org.esa.snap.engine_utilities.util.ExtractionLimits.MAX_BYTES_PROPERTY);
            } else {
                System.setProperty(org.esa.snap.engine_utilities.util.ExtractionLimits.MAX_BYTES_PROPERTY, previous);
            }
            dir.close();
        }
    }

    @Test
    public void testDotDotEntryNameIsRejected() throws Exception {
        final VirtualZipPath dir = new VirtualZipPath(createZip(), true);
        try {
            dir.getFile("PROD/../../outside.txt");
            fail();
        } catch (IOException expected) {
            // ok: either not found in the zip or rejected as escaping the temporary folder
        } finally {
            dir.close();
        }
    }
}
