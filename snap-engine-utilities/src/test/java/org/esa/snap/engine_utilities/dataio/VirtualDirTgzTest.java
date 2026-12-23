/*
 *
 *  Copyright (c) 2022.
 *  *
 *  * This program is free software; you can redistribute it and/or modify it
 *  * under the terms of the GNU General Public License as published by the Free
 *  * Software Foundation; either version 3 of the License, or (at your option)
 *  * any later version.
 *  * This program is distributed in the hope that it will be useful, but WITHOUT
 *  * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 *  * FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for
 *  * more details.
 *  *
 *  * You should have received a copy of the GNU General Public License along
 *  * with this program; if not, see http://www.gnu.org/licenses/
 *
 */

package org.esa.snap.engine_utilities.dataio;

import com.bc.ceres.annotation.STTM;
import org.junit.Test;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;

import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Pattern;
import java.nio.file.Path;
import java.nio.file.Paths;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.*;


public class VirtualDirTgzTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    /** name/content pairs; content null = directory entry; content starting with "->" = symlink, "=>" = hard link */
    static Path createTar(final Path tarFile, final boolean gzip, final String... nameContentPairs) throws IOException {
        try (OutputStream fileOut = Files.newOutputStream(tarFile);
             OutputStream maybeGz = gzip ? new GzipCompressorOutputStream(fileOut) : fileOut;
             TarArchiveOutputStream tarOut = new TarArchiveOutputStream(maybeGz)) {
            tarOut.setLongFileMode(TarArchiveOutputStream.LONGFILE_GNU);
            for (int i = 0; i < nameContentPairs.length; i += 2) {
                final String name = nameContentPairs[i];
                final String content = nameContentPairs[i + 1];
                final TarArchiveEntry entry;
                if (content == null) {
                    entry = new TarArchiveEntry(name.endsWith("/") ? name : name + "/");
                } else if (content.startsWith("->")) {
                    entry = new TarArchiveEntry(name, TarArchiveEntry.LF_SYMLINK);
                    entry.setLinkName(content.substring(2));
                } else if (content.startsWith("=>")) {
                    entry = new TarArchiveEntry(name, TarArchiveEntry.LF_LINK);
                    entry.setLinkName(content.substring(2));
                } else {
                    entry = new TarArchiveEntry(name, true); // keep absolute names for the traversal tests
                    entry.setSize(content.getBytes(StandardCharsets.UTF_8).length);
                }
                tarOut.putArchiveEntry(entry);
                if (content != null && !content.startsWith("->") && !content.startsWith("=>")) {
                    tarOut.write(content.getBytes(StandardCharsets.UTF_8));
                }
                tarOut.closeArchiveEntry();
            }
            tarOut.finish();
        }
        return tarFile;
    }

    private static String read(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    @Test
    public void testTarSlipIsRejected() throws Exception {
        final Path root = tmp.newFolder("root").toPath();
        final Path tar = createTar(root.resolve("evil.tar"), false, "ok.txt", "ok", "../tarslip.txt", "pwned");
        try (VirtualDirTgz dir = new VirtualDirTgz(tar)) {
            try {
                dir.getFile("ok.txt");
                fail("a ../ entry must abort the extraction");
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("escapes"));
            }
            assertNull("nothing is published after a failed extraction", dir.getTempDir());
        }
        assertFalse(Files.exists(root.resolve("tarslip.txt")));
    }

    @Test
    public void testAbsoluteEntryIsRejected() throws Exception {
        final Path root = tmp.newFolder("root").toPath();
        final Path tar = createTar(root.resolve("evil.tar"), false, "/etc/evil.txt", "pwned");
        try (VirtualDirTgz dir = new VirtualDirTgz(tar)) {
            dir.getFile("etc/evil.txt");
            fail("an absolute entry must abort the extraction");
        } catch (IOException expected) {
            // ok
        }
    }

    @Test
    public void testFileNameRepeatedInPathGoesToTheRightFolder() throws Exception {
        // entry "abc/c": the file name "c" also occurs in the folder name
        final Path root = tmp.newFolder("root").toPath();
        final Path tar = createTar(root.resolve("p.tar"), false, "abc/c", "ABC_C", "a/c", "A_C");
        try (VirtualDirTgz dir = new VirtualDirTgz(tar)) {
            assertEquals("ABC_C", read(dir.getFile("abc/c")));
            assertEquals("A_C", read(dir.getFile("a/c")));
        }
    }

    @Test
    public void testExists() throws Exception {
        final Path root = tmp.newFolder("root").toPath();
        final Path tar = createTar(root.resolve("p.tar"), true, "PROD/meta.xml", "<m/>");
        try (VirtualDirTgz dir = new VirtualDirTgz(tar)) {
            assertTrue(dir.exists("PROD/meta.xml"));
            assertTrue(dir.exists("PROD"));
            assertTrue(dir.exists("./PROD/"));
            assertFalse(dir.exists("nope/does/not/exist"));
            assertNull("exists() must not extract", dir.getTempDir());
        }
    }

    @Test
    public void testListAllAppliesPatterns() throws Exception {
        final Path root = tmp.newFolder("root").toPath();
        final Path tar = createTar(root.resolve("p.tgz"), true, "PROD/", null, "PROD/meta.xml", "<m/>", "PROD/img.tif", "x");
        try (VirtualDirTgz dir = new VirtualDirTgz(tar)) {
            assertEquals(Arrays.asList("PROD", "PROD/meta.xml", "PROD/img.tif"), Arrays.asList(dir.listAll()));
            assertEquals(Arrays.asList("PROD/meta.xml"), Arrays.asList(dir.listAll(Pattern.compile(".*\\.xml"))));
            assertEquals(Arrays.asList("PROD/meta.xml", "PROD/img.tif"), Arrays.asList(dir.listAllFiles()));
            assertTrue(dir.isCompressed());
        }
    }

    @Test
    public void testUnreadableArchiveListsEmptyAndThrowsOnGetFile() throws Exception {
        final Path bad = tmp.newFile("bad.tar.gz").toPath();
        Files.write(bad, new byte[]{0x1f, (byte) 0x8b, 1, 2, 3}); // gzip magic, then garbage
        try (VirtualDirTgz dir = new VirtualDirTgz(bad)) {
            assertEquals(0, dir.listAll().length);
            try {
                dir.getFile("x");
                fail("corrupt archive");
            } catch (IOException expected) {
                // ok
            }
        }
    }

    @Test
    public void testSymlinkSkippedHardLinkCopied() throws Exception {
        final Path root = tmp.newFolder("root").toPath();
        final Path tar = createTar(root.resolve("p.tar"), false,
                                   "data/a.txt", "AAA", "data/sym", "->/etc/passwd", "data/hard", "=>data/a.txt");
        try (VirtualDirTgz dir = new VirtualDirTgz(tar)) {
            assertEquals("AAA", read(dir.getFile("data/hard")));
            try {
                dir.getFile("data/sym");
                fail("symbolic links are not extracted");
            } catch (FileNotFoundException expected) {
                // ok
            }
            assertFalse(Arrays.asList(dir.listAll()).contains("data/sym"));
        }
    }

    @Test
    public void testPlainGzipFileIsOneEntry() throws Exception {
        final Path gz = tmp.getRoot().toPath().resolve("orbit.EOF.gz");
        try (OutputStream out = new GzipCompressorOutputStream(Files.newOutputStream(gz))) {
            out.write("<Earth_Explorer_File/>".getBytes(StandardCharsets.UTF_8));
        }
        try (VirtualDirTgz dir = new VirtualDirTgz(gz)) {
            assertEquals(Arrays.asList("orbit.EOF"), Arrays.asList(dir.listAll()));
            assertEquals("<Earth_Explorer_File/>", read(dir.getFile("orbit.EOF")));
        }
    }

    @Test
    public void testConcurrentGetFile() throws Exception {
        final Path root = tmp.newFolder("root").toPath();
        final String[] pairs = new String[40];
        for (int i = 0; i < 20; i++) {
            pairs[2 * i] = "f" + i + ".txt";
            pairs[2 * i + 1] = "content " + i;
        }
        final Path tar = createTar(root.resolve("p.tar.gz"), true, pairs);
        final ExecutorService pool = Executors.newFixedThreadPool(8);
        try (VirtualDirTgz dir = new VirtualDirTgz(tar)) {
            final List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                final int k = i;
                results.add(pool.submit(() -> read(dir.getFile("f" + k + ".txt"))));
            }
            for (int i = 0; i < 20; i++) {
                assertEquals("content " + i, results.get(i).get());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void testCallerSuppliedFolderIsNotDeletedOnClose() throws Exception {
        final Path root = tmp.newFolder("root").toPath();
        final Path tar = createTar(root.resolve("p.tar"), false, "a.txt", "A");
        final File folder = tmp.newFolder("mine");
        final VirtualDirTgz dir = new VirtualDirTgz(tar);
        dir.ensureUnpacked(folder);
        assertEquals("A", read(new File(folder, "a.txt")));
        dir.close();
        assertTrue("a folder passed in belongs to the caller", folder.isDirectory());
        assertTrue(new File(folder, "a.txt").isFile());
    }

    @Test
    public void testGetFileCannotEscape() throws Exception {
        final Path root = tmp.newFolder("root").toPath();
        final Path tar = createTar(root.resolve("p.tar"), false, "a.txt", "A");
        try (VirtualDirTgz dir = new VirtualDirTgz(tar)) {
            dir.getFile("../p.tar");
            fail("getFile must not resolve outside the extraction folder");
        } catch (IOException expected) {
            // ok
        }
    }

    @Test
    public void testIsTgz() {
        assertFalse(VirtualDirTgz.isTgz("xxxxx.nc.gz"));
        assertFalse(VirtualDirTgz.isTgz("xxxxx.ppt.gz"));
        assertFalse(VirtualDirTgz.isTgz("xxxxx.gz"));
        assertFalse(VirtualDirTgz.isTgz("xxxxx.tar"));
        assertFalse(VirtualDirTgz.isTgz("xxxxx.geotiff"));

        assertTrue(VirtualDirTgz.isTgz("xxxxx.tgz"));
        assertTrue(VirtualDirTgz.isTgz("xxxxx.tGz"));
        assertTrue(VirtualDirTgz.isTgz("xxxxx.tar.gz"));
        assertTrue(VirtualDirTgz.isTgz("xxxxx.TAR.gz"));
    }

    @Test
    public void testIsTbz() {
        assertFalse(VirtualDirTgz.isTbz("xxxxx.nc.gz"));
        assertFalse(VirtualDirTgz.isTbz("xxxxx.ppt.gz"));
        assertFalse(VirtualDirTgz.isTbz("xxxxx.gz"));
        assertFalse(VirtualDirTgz.isTbz("xxxxx.tar"));
        assertFalse(VirtualDirTgz.isTbz("xxxxx.geotiff"));

        assertTrue(VirtualDirTgz.isTbz("xxxxx.tbz"));
        assertTrue(VirtualDirTgz.isTbz("xxxxx.TBz"));
        assertTrue(VirtualDirTgz.isTbz("xxxxx.tar.bz"));
        assertTrue(VirtualDirTgz.isTbz("xxxxx.TAR.bz2"));
        assertTrue(VirtualDirTgz.isTbz("xxxxx.tar.bz2"));
        assertTrue(VirtualDirTgz.isTbz("xxxxx.tbz2"));
    }

    @Test
    @STTM("SNAP-3627")
    public void testEnsureCorrectPathSegments() {
        final String sep = File.separator;

        final Path extractDir = Paths.get("path");
        final Path correct = Paths.get("path", "of", "segments", "with", "valid", "length");
        String expected = "path" + sep + "of" + sep + "segments" + sep + "with" + sep + "valid" + sep + "length";

        File file = VirtualDirTgz.ensureCorrectPathSegments(correct.toFile(), extractDir.toFile());
        assertTrue(file.getPath().contains(expected));

        final File invalid = new File("path" + sep + "of" + sep + "?se:gme*nts");
        expected = "path" + sep + "of" + sep + "_se_gme_nts";

        file = VirtualDirTgz.ensureCorrectPathSegments(invalid, extractDir.toFile());
        assertTrue(file.getPath().contains(expected));

        final Path tooLong = Paths.get("path", "dims_op_oc_oc-en_701293165_1", "a_lon_and_borimg_directory_with_the_only_purpose_to_make_the_whole_thing_here_invalid", "ENMAP.HSI.L1C", "ENMAP-HSI-L1CDT0000063762_01-2024-03-03T18_01_31.002_tomblock-cat1distributor_701293163_759889783_2024-03-05T14_06_53.337", "ENMAP01-____L1C-DT0000063762_20240303T180131Z_001_V010401_20240305T120002Z");
        file = VirtualDirTgz.ensureCorrectPathSegments(tooLong.toFile(), extractDir.toFile());
        assertTrue(file.getPath().length() < 255);
    }


    @Test
    @STTM("SNAP-4105")
    public void test_close_deletesExtractDir_afterUnpack_pathConstructor() throws Exception {
        Path tarFile = createTarFile("virtual-dir-tgz-path", "folder/test.txt", "hello");
        VirtualDirTgz virtualDir = new VirtualDirTgz(tarFile);

        Path extractedFile = null;
        try {
            extractedFile = virtualDir.getFile("folder/test.txt").toPath();

            assertTrue(Files.exists(extractedFile));

            File tempDir = virtualDir.getTempDir();
            assertNotNull(tempDir);
            assertTrue(tempDir.exists());
            assertTrue(tempDir.isDirectory());

            virtualDir.close();

            assertFalse(tempDir.exists());
            assertNull(virtualDir.getTempDir());
        } finally {
            virtualDir.close();
            Files.deleteIfExists(tarFile);
        }
    }

    @Test
    @STTM("SNAP-4105")
    public void test_close_isIdempotent_afterUnpack() throws Exception {
        Path tarFile = createTarFile("virtual-dir-tgz-idempotent", "a.txt", "data");
        VirtualDirTgz virtualDir = new VirtualDirTgz(tarFile);

        try {
            File extracted = virtualDir.getFile("a.txt");
            assertTrue(extracted.exists());

            File tempDir = virtualDir.getTempDir();
            assertNotNull(tempDir);
            assertTrue(tempDir.exists());

            virtualDir.close();
            virtualDir.close();

            assertFalse(tempDir.exists());
            assertNull(virtualDir.getTempDir());
        } finally {
            virtualDir.close();
            Files.deleteIfExists(tarFile);
        }
    }

    @Test
    @STTM("SNAP-4105")
    public void test_close_deletesTempDir_fileConstructor() throws Exception {
        Path tarFile = createTarFile("virtual-dir-tgz-file", "b.txt", "content");
        VirtualDirTgz virtualDir = new VirtualDirTgz(tarFile.toFile());

        try {
            File extracted = virtualDir.getFile("b.txt");
            assertTrue(extracted.exists());

            File tempDir = virtualDir.getTempDir();
            assertNotNull(tempDir);
            assertTrue(tempDir.exists());

            virtualDir.close();

            assertFalse(tempDir.exists());
            assertNull(virtualDir.getTempDir());
        } finally {
            virtualDir.close();
            Files.deleteIfExists(tarFile);
        }
    }

    private static Path createTarFile(String prefix, String entryName, String content) throws IOException {
        Path tarFile = Files.createTempFile(prefix, ".tar");
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);

        try (OutputStream fileOut = Files.newOutputStream(tarFile);
             TarArchiveOutputStream tarOut = new TarArchiveOutputStream(fileOut)) {
            TarArchiveEntry entry = new TarArchiveEntry(entryName);
            entry.setSize(bytes.length);
            tarOut.putArchiveEntry(entry);
            tarOut.write(bytes);
            tarOut.closeArchiveEntry();
            tarOut.finish();
        }

        return tarFile;
    }

    @Test
    public void testGetFileAfterCloseDoesNotExtractAgain() throws Exception {
        final Path root = tmp.newFolder("closed").toPath();
        final Path tar = createTar(root.resolve("p.tar"), false, "a.txt", "A");
        final VirtualDirTgz dir = new VirtualDirTgz(tar);
        dir.getFile("a.txt");
        dir.close();
        try {
            dir.getFile("a.txt");
            fail("a closed instance used to extract again into a temporary folder that was never deleted");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("closed"));
        }
        assertNull(dir.getTempDir());
    }

    @Test
    public void testLongEntryNameExtracts() throws Exception {
        final StringBuilder name = new StringBuilder();
        while (name.length() < 240) {
            name.append("abcdefghij");
        }
        name.append(".txt");
        final Path root = tmp.newFolder("long").toPath();
        final Path zip = root.resolve("p.zip");
        try (java.util.zip.ZipOutputStream out = new java.util.zip.ZipOutputStream(Files.newOutputStream(zip))) {
            out.putNextEntry(new java.util.zip.ZipEntry(name.toString()));
            out.write(1);
            out.closeEntry();
        }
        final Path dest = root.resolve("d");
        org.esa.snap.engine_utilities.util.ZipUtils.unzip(zip, dest, true);   // <name><random>.part was too long
        assertTrue(Files.exists(dest.resolve(name.toString())));
    }

    /** runs the body with the archive limits set through the system properties, as in production */
    static void withLimits(final long maxBytes, final long maxEntries, final ThrowingRunnable body) throws Exception {
        final String bytes = System.getProperty(org.esa.snap.engine_utilities.util.ExtractionLimits.MAX_BYTES_PROPERTY);
        final String entries = System.getProperty(org.esa.snap.engine_utilities.util.ExtractionLimits.MAX_ENTRIES_PROPERTY);
        System.setProperty(org.esa.snap.engine_utilities.util.ExtractionLimits.MAX_BYTES_PROPERTY, Long.toString(maxBytes));
        System.setProperty(org.esa.snap.engine_utilities.util.ExtractionLimits.MAX_ENTRIES_PROPERTY, Long.toString(maxEntries));
        try {
            body.run();
        } finally {
            restore(org.esa.snap.engine_utilities.util.ExtractionLimits.MAX_BYTES_PROPERTY, bytes);
            restore(org.esa.snap.engine_utilities.util.ExtractionLimits.MAX_ENTRIES_PROPERTY, entries);
        }
    }

    private static void restore(final String key, final String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }

    interface ThrowingRunnable {
        void run() throws Exception;
    }

    @Test
    public void testExtractionLimitsOnTheTarPath() throws Exception {
        final Path root = tmp.newFolder("limits").toPath();
        final Path tgz = createTar(root.resolve("p.tar.gz"), true, "a.txt", "0123456789", "b.txt", "0123456789",
                                   "c.txt", "0123456789");
        withLimits(15, 100, () -> {
            final VirtualDirTgz dir = new VirtualDirTgz(tgz);
            try {
                dir.getFile("a.txt");
                fail("30 bytes with a 15 byte limit");
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().contains(org.esa.snap.engine_utilities.util.ExtractionLimits.MAX_BYTES_PROPERTY));
            } finally {
                dir.close();
            }
        });
        withLimits(1000, 2, () -> {
            final VirtualDirTgz dir = new VirtualDirTgz(tgz);
            try {
                dir.getFile("a.txt");
                fail("3 entries with a limit of 2");
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().contains(org.esa.snap.engine_utilities.util.ExtractionLimits.MAX_ENTRIES_PROPERTY));
            } finally {
                dir.close();
            }
        });
        withLimits(1000, 100, () -> {
            final VirtualDirTgz dir = new VirtualDirTgz(tgz);
            try {
                assertEquals("0123456789", read(dir.getFile("c.txt")));
            } finally {
                dir.close();
            }
        });
    }

    @Test
    public void testEntryIndexIsBounded() throws Exception {
        final Path root = tmp.newFolder("index").toPath();
        final Path tgz = createTar(root.resolve("p.tgz"), true, "a", "1", "b", "2", "c", "3", "d", "4", "e", "5");
        withLimits(1000, 2, () -> {
            final VirtualDirTgz dir = new VirtualDirTgz(tgz);
            try {
                // probing lists the archive: a crafted one with millions of entries used to fill the heap here
                dir.listAllFiles();
                fail("5 entries with a limit of 2");
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().contains(org.esa.snap.engine_utilities.util.ExtractionLimits.MAX_ENTRIES_PROPERTY));
            } finally {
                dir.close();
            }
            assertFalse(new VirtualDirTgz(tgz).exists("a"));   // logged, not thrown
        });
    }

    @Test
    public void testClosedInstanceNoLongerListsOrProbes() throws Exception {
        final Path root = tmp.newFolder("closedList").toPath();
        final Path tar = createTar(root.resolve("p.tar"), false, "a.txt", "A");
        final VirtualDirTgz dir = new VirtualDirTgz(tar);
        assertTrue(dir.exists("a.txt"));
        dir.close();
        assertFalse(dir.exists("a.txt"));
        try {
            dir.listAllFiles();
            fail();
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("closed"));
        }
    }

    @Test
    public void testDamagedCompressedHeaderIsAnErrorNotAPlainTar() throws Exception {
        final Path root = tmp.newFolder("damaged").toPath();
        final Path tgz = createTar(root.resolve("p.tar.gz"), true, "a.txt", "A");
        final byte[] bytes = Files.readAllBytes(tgz);
        bytes[3] = (byte) 0xE0;   // reserved gzip FLG bits: the header can't be decoded
        Files.write(tgz, bytes);
        final VirtualDirTgz dir = new VirtualDirTgz(tgz);
        try {
            dir.getFile("a.txt");
            fail();
        } catch (IOException e) {
            // was read as a plain tar from the half-consumed stream
            assertTrue(e.getMessage(), e.getMessage().contains("Unable to decompress"));
        } finally {
            dir.close();
        }
        Files.delete(tgz);   // the archive was closed (Windows would refuse otherwise)
    }

    @Test
    @STTM("SNAP-4407")
    public void testNamesInvalidOnWindowsAreExtracted() throws Exception {
        // e.g. EnMAP: the time stamps of the folder names hold ':'
        final Path tar = createTar(tmp.getRoot().toPath().resolve("enmap.tar.gz"), true,
                "P_2022-08-10T11:24:29/", null, "P_2022-08-10T11:24:29/meta.xml", "meta", "what?.txt", "q", "ok.txt", "ok");
        try (VirtualDirTgz dir = new VirtualDirTgz(tar)) {
            assertEquals("ok", read(dir.getFile("ok.txt")));
            assertEquals("meta", read(dir.getFile("P_2022-08-10T11:24:29/meta.xml")));
            assertEquals("q", read(dir.getFile("what?.txt")));
            assertArrayEquals("the folder is found by its original name", new String[]{"meta.xml"}, dir.list("P_2022-08-10T11:24:29"));
        }
    }

    @Test
    @STTM("SNAP-4407")
    public void testInvalidCharactersDoNotBypassTheConfinement() throws Exception {
        final Path root = tmp.newFolder("confined").toPath();
        int i = 0;
        for (String name : new String[]{"../a:b.txt", "x:y/../../../evil.txt", "/a:b.txt", "C:/a:b.txt"}) {
            final Path tar = createTar(root.resolve("evil" + i++ + ".tar"), false, "ok.txt", "ok", name, "pwned");
            try (VirtualDirTgz dir = new VirtualDirTgz(tar)) {
                dir.getFile("ok.txt");
                fail(name + " must be rejected");
            } catch (FileNotFoundException e) {
                throw e;
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("escapes") || e.getMessage().contains("absolute"));
            }
        }
    }

    @Test
    @STTM("SNAP-4407")
    public void testCompressedV7TarIsReadAsTar() throws Exception {
        final Path tar = createTar(tmp.getRoot().toPath().resolve("p.tar"), false, "P/meta.xml", "meta");
        final byte[] bytes = Files.readAllBytes(tar);
        // V7 has no "ustar" magic; the checksum is computed with its own field as blanks
        Arrays.fill(bytes, 257, 265, (byte) 0);
        Arrays.fill(bytes, 148, 156, (byte) ' ');
        int sum = 0;
        for (int i = 0; i < 512; i++) {
            sum += bytes[i] & 0xff;
        }
        System.arraycopy(String.format("%06o\0 ", sum).getBytes(StandardCharsets.US_ASCII), 0, bytes, 148, 8);
        for (String name : new String[]{"v7.tar.gz", "v7.tgz", "v7.gz"}) {
            final Path gz = tmp.getRoot().toPath().resolve(name);
            try (OutputStream out = new GzipCompressorOutputStream(Files.newOutputStream(gz))) {
                out.write(bytes);
            }
            try (VirtualDirTgz dir = new VirtualDirTgz(gz)) {
                assertArrayEquals(name, new String[]{"P/meta.xml"}, dir.listAll());
                assertEquals("meta", read(dir.getFile("P/meta.xml")));
            }
        }
    }

    @Test
    @STTM("SNAP-4407")
    public void testLargePlainGzipFileIsOneEntry() throws Exception {
        // longer than a tar header: the checksum field of ordinary data is not a number
        final String content = "<Earth_Explorer_File> some text\n".repeat(200);
        final Path gz = tmp.getRoot().toPath().resolve("orbit.EOF.gz");
        try (OutputStream out = new GzipCompressorOutputStream(Files.newOutputStream(gz))) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
        try (VirtualDirTgz dir = new VirtualDirTgz(gz)) {
            assertArrayEquals(new String[]{"orbit.EOF"}, dir.listAll());
            assertEquals(content, read(dir.getFile("orbit.EOF")));
        }
    }

    @Test
    @STTM("SNAP-4407")
    public void testTarNamedArchiveIsNeverPresentedAsOneFile() throws Exception {
        for (String name : new String[]{"notar.tgz", "notar.tar.gz"}) {
            final Path gz = tmp.getRoot().toPath().resolve(name);
            try (OutputStream out = new GzipCompressorOutputStream(Files.newOutputStream(gz))) {
                out.write("no tar".getBytes(StandardCharsets.UTF_8));
            }
            try (VirtualDirTgz dir = new VirtualDirTgz(gz)) {
                assertEquals(name, 0, dir.listAll().length);
            }
        }
    }

    @Test
    @STTM("SNAP-4407")
    public void testNamesThatOnlyDifferInInvalidCharactersKeepTheirContent() throws Exception {
        final String[] names = {"pp/aa:b.txt", "pp/aa_b.txt", "pp/aa?b.txt"};
        final Path tar = createTar(tmp.getRoot().toPath().resolve("collide.tar"), false,
                names[0], "first", names[1], "second", names[2], "third");
        try (VirtualDirTgz dir = new VirtualDirTgz(tar)) {
            assertEquals("first", read(dir.getFile(names[0])));
            assertEquals("second", read(dir.getFile(names[1])));
            assertEquals("third", read(dir.getFile(names[2])));
            assertEquals(3, dir.list("pp").length);
        }
    }

    @Test
    @STTM("SNAP-4407")
    public void testInvalidCharactersDoNotSplitAFolder() throws Exception {
        final Path tar = createTar(tmp.getRoot().toPath().resolve("split.tar"), false,
                "Product (1)/meta.xml", "meta", "Product (1)/img_11:24.tif", "img");
        try (VirtualDirTgz dir = new VirtualDirTgz(tar)) {
            assertEquals(2, dir.list("Product (1)").length);
            assertEquals(dir.getFile("Product (1)/meta.xml").getParentFile(),
                    dir.getFile("Product (1)/img_11:24.tif").getParentFile());
        }
    }
}
