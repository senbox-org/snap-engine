package org.esa.snap.engine_utilities.dataio;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.engine_utilities.commons.AbstractVirtualPath;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileNotFoundException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;


public class VirtualDirWrapperTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    @STTM("SNAP-4105")
    public void test_close_closesWrappedOnlyOnce() {
        AbstractVirtualPath wrapped = mock(AbstractVirtualPath.class);

        VirtualDirWrapper wrapper = new VirtualDirWrapper(wrapped);
        wrapper.close();
        wrapper.close();

        verify(wrapped, times(1)).close();
    }

    @Test
    public void testMissingFilesGiveFileNotFound() throws Exception {
        final File folder = tmp.newFolder("prod");
        Files.write(new File(folder, "meta.xml").toPath(), "<m/>".getBytes(StandardCharsets.UTF_8));
        try (VirtualDirEx dir = VirtualDirEx.build(folder.toPath())) {
            for (String missing : new String[]{"README", "a_b", "x.y_z", "sub/none.txt"}) {
                try {
                    dir.getFile(missing);
                    fail(missing);
                } catch (FileNotFoundException expected) {
                    // used to be StringIndexOutOfBoundsException for names without '.' or with '_' after it
                }
            }
        }
    }

    @Test
    public void testNestedCaseInsensitiveLookupInFolder() throws Exception {
        final File folder = tmp.newFolder("prod2");
        final Path nested = folder.toPath().resolve("Sub").resolve("Dir");
        Files.createDirectories(nested);
        Files.write(nested.resolve("Image.TIF"), new byte[]{1});
        try (VirtualDirEx dir = VirtualDirEx.build(folder.toPath())) {
            dir.listAll();
            final File f = dir.getFile("sub/dir/image.tif");
            assertTrue(f.isFile());
        }
    }
}
