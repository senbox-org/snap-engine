package org.esa.snap.engine_utilities.util;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;

public class FileIOUtilsTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void testReplaceTextIsLiteral() throws Exception {
        final File in = tmp.newFile("in.txt");
        Files.write(in.toPath(), "path=C:\\data\\$HOME (a.b)\nother".getBytes(StandardCharsets.UTF_8));
        final File out = new File(tmp.getRoot(), "out.txt");
        // "." and "$" used to be regex / group syntax
        FileIOUtils.replaceText(in, out, "(a.b)", "$1");
        assertEquals("path=C:\\data\\$HOME $1\nother\n", new String(Files.readAllBytes(out.toPath()), StandardCharsets.UTF_8));

        final File empty = tmp.newFile("empty.txt");
        final File out2 = new File(tmp.getRoot(), "out2.txt");
        FileIOUtils.replaceText(empty, out2, "a", "b");
        assertTrue("the output is written also for an empty input", out2.isFile());
    }

    @Test
    public void testMoveAndCopyFolder() throws Exception {
        final Path src = tmp.newFolder("product").toPath();
        Files.createDirectories(src.resolve("data"));
        Files.write(src.resolve("data/img.bin"), new byte[]{1, 2, 3});
        Files.write(src.resolve("meta.xml"), "<m/>".getBytes(StandardCharsets.UTF_8));

        final Path copyTarget = tmp.newFolder("copies").toPath();
        final Path copied = FileIOUtils.copyFolderNew(src, copyTarget);
        assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(copied.resolve("data/img.bin")));
        assertTrue(Files.exists(src));

        final Path moveTarget = tmp.newFolder("moved").toPath();
        final Path moved = FileIOUtils.moveFolderNew(src, moveTarget);
        assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(moved.resolve("data/img.bin")));
        assertFalse(Files.exists(src));
    }

    @Test
    public void testComputeFileSize() throws Exception {
        final Path dir = tmp.newFolder("sz").toPath();
        Files.write(dir.resolve("a"), new byte[10]);
        Files.createDirectories(dir.resolve("b"));
        Files.write(dir.resolve("b/c"), new byte[5]);
        assertEquals(15, FileIOUtils.computeFileSize(dir));
    }

    @Test
    public void testMoveFolderAcrossDrives() throws Exception {
        // the temporary folder and the build folder are on different drives on some machines (C: vs E:);
        // ATOMIC_MOVE used to make such moves fail
        final Path src = tmp.newFolder("xvol").toPath();
        Files.write(src.resolve("f.bin"), new byte[]{7});
        final Path target = new File("target/cross-volume-move").getAbsoluteFile().toPath();
        Files.createDirectories(target);
        final Path moved = FileIOUtils.moveFolderNew(src, target);
        try {
            assertArrayEquals(new byte[]{7}, Files.readAllBytes(moved.resolve("f.bin")));
            assertFalse(Files.exists(src));
        } finally {
            FileIOUtils.deleteFolder(target);
        }
    }
}
