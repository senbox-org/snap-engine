package org.esa.snap.dem.dataio.aster;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.dataop.dem.ElevationModel;
import org.esa.snap.core.dataop.resamp.Resampling;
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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class AsterDamagedBundleTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private ElevationModel createModel() {
        return new AsterElevationModelDescriptor() {
            @Override
            public File getDemInstallDir() {
                return folder.getRoot();
            }
        }.createDem(Resampling.NEAREST_NEIGHBOUR);
    }

    /** ASTER tiles cannot be downloaded: a tile lost with its bundle used to be taken for sea. */
    @Test
    @STTM("SNAP-4411")
    public void tilesOfADamagedBundleAreErrorsOthersAreNoData() throws Exception {
        final byte[] content = "CONTENT".getBytes(StandardCharsets.US_ASCII);
        final CRC32 crc = new CRC32();
        crc.update(content);
        final ZipEntry entry = new ZipEntry("ASTGTM_N45E015.zip");
        entry.setMethod(ZipEntry.STORED);
        entry.setSize(content.length);
        entry.setCrc(crc.getValue());
        final File bundle = folder.newFile("tiles_1.zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(bundle.toPath()))) {
            out.putNextEntry(entry);
            out.write(content);
        }
        final byte[] bytes = Files.readAllBytes(bundle.toPath());
        bytes[new String(bytes, StandardCharsets.ISO_8859_1).indexOf("CONTENT")] ^= 1;
        Files.write(bundle.toPath(), bytes);

        final ElevationModel model = createModel();
        try {
            final IOException e = assertThrows(IOException.class, () -> model.getElevation(new GeoPos(45.5, 15.5)));
            assertTrue(e.getMessage(), e.getMessage().contains("tiles_1.zip"));
            assertEquals(-9999, model.getElevation(new GeoPos(10.5, 15.5)), 0.0);
        } finally {
            model.dispose();
        }
        assertTrue(bundle.exists());
    }
}
