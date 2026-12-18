package org.esa.snap.dem.dataio.cdem;

import org.esa.snap.core.dataop.resamp.Resampling;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class CDEMFolderDownloadTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private static final class StubModel extends CDEMElevationModel {
        List<String> listing = Arrays.asList("a.zip", "b.zip");
        final Set<String> failing = new HashSet<>();
        final List<String> downloaded = new ArrayList<>();

        StubModel() {
            super(new CDEMElevationModelDescriptor(), Resampling.NEAREST_NEIGHBOUR);
        }

        @Override
        List<String> listRemoteFiles(final String folder) {
            return listing;
        }

        @Override
        boolean downloadRemoteFile(final String folder, final File localFile) throws IOException {
            downloaded.add(localFile.getName());
            if (failing.contains(localFile.getName())) {
                return false;
            }
            Files.createDirectories(localFile.getParentFile().toPath());
            Files.write(localFile.toPath(), new byte[]{1});
            return true;
        }
    }

    @Test
    public void completeFolderIsMarkedAndFilesOnDiskAreNotDownloadedAgain() throws Exception {
        final File folder = temporaryFolder.newFolder("021");
        Files.write(new File(folder, "a.zip").toPath(), new byte[]{1});
        final StubModel model = new StubModel();
        try {
            model.download("021", folder);
            assertEquals(Collections.singletonList("b.zip"), model.downloaded);
            assertTrue(CDEMElevationModel.isFolderComplete(folder));
        } finally {
            model.dispose();
        }
    }

    @Test
    public void partlyFailedDownloadIsNotMarkedAndIsResumedWithOnlyTheMissingFiles() throws Exception {
        final File folder = new File(temporaryFolder.getRoot(), "031");
        final StubModel model = new StubModel();
        try {
            model.failing.add("b.zip");
            model.download("031", folder);
            assertFalse("a folder with a missing sheet must not be marked complete",
                        CDEMElevationModel.isFolderComplete(folder));

            model.failing.clear();
            model.downloaded.clear();
            model.download("031", folder);
            assertEquals(Collections.singletonList("b.zip"), model.downloaded);
            assertTrue(CDEMElevationModel.isFolderComplete(folder));
        } finally {
            model.dispose();
        }
    }

    @Test
    public void unreadableListingLeavesFolderUnmarked() throws Exception {
        final File folder = temporaryFolder.newFolder("041");
        final StubModel model = new StubModel();
        try {
            model.listing = Collections.emptyList();
            model.download("041", folder);
            assertTrue(model.downloaded.isEmpty());
            assertFalse(CDEMElevationModel.isFolderComplete(folder));
        } finally {
            model.dispose();
        }
    }
}
