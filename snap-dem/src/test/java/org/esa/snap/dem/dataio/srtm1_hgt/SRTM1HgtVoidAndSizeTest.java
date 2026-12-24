package org.esa.snap.dem.dataio.srtm1_hgt;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class SRTM1HgtVoidAndSizeTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    @STTM("SNAP-4411")
    public void voidsAreNoData() throws Exception {
        final SRTM1HgtElevationModel model =
                new SRTM1HgtElevationModel(new SRTM1HgtElevationModelDescriptor(), Resampling.NEAREST_NEIGHBOUR);
        try {
            // without a geocoding no geoid is added
            final Product product = new Product("t", "t", 3, 1);
            final Band band = product.addBand("elevation", ProductData.TYPE_INT16);
            band.setData(ProductData.createInstance(new short[]{100, -32768, 200}));
            final SRTM1HgtElevationTile tile = new SRTM1HgtElevationTile(model, product);
            assertEquals(100f, tile.getSample(0, 0), 0f);
            assertEquals("a void must not be a height of -32768 m", model.getDescriptor().getNoDataValue(),
                         tile.getSample(1, 0), 0f);
            assertEquals(200f, tile.getSample(2, 0), 0f);
            tile.dispose();
        } finally {
            model.dispose();
        }
    }

    private File file(final String name, final long length) throws IOException {
        final File file = new File(folder.getRoot(), name);
        try (RandomAccessFile f = new RandomAccessFile(file, "rw")) {
            f.setLength(length);
        }
        return file;
    }

    @Test
    @STTM("SNAP-4411")
    public void onlyACompleteOneArcSecondFileStandsInForTheTile() throws Exception {
        final File zip = new File(folder.getRoot(), "N45E015.SRTMGL1.hgt.zip");
        for (long length : new long[]{0, 1000, 2L * 1201 * 1201, 2L * 3601 * 3601 - 2}) {
            file("N45E015.hgt", length);
            assertFalse("" + length, new SRTM1HgtFile(null, zip, null).findLocalFile());
        }
        file("N45E015.hgt", 2L * 3601 * 3601);
        assertTrue(new SRTM1HgtFile(null, zip, null).findLocalFile());
    }

    @Test
    @STTM("SNAP-4411")
    public void tileOfAnotherResolutionIsRefused() {
        final Product product = new Product("t", "t", 1200, 1200);
        assertThrows(IOException.class, () -> new SRTM1HgtFile(null, new File(folder.getRoot(), "N45E015.SRTMGL1.hgt.zip"),
                                                               null).createTile(product));
    }

    @Test
    @STTM("SNAP-4411")
    public void readerRefusesATruncatedFile() throws Exception {
        final File file = file("N45E016.hgt", 2L * 3601 * 3000);
        final IOException e = assertThrows(IOException.class,
                () -> new SRTMHGTReaderPlugIn().createReaderInstance().readProductNodes(file, null));
        assertTrue(e.getMessage(), e.getMessage().contains("complete"));
        assertTrue("the file must be closed", file.delete());
    }
}
