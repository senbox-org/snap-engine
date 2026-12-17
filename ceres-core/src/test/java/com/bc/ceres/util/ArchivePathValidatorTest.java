package com.bc.ceres.util;

import com.bc.ceres.annotation.STTM;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;

public class ArchivePathValidatorTest {
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    @STTM("SNAP-4408")
    public void confinesEntriesToDestination() throws IOException {
        Path root = folder.newFolder("extract").toPath();
        assertEquals(root.resolve("dir/file"), ArchivePathValidator.resolve(root, "dir/file"));
        assertEquals(root, ArchivePathValidator.resolve(root, "./").normalize());
        assertThrows(IOException.class, () -> ArchivePathValidator.resolveChild(root, "."));
        for (String name : new String[]{"../extract-other/file", "..\\file", "/absolute", "C:\\file", "\\\\server\\share"}) {
            assertThrows(name, IOException.class, () -> ArchivePathValidator.resolve(root, name));
        }
    }

    @Test
    @STTM("SNAP-4408")
    public void rejectsSymbolicLinkToSibling() throws IOException {
        Path root = folder.newFolder("extract").toPath();
        Path outside = folder.newFolder("extract-other").toPath();
        Path link = root.resolve("link");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (IOException | UnsupportedOperationException e) {
            Assume.assumeNoException(e);
        }
        try {
            assertThrows(IOException.class, () -> ArchivePathValidator.resolve(root, "link/file"));
        } finally {
            Files.deleteIfExists(link);
        }
    }
}
