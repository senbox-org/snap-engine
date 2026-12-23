package org.esa.snap.engine_utilities.util;

import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.junit.Assert.*;

public class ResourceUtilsTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void testLoadPropertiesFromAnAbsolutePath() throws Exception {
        final File f = tmp.newFile("training.txt");
        Files.write(f.toPath(), "cluster1=1.5\n".getBytes(StandardCharsets.UTF_8));
        final Properties p = ResourceUtils.loadProperties(f.getAbsolutePath());
        assertEquals("1.5", p.getProperty("cluster1"));
    }

    @Test(expected = IOException.class)
    public void testLoadPropertiesReportsReadErrors() throws Exception {
        final InputStream broken = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("broken");
            }
        };
        ResourceUtils.loadProperties(broken);   // used to print the trace and return an empty set
    }

    @Test
    public void testLoadPropertiesFromStream() throws Exception {
        final Properties p = ResourceUtils.loadProperties(new ByteArrayInputStream("a=b".getBytes(StandardCharsets.UTF_8)));
        assertEquals("b", p.getProperty("a"));
    }

    @Test
    public void testDeleteFileDoesNotFollowLinks() throws Exception {
        final Path outside = tmp.newFolder("outside").toPath();
        Files.write(outside.resolve("keep.txt"), new byte[]{1});
        final Path tree = tmp.newFolder("tree").toPath();
        Files.createDirectories(tree.resolve("sub"));
        Files.write(tree.resolve("sub/x.txt"), new byte[]{1});
        try {
            Files.createSymbolicLink(tree.resolve("link"), outside);
        } catch (IOException | UnsupportedOperationException e) {
            Assume.assumeNoException("symbolic links not permitted here", e);
        }
        ResourceUtils.deleteFile(tree.toFile());
        assertFalse(Files.exists(tree));
        assertTrue("the link target's contents must survive", Files.exists(outside.resolve("keep.txt")));
    }

    @Test
    public void testDeleteFileTree() throws Exception {
        final Path tree = tmp.newFolder("tree2").toPath();
        Files.createDirectories(tree.resolve("a/b"));
        Files.write(tree.resolve("a/b/c.txt"), new byte[]{1});
        ResourceUtils.deleteFile(tree.toFile());
        assertFalse(Files.exists(tree));
        ResourceUtils.deleteFile(tree.toFile());   // missing: no exception
    }

    @Test
    public void testSortFileList() throws Exception {
        final File dirB = tmp.newFolder("bdir");
        final File fileA = tmp.newFile("a.txt");
        final File fileC = tmp.newFile("C.txt");
        final File dirA = tmp.newFolder("Adir");
        final File[] list = {fileC, dirB, fileA, dirA};
        ResourceUtils.sortFileList(list);
        assertArrayEquals(new File[]{dirA, dirB, fileA, fileC}, list);
    }
}
