package org.esa.snap.engine_utilities.util;

import com.bc.ceres.annotation.STTM;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

public class ArchiveExtractionTest {
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    @STTM("SNAP-4408")
    public void preservesNestedFilesAndProtectsSibling() throws IOException {
        Path zip = folder.newFile("test.zip").toPath();
        Path root = folder.newFolder("extract").toPath();
        Path outside = Files.writeString(folder.newFile("outside").toPath(), "unchanged");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            out.putNextEntry(new ZipEntry("dir/"));
            out.putNextEntry(new ZipEntry("dir/file"));
            out.write(42);
            out.putNextEntry(new ZipEntry("../outside"));
            out.write(43);
        }
        for (boolean preserve : new boolean[]{false, true}) {
            assertThrows(IOException.class, () -> ZipUtils.unzip(zip, root, preserve));
            assertEquals("unchanged", Files.readString(outside));
            assertArrayEquals(new byte[]{42}, Files.readAllBytes(root.resolve(preserve ? "dir/file" : "file")));
        }
    }
}
