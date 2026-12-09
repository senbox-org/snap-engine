package org.esa.snap.engine_utilities.dataio;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

public class VirtualDirExTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void testIsTar() {
        assertFalse(VirtualDirEx.isTar("xxxxx.nc.gz"));
        assertFalse(VirtualDirEx.isTar("xxxxx.ppt.gz"));

        assertTrue(VirtualDirEx.isTar("xxxxx.tar"));
        assertTrue(VirtualDirEx.isTar("xxxxx.TAR"));
    }

    @Test
    public void testArchiveRouting() throws Exception {
        for (String name : new String[]{"a.tar", "a.tgz", "a.tar.gz", "a.tbz", "a.tar.bz2", "a.tbz2", "a.gz"}) {
            assertTrue(name, VirtualDirEx.isTarOrCompressedFile(name));
            assertTrue(name, VirtualDirEx.isPackedFile(new File(name).toPath()));
        }
        assertFalse(VirtualDirEx.isTarOrCompressedFile("a.zip"));
        // xz is not supported (its library is not on the class path): not routed, as on master
        assertFalse(VirtualDirEx.isTarOrCompressedFile("a.tar.xz"));
        assertFalse(VirtualDirEx.isTarOrCompressedFile("a.txz"));
        assertFalse(VirtualDirEx.isPackedFile(new File("a.xml").toPath()));

        final Path tbz = tmp.getRoot().toPath().resolve("p.tar.bz2");
        try (java.io.OutputStream out = new org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream(Files.newOutputStream(tbz));
             org.apache.commons.compress.archivers.tar.TarArchiveOutputStream tar = new org.apache.commons.compress.archivers.tar.TarArchiveOutputStream(out)) {
            final byte[] b = "x".getBytes(StandardCharsets.UTF_8);
            final org.apache.commons.compress.archivers.tar.TarArchiveEntry e = new org.apache.commons.compress.archivers.tar.TarArchiveEntry("in.txt");
            e.setSize(b.length);
            tar.putArchiveEntry(e);
            tar.write(b);
            tar.closeArchiveEntry();
        }
        try (VirtualDirEx dir = VirtualDirEx.build(tbz)) {
            assertTrue(dir instanceof VirtualDirTgz);
            assertEquals(Arrays.asList("in.txt"), Arrays.asList(dir.listAll()));
        }
    }

    /**
     * Listing a zip that contains a tar used to register a cleaner on the zip's own temp folder; when that inner object
     * was garbage collected, the files already handed out by the zip were deleted.
     */
    @Test
    public void testListingInnerTarDoesNotDeleteOuterTempFiles() throws Exception {
        final Path innerTar = VirtualDirTgzTest.createTar(tmp.getRoot().toPath().resolve("data.tar"), false,
                                                          "inner/a.txt", "A");
        final Path zip = tmp.getRoot().toPath().resolve("p.zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            out.putNextEntry(new ZipEntry("PROD/meta.xml"));
            out.write("<m/>".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            out.putNextEntry(new ZipEntry("PROD/data.tar"));
            out.write(Files.readAllBytes(innerTar));
            out.closeEntry();
        }
        try (VirtualDirEx dir = VirtualDirEx.build(zip)) {
            final File meta = dir.getFile("PROD/meta.xml");
            assertTrue(meta.isFile());

            final List<String> all = Arrays.asList(dir.listAll());
            assertTrue(all.toString(), all.contains("PROD/meta.xml"));
            assertTrue(all.toString(), all.contains("inner/a.txt"));

            for (int i = 0; i < 5; i++) {
                System.gc();
                Thread.sleep(50);
            }
            assertTrue("the zip's extracted file must survive", meta.isFile());
            assertEquals("<m/>", new String(Files.readAllBytes(meta.toPath()), StandardCharsets.UTF_8));
        }
    }

    /** the copy of an inner tar used to be deleted and copied again (and counted again) by every listing */
    @Test
    public void testRepeatedListingOfAnInnerTarKeepsWorking() throws Exception {
        final Path innerTar = VirtualDirTgzTest.createTar(tmp.getRoot().toPath().resolve("data2.tar"), false,
                                                          "inner/a.txt", "A");
        final long tarSize = Files.size(innerTar);
        final Path zip = tmp.getRoot().toPath().resolve("p2.zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            out.putNextEntry(new ZipEntry("PROD/meta.xml"));
            out.write("<m/>".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            out.putNextEntry(new ZipEntry("PROD/data.tar"));
            out.write(Files.readAllBytes(innerTar));
            out.closeEntry();
        }
        VirtualDirTgzTest.withLimits(2 * tarSize, 1000, () -> {
            try (VirtualDirEx dir = VirtualDirEx.build(zip)) {
                for (int i = 0; i < 6; i++) {
                    final List<String> all = Arrays.asList(dir.listAll());
                    assertTrue(i + ": " + all, all.contains("inner/a.txt"));
                }
                assertTrue(dir.getFile("PROD/meta.xml").isFile());
            }
        });
    }

    @Test
    public void testListAllOnFolderNamedLikeTarDoesNotRecurse() throws Exception {
        final File folder = tmp.newFolder("x.tar");
        Files.write(new File(folder, "a.txt").toPath(), new ByteArrayOutputStream().toByteArray());
        try (VirtualDirEx dir = VirtualDirEx.build(folder.toPath())) {
            assertTrue(Arrays.asList(dir.listAll()).contains("a.txt"));
        }
    }
}
