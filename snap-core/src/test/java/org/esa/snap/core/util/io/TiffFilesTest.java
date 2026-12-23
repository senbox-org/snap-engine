package org.esa.snap.core.util.io;

import com.bc.ceres.annotation.STTM;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class TiffFilesTest {

    private static final int SIZE = 16;
    private static final int ROWS_PER_STRIP = 4;
    private static final int DATA = 1000;

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    /** an uncompressed 8-bit image of four strips, its data at the end of the file */
    private static byte[] tiff(final ByteOrder order) {
        final int strips = SIZE / ROWS_PER_STRIP;
        final int stripBytes = SIZE * ROWS_PER_STRIP;
        final ByteBuffer b = ByteBuffer.allocate(DATA + strips * stripBytes).order(order);
        b.put((byte) (order == ByteOrder.LITTLE_ENDIAN ? 'I' : 'M')).put(b.get(0)).putShort((short) 42).putInt(8);
        final int[][] entries = {
                {256, 4, 1, SIZE}, {257, 4, 1, SIZE}, {258, 4, 1, 8}, {259, 4, 1, 1}, {262, 4, 1, 1},
                {273, 4, strips, 500}, {277, 4, 1, 1}, {278, 4, 1, ROWS_PER_STRIP}, {279, 4, strips, 600}};
        b.putShort((short) entries.length);
        for (int[] e : entries) {
            b.putShort((short) e[0]).putShort((short) e[1]).putInt(e[2]).putInt(e[3]);
        }
        b.putInt(0);
        for (int i = 0; i < strips; i++) {
            b.putInt(500 + 4 * i, DATA + i * stripBytes);
            b.putInt(600 + 4 * i, stripBytes);
        }
        return b.array();
    }

    @Test
    @STTM("SNAP-4411")
    public void completeFileIsAccepted() throws Exception {
        for (ByteOrder order : new ByteOrder[]{ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN}) {
            final File file = new File(folder.getRoot(), "good.tif");
            Files.write(file.toPath(), tiff(order));
            assertEquals(file.length(), TiffFiles.dataEnd(file));
            TiffFiles.checkComplete(file);
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void fileWithMissingDataIsRefused() throws Exception {
        final byte[] all = tiff(ByteOrder.LITTLE_ENDIAN);
        for (int length : new int[]{all.length - 1, DATA + 10, DATA, 300}) {
            final File file = new File(folder.getRoot(), "cut.tif");
            Files.write(file.toPath(), Arrays.copyOf(all, length));
            assertThrows("" + length, IOException.class, () -> TiffFiles.checkComplete(file));
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void tiffIsKnownByItsName() {
        assertTrue(TiffFiles.isTiffName(new File("a.tif")));
        assertTrue(TiffFiles.isTiffName(new File("a.TIFF")));
        assertFalse(TiffFiles.isTiffName(new File("a.zip")));
        assertFalse(TiffFiles.isTiffName(new File("tif")));
    }
}
