package org.esa.snap.core.util.io;

import com.bc.ceres.annotation.STTM;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class FileUnpackerTest {

    private static final byte[] CONTENT = "CONTENT-OF-THE-ENTRY".getBytes(StandardCharsets.US_ASCII);

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private File storedZip(final String entryName) throws IOException {
        final File zip = folder.newFile();
        final CRC32 crc = new CRC32();
        crc.update(CONTENT);
        final ZipEntry entry = new ZipEntry(entryName);
        entry.setMethod(ZipEntry.STORED);
        entry.setSize(CONTENT.length);
        entry.setCrc(crc.getValue());
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip.toPath()))) {
            out.putNextEntry(entry);
            out.write(CONTENT);
            out.closeEntry();
        }
        return zip;
    }

    @Test
    @STTM("SNAP-4411")
    public void unpacksAndReplacesAnExistingFile() throws Exception {
        final File target = folder.newFolder("out");
        final File file = new File(target, "sub/a.dat");
        Files.createDirectories(file.getParentFile().toPath());
        Files.write(file.toPath(), new byte[]{1});
        FileUnpacker.unpackZip(storedZip("sub/a.dat"), target, null);
        assertArrayEquals(CONTENT, Files.readAllBytes(file.toPath()));
        assertEquals("no temporary file may be left", 1, file.getParentFile().list().length);
    }

    @Test
    @STTM("SNAP-4411")
    public void damagedEntryIsAnErrorAndKeepsTheExistingFile() throws Exception {
        final File zip = storedZip("a.dat");
        final byte[] bytes = Files.readAllBytes(zip.toPath());
        bytes[new String(bytes, StandardCharsets.ISO_8859_1).indexOf("CONTENT")] ^= 1;
        Files.write(zip.toPath(), bytes);
        final File target = folder.newFolder("out");
        final File existing = new File(target, "a.dat");
        Files.write(existing.toPath(), new byte[]{1, 2, 3});

        assertThrows(IOException.class, () -> FileUnpacker.unpackZip(zip, target, null));
        assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(existing.toPath()));
        assertEquals(1, target.list().length);
    }

    @Test
    @STTM("SNAP-4411")
    public void sameFileInUseIsNoError() throws Exception {
        final File target = folder.newFolder("out");
        final File existing = new File(target, "a.dat");
        Files.write(existing.toPath(), CONTENT);
        try (java.io.RandomAccessFile ignored = new java.io.RandomAccessFile(existing, "r")) {
            FileUnpacker.unpackZip(storedZip("a.dat"), target, null);
        }
        assertArrayEquals(CONTENT, Files.readAllBytes(existing.toPath()));
        assertEquals(1, target.list().length);
    }

    @Test
    @STTM("SNAP-4411")
    public void entryOutsideTheTargetIsRefused() throws Exception {
        final File target = folder.newFolder("out");
        assertThrows(IOException.class, () -> FileUnpacker.unpackZip(storedZip("../evil.dat"), target, null));
        assertEquals(false, new File(folder.getRoot(), "evil.dat").exists());
    }
}
