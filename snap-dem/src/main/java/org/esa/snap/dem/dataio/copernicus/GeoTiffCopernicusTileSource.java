package org.esa.snap.dem.dataio.copernicus;

import org.esa.snap.dataio.geotiff.GeoTiffImageReader;

import java.awt.image.Raster;
import java.io.File;
import java.io.IOException;


public final class GeoTiffCopernicusTileSource implements CopernicusTileSource {


    private final GeoTiffImageReader reader;
    private final int width;
    private final int height;
    private final int preferredBlockHeight;


    public GeoTiffCopernicusTileSource(final File file) throws IOException {
        GeoTiffImageReader opened = null;
        try {
            opened = new GeoTiffImageReader(file);
            width = opened.getImageWidth();
            height = opened.getImageHeight();
            final int tileHeight = opened.getTileHeight();
            // A reader reporting 0 or 1 row is telling us it does not know the layout - a strip-per-row
            // file reports 1, and GeoTiffImageReader.computePreferredTiling treats tileHeight <= 1 as
            // bad tiling too. Passing that on would be worse than saying nothing: every block height is
            // a whole multiple of 1, so alignment silently becomes a no-op and unaligned reads get
            // through. Fall back to the contract's "report the full image height".
            preferredBlockHeight = tileHeight > 1 ? Math.min(tileHeight, height) : height;
            reader = opened;
            opened = null;
        } catch (IllegalStateException e) {
            throw new IOException("Unable to open GeoTIFF " + file + ": " + e.getMessage(), e);
        } finally {
            if (opened != null) {
                opened.close();
            }
        }
    }

    @Override
    public int getWidth() {
        return width;
    }

    @Override
    public int getHeight() {
        return height;
    }

    @Override
    public int getPreferredBlockHeight() {
        return preferredBlockHeight;
    }

    @Override
    public float[] readRows(final int y, final int rowCount) throws IOException {
        final Raster raster;
        try {
            raster = reader.readRect(false, 0, y, 1, 1, 0, y, width, rowCount);
        } catch (IllegalStateException e) {
            throw new IOException("Unable to read rows " + y + ".." + (y + rowCount - 1) + ": " + e.getMessage(), e);
        }
        final float[] samples = new float[width * rowCount];
        raster.getSamples(raster.getMinX(), raster.getMinY(), width, rowCount, 0, samples);
        return samples;
    }

    @Override
    public void close() {
        reader.close();
    }
}
