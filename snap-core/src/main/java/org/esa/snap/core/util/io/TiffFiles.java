package org.esa.snap.core.util.io;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.util.Locale;

/**
 * Checks of TIFF files that the GeoTIFF readers do not make: a file cut short opens without an error, as its header
 * comes first, and the readers return zeros for the missing part.
 */
public final class TiffFiles {

    private TiffFiles() {
    }

    /** @return true if the name of the file ends with .tif or .tiff */
    public static boolean isTiffName(final File file) {
        final String name = file.getName().toLowerCase(Locale.ROOT);
        return name.endsWith(".tif") || name.endsWith(".tiff");
    }

    /**
     * Checks that the file holds all data of its first image. Reads only the header.
     *
     * @throws IOException if the file is cut short, its header is damaged or it is not a TIFF
     */
    public static void checkComplete(final File file) throws IOException {
        final long end = dataEnd(file);
        if (end > file.length()) {
            throw new IOException(file + " is incomplete: its data ends at byte " + end
                                          + ", the file has " + file.length());
        }
    }

    /**
     * @return where the data of the first image of a TIFF or BigTIFF ends (offset + byte count of its last strip or
     * tile), or 0 if the file has no strip or tile offsets
     */
    public static long dataEnd(final File file) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r");
             FileChannel channel = raf.getChannel()) {
            final ByteBuffer header = read(channel, 0, 16);
            final short order = header.getShort(0);
            if (order == 0x4949) {
                header.order(ByteOrder.LITTLE_ENDIAN);
            } else if (order != 0x4D4D) {
                throw new IOException(file + " is not a TIFF file");
            }
            final boolean big = header.getShort(2) == 43;
            long ifd = big ? header.getLong(8) : header.getInt(4) & 0xFFFFFFFFL;
            final int countSize = big ? 8 : 2;
            final int entrySize = big ? 20 : 12;
            final ByteBuffer countBuf = read(channel, ifd, countSize).order(header.order());
            final long n = big ? countBuf.getLong(0) : countBuf.getShort(0) & 0xFFFF;
            if (n < 0 || n > file.length() / entrySize) {
                throw new IOException(file + " has a damaged TIFF header: " + n + " tags");
            }
            final ByteBuffer entries = read(channel, ifd + countSize, n * entrySize).order(header.order());
            long[] offsets = null;
            long[] counts = null;
            for (int i = 0; i < n; i++) {
                final int tag = entries.getShort(i * entrySize) & 0xFFFF;
                if (tag == 273 || tag == 324) {
                    offsets = values(channel, entries, i * entrySize, big);
                } else if (tag == 279 || tag == 325) {
                    counts = values(channel, entries, i * entrySize, big);
                }
            }
            long end = 0;
            if (offsets != null && counts != null) {
                for (int i = 0; i < Math.min(offsets.length, counts.length); i++) {
                    if (offsets[i] < 0 || counts[i] < 0 || offsets[i] + counts[i] < 0) {
                        throw new IOException(file + " has a damaged TIFF header: wrong data offset");
                    }
                    end = Math.max(end, offsets[i] + counts[i]);
                }
            }
            return end;
        } catch (BufferUnderflowException | IndexOutOfBoundsException e) {
            throw new IOException(file + " has a damaged TIFF header", e);
        }
    }

    private static long[] values(final FileChannel channel, final ByteBuffer entries,
                                 final int pos, final boolean big) throws IOException {
        final int type = entries.getShort(pos + 2) & 0xFFFF;
        final long count = big ? entries.getLong(pos + 4) : entries.getInt(pos + 4) & 0xFFFFFFFFL;
        final int size = type == 3 ? 2 : type == 16 ? 8 : 4;   // SHORT, LONG8, else LONG
        final int inline = big ? 8 : 4;
        final int valuePos = pos + (big ? 12 : 8);
        if (count < 0 || count > Integer.MAX_VALUE / size) {
            throw new IOException("TIFF tag with " + count + " values");
        }
        final ByteBuffer buf;
        if (count * size <= inline) {
            buf = entries.duplicate().order(entries.order());
            buf.position(valuePos);
        } else {
            final long offset = big ? entries.getLong(valuePos) : entries.getInt(valuePos) & 0xFFFFFFFFL;
            buf = read(channel, offset, count * size).order(entries.order());
        }
        final long[] values = new long[(int) count];
        for (int i = 0; i < count; i++) {
            values[i] = size == 2 ? buf.getShort() & 0xFFFF : size == 8 ? buf.getLong() : buf.getInt() & 0xFFFFFFFFL;
        }
        return values;
    }

    private static ByteBuffer read(final FileChannel channel, final long position,
                                            final long length) throws IOException {
        // checked before anything is allocated: a damaged header may give any position and length
        if (position < 0 || length > Integer.MAX_VALUE || length > channel.size() - position) {
            throw new IOException("TIFF header cut short or damaged");
        }
        final ByteBuffer buf = ByteBuffer.allocate((int) length);
        while (buf.hasRemaining()) {
            if (channel.read(buf, position + buf.position()) < 0) {
                throw new IOException("TIFF header cut short");
            }
        }
        buf.flip();
        return buf;
    }
}
