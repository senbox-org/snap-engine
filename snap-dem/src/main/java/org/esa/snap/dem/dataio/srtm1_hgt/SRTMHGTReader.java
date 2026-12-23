/*
 * Copyright (C) 2015 by Array Systems Computing Inc. http://www.array.ca
 *
 * This program is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the Free
 * Software Foundation; either version 3 of the License, or (at your option)
 * any later version.
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for
 * more details.
 *
 * You should have received a copy of the GNU General Public License along
 * with this program; if not, see http://www.gnu.org/licenses/
 */
package org.esa.snap.dem.dataio.srtm1_hgt;

import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.dataio.AbstractProductReader;
import org.esa.snap.core.dataio.ProductReaderPlugIn;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.core.util.io.FileUtils;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;

import javax.imageio.stream.FileImageInputStream;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The product reader for SRTM HGT files.
 */
public class SRTMHGTReader extends AbstractProductReader {

    /** Value of voids in HGT files. The SRTM 1Sec DEM model uses its own no-data value (S1TBX-925). */
    public static final int HGT_VOID_VALUE = -32768;

    private ZipFile zipFile;
    private ImageInputStream imageInputStream = null;
    private int sourceRasterWidth = SRTM1HgtElevationModelDescriptor.PIXEL_RES + 1;

    /**
     * Constructs a new abstract product reader.
     *
     * @param readerPlugIn the reader plug-in which created this reader, can be <code>null</code> for internal reader
     *                     implementations
     */
    public SRTMHGTReader(final ProductReaderPlugIn readerPlugIn) {
        super(readerPlugIn);
    }

    /**
     * Provides an implementation of the <code>readProductNodes</code> interface method. Clients implementing this
     * method can be sure that the input object and eventually the subset information has already been set.
     * <p>
     * <p>This method is called as a last step in the <code>readProductNodes(input, subsetInfo)</code> method.
     *
     * @throws IOException if an I/O error occurs
     */
    @Override
    protected Product readProductNodesImpl() throws IOException {

        final Path inputPath = ReaderUtils.getPathFromInput(getInput());
        try {
            if (inputPath == null) {
                throw new IOException("Unable to read hgt file " + getInput());
            }

            final String inputFileName = inputPath.getFileName().toString();
            final String ext = FileUtils.getExtension(inputFileName);
            final long hgtByteLength;
            if (".zip".equalsIgnoreCase(ext)) {
                zipFile = new ZipFile(inputPath.toFile(), ZipFile.OPEN_READ);
                ZipEntry hgtEntry = null;
                final Enumeration<? extends ZipEntry> entries = zipFile.entries();
                while (entries.hasMoreElements()) {
                    final ZipEntry zipEntry = entries.nextElement();
                    final String name = zipEntry.getName().toLowerCase();
                    if (name.endsWith(".hgt")) {
                        hgtEntry = zipEntry;
                        break;
                    }
                }
                if (hgtEntry == null) {
                    throw new IOException("No .hgt entry found in zip file: " + inputPath);
                }
                hgtByteLength = hgtEntry.getSize();
                final InputStream inputStream = zipFile.getInputStream(hgtEntry);
                imageInputStream = new MemoryCacheImageInputStream(inputStream);
                imageInputStream.setByteOrder(ByteOrder.BIG_ENDIAN);
            } else {
                final File hgtFile = inputPath.toFile();
                hgtByteLength = hgtFile.length();
                imageInputStream = new FileImageInputStream(hgtFile);
                imageInputStream.setByteOrder(ByteOrder.BIG_ENDIAN);
            }

            final int samplesPerSide = inferSamplesPerSide(hgtByteLength);
            sourceRasterWidth = samplesPerSide;
            final int width = samplesPerSide - 1;
            final int height = samplesPerSide - 1;

            final Product product = new Product(inputFileName, "HGT", width, height);

            final Band band = new Band("elevation", ProductData.TYPE_INT16, width, height);
            band.setUnit(Unit.METERS);
            band.setNoDataValue(HGT_VOID_VALUE);
            band.setNoDataValueUsed(true);
            product.addBand(band);

            addGeoCoding(product, inputPath.toFile());

            product.setProductReader(this);
            product.setFileLocation(inputPath.toFile());
            product.setModified(false);

            return product;
        } catch (IOException | RuntimeException e) {
            try {
                close();
            } catch (IOException ignored) {
            }
            throw e;
        }
    }

    private static int inferSamplesPerSide(final long byteLength) throws IOException {
        if (byteLength == 1201L * 1201L * 2L) {
            return 1201;
        }
        final int samples = SRTM1HgtElevationModelDescriptor.PIXEL_RES + 1; // 3601 for 1-arcsec SRTM
        if (byteLength >= 0 && byteLength != 2L * samples * samples) {   // -1: not given by the zip entry
            throw new IOException("Not a complete 1 or 3 arc-second HGT file: " + byteLength + " bytes");
        }
        return samples;
    }

    private static void addGeoCoding(final Product product, final File inputFile) throws IOException {

        final SRTM1HgtFileInfo info = SRTM1HgtFileInfo.create(inputFile);
        final float northing = info.getNorthing();
        final float easting = info.getEasting();

        float[] lat = new float[]{northing + 1, northing + 1, northing, northing};
        float[] lon = new float[]{easting, easting + 1, easting, easting + 1};

        ReaderUtils.addGeoCoding(product, lat, lon);
    }

    @Override
    public void close() throws IOException {
        IOException first = null;
        try {
            if (imageInputStream != null) {
                imageInputStream.close();
                imageInputStream = null;
            }
        } catch (IOException e) {
            first = e;
        } finally {
            try {
                if (zipFile != null) {
                    zipFile.close();
                    zipFile = null;
                }
            } catch (IOException e) {
                if (first == null) {
                    first = e;
                }
            } finally {
                super.close();
            }
        }
        if (first != null) {
            throw first;
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    protected synchronized void readBandRasterDataImpl(int sourceOffsetX, int sourceOffsetY, int sourceWidth, int sourceHeight,
                                          int sourceStepX, int sourceStepY, Band destBand, int destOffsetX,
                                          int destOffsetY, int destWidth, int destHeight, ProductData destBuffer,
                                          ProgressMonitor pm) throws IOException {
        if (imageInputStream == null) {
            throw new IOException("SRTM HGT reader is closed or uninitialized");
        }
        final int sourceMaxX = sourceOffsetX + sourceWidth;
        final int sourceMaxY = sourceOffsetY + sourceHeight;
        final int stride = this.sourceRasterWidth;

        final int elemSize = destBuffer.getElemSize();
        int destPos = 0;

        for (int sourceY = sourceOffsetY; sourceY < sourceMaxY; sourceY += sourceStepY) {
            if (pm != null && pm.isCanceled()) {
                throw new java.util.concurrent.CancellationException("SRTM HGT read canceled");
            }
            final long sourcePosY = (long) sourceY * stride;
            if (sourceStepX == 1) {
                imageInputStream.seek(elemSize * (sourcePosY + sourceOffsetX));
                destBuffer.readFrom(destPos, destWidth, imageInputStream);
                destPos += destWidth;
            } else {
                for (int sourceX = sourceOffsetX; sourceX < sourceMaxX; sourceX += sourceStepX) {
                    imageInputStream.seek(elemSize * (sourcePosY + sourceX));
                    destBuffer.readFrom(destPos, 1, imageInputStream);
                    destPos++;
                }
            }
        }
    }
}