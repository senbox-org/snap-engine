package org.esa.snap.engine_utilities.util;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

public class ZipUtilsTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    static Path createZip(final Path zip, final String... nameContentPairs) throws IOException {
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            for (int i = 0; i < nameContentPairs.length; i += 2) {
                out.putNextEntry(new ZipEntry(nameContentPairs[i]));
                if (nameContentPairs[i + 1] != null) {
                    out.write(nameContentPairs[i + 1].getBytes(StandardCharsets.UTF_8));
                }
                out.closeEntry();
            }
        }
        return zip;
    }

    @Test
    public void testZipSlipEntryIsRejected() throws Exception {
        final Path root = tmp.newFolder("root").toPath();
        final Path dest = root.resolve("dest");
        final Path zip = createZip(root.resolve("evil.zip"), "ok.txt", "fine", "../evil.txt", "pwned");
        try {
            ZipUtils.unzip(zip, dest, true);
            fail("a ../ entry must be rejected");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("escapes"));
        }
        assertFalse(Files.exists(root.resolve("evil.txt")));
    }

    @Test
    public void testZipSlipRejectedAlsoWhenFlattening() throws Exception {
        final Path root = tmp.newFolder("root").toPath();
        final Path zip = createZip(root.resolve("evil.zip"), "a/../../evil.txt", "pwned");
        try {
            ZipUtils.unzip(zip, root.resolve("dest"), false);
            fail("a ../ entry must be rejected");
        } catch (IOException expected) {
            // ok
        }
        assertFalse(Files.exists(root.resolve("evil.txt")));
    }

    @Test
    public void testUnzipWithoutDirectoryEntries() throws Exception {
        final Path root = tmp.newFolder("root").toPath();
        final Path zip = createZip(root.resolve("p.zip"), "PROD/meta/manifest.xml", "<m/>", "PROD/data.bin", "1234");
        final Path dest = root.resolve("dest");
        ZipUtils.unzip(zip, dest, true);
        assertEquals("<m/>", new String(Files.readAllBytes(dest.resolve("PROD/meta/manifest.xml")), StandardCharsets.UTF_8));
        assertEquals("1234", new String(Files.readAllBytes(dest.resolve("PROD/data.bin")), StandardCharsets.UTF_8));
        // no temporary files left behind
        try (java.util.stream.Stream<Path> s = Files.walk(dest)) {
            assertEquals(0, s.filter(p -> p.toString().endsWith(".part")).count());
        }
    }

    @Test
    public void testTruncatedExistingFileIsRepaired() throws Exception {
        final Path root = tmp.newFolder("root").toPath();
        final Path zip = createZip(root.resolve("p.zip"), "a.txt", "complete content");
        final Path dest = root.resolve("dest");
        Files.createDirectories(dest);
        Files.write(dest.resolve("a.txt"), "compl".getBytes(StandardCharsets.UTF_8)); // left by a crashed run
        ZipUtils.unzip(zip, dest, true);
        assertEquals("complete content", new String(Files.readAllBytes(dest.resolve("a.txt")), StandardCharsets.UTF_8));
    }

    @Test
    public void testFlattenCollisionIsAnError() throws Exception {
        final Path root = tmp.newFolder("root").toPath();
        final Path zip = createZip(root.resolve("p.zip"), "x/a.txt", "one", "y/a.txt", "two");
        try {
            ZipUtils.unzip(zip, root.resolve("dest"), false);
            fail("two entries flattening to a.txt must be an error");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("same file"));
        }
    }

    @Test
    public void testFlatten() throws Exception {
        final Path root = tmp.newFolder("root").toPath();
        final Path zip = createZip(root.resolve("p.zip"), "x/", null, "x/a.txt", "one", "y/b.txt", "two");
        final Path dest = root.resolve("dest");
        ZipUtils.unzip(zip, dest, false);
        assertTrue(Files.exists(dest.resolve("a.txt")));
        assertTrue(Files.exists(dest.resolve("b.txt")));
        assertFalse(Files.exists(dest.resolve("x")));
    }

    @Test
    public void testExtractionLimits() throws Exception {
        final Path root = tmp.newFolder("root").toPath();
        final Path zip = createZip(root.resolve("p.zip"), "a.txt", "0123456789", "b.txt", "0123456789");
        try {
            ZipUtils.unzip(zip, root.resolve("d1"), true, new ExtractionLimits(15, 100));
            fail("byte limit exceeded");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(ExtractionLimits.MAX_BYTES_PROPERTY));
        }
        try {
            ZipUtils.unzip(zip, root.resolve("d2"), true, new ExtractionLimits(1000, 1));
            fail("entry limit exceeded");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(ExtractionLimits.MAX_ENTRIES_PROPERTY));
        }
    }

    @Test
    public void testIsValid() throws Exception {
        final Path root = tmp.newFolder("root").toPath();
        final Path zip = createZip(root.resolve("p.zip"), "a.txt", "content");
        assertTrue(ZipUtils.isValid(zip.toFile()));

        final byte[] bytes = Files.readAllBytes(zip);
        final Path truncated = root.resolve("t.zip");
        Files.write(truncated, java.util.Arrays.copyOf(bytes, bytes.length / 2));
        assertFalse(ZipUtils.isValid(truncated.toFile()));

        final Path empty = createZip(root.resolve("e.zip"));
        assertFalse(ZipUtils.isValid(empty.toFile()));
    }

    @Test
    public void testFindInZipReleasesTheFile() throws Exception {
        final Path root = tmp.newFolder("root").toPath();
        final Path zip = createZip(root.resolve("S1A_X.zip"), "S1A_X.SAFE/manifest.safe", "m", "S1A_X.SAFE/annotation/s1a.xml", "a");
        assertNotNull(ZipUtils.findInZip(zip.toFile(), "s1", "manifest.safe", ""));
        assertNull(ZipUtils.findInZip(zip.toFile(), "s1", "nothere.xml", ""));
        assertEquals("S1A_X.SAFE/", ZipUtils.getRootFolder(zip.toFile(), "MANIFEST.SAFE"));
        // on Windows an unclosed ZipFile keeps the file locked
        Files.delete(zip);
        assertFalse(Files.exists(zip));
    }

    @Test
    public void testZipFileRoundTrip() throws Exception {
        final File src = tmp.newFile("in.txt");
        Files.write(src.toPath(), "hello".getBytes(StandardCharsets.UTF_8));
        final File zip = new File(tmp.getRoot(), "out.zip");
        ZipUtils.zipFile(src, zip);
        final Path dest = tmp.newFolder("rt").toPath();
        ZipUtils.unzip(zip.toPath(), dest, true);
        assertEquals("hello", new String(Files.readAllBytes(dest.resolve("in.txt")), StandardCharsets.UTF_8));
    }

    @Test
    public void testResolveWithin() throws Exception {
        final Path base = tmp.newFolder("base").toPath();
        assertEquals(base.toAbsolutePath().normalize().resolve("a/b"), PathUtils.resolveWithin(base, "a/./b"));
        assertEquals(base.toAbsolutePath().normalize().resolve("b"), PathUtils.resolveWithin(base, "a/../b"));
        assertEquals(base.toAbsolutePath().normalize().resolve("a/b"), PathUtils.resolveWithin(base, "a\\b"));
        final boolean windows = java.io.File.separatorChar == '\\';
        // "\\\\srv\\share" (UNC) and "\\x" (leading backslash) are absolute; on Windows "a/b:c.txt" and "a<b" are
        // not valid names (InvalidPathException, an unchecked exception, used to escape)
        final String[] bad = windows
                ? new String[]{"../x", "/abs", "C:\\x", "c:/x", "a/../../x", "..\\x", "", "\\\\srv\\share\\x", "\\x",
                               "a/b:c.txt", "a<b"}
                : new String[]{"../x", "/abs", "C:\\x", "c:/x", "a/../../x", "..\\x", "", "\\\\srv\\share\\x", "\\x"};
        for (String name : bad) {
            try {
                PathUtils.resolveWithin(base, name);
                fail("must reject '" + name + "'");
            } catch (IOException expected) {
                // ok
            }
        }
    }

    @Test
    public void testFileNameWithoutExtension() throws Exception {
        final Path dir = tmp.newFolder("names").toPath();
        assertEquals("README", PathUtils.getFileNameWithoutExtension(Files.createFile(dir.resolve("README"))));
        assertEquals("a.b", PathUtils.getFileNameWithoutExtension(Files.createFile(dir.resolve("a.b.c"))));
        assertEquals(".hidden", PathUtils.getFileNameWithoutExtension(Files.createFile(dir.resolve(".hidden"))));
    }
}
