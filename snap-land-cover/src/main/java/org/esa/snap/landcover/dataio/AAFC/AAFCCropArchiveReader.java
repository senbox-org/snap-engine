/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package org.esa.snap.landcover.dataio.AAFC;

import org.esa.snap.core.dataio.ProductReaderPlugIn;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.util.io.FileUtils;
import org.esa.snap.dataio.geotiff.GeoTiffImageReader;
import org.esa.snap.dataio.geotiff.GeoTiffProductReader;

import java.io.File;
import java.io.IOException;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Reads the crop map of an annual crop inventory archive. From 2025 an archive holds two GeoTIFFs, and the plain
 * reader takes the first one, which is not the crop map but its confidence (aci_2025_ab_confidence_v1.tif).
 */
class AAFCCropArchiveReader extends GeoTiffProductReader {

    private GeoTiffImageReader imageReader;

    AAFCCropArchiveReader(final ProductReaderPlugIn plugIn) {
        super(plugIn);
    }

    @Override
    protected Product readProductNodesImpl() throws IOException {
        final File file = new File(getInput().toString());
        final String entry = file.getName().toLowerCase(Locale.ROOT).endsWith(".zip") ? findCropMap(file) : null;
        if (entry == null) {
            return super.readProductNodesImpl();
        }
        boolean success = false;
        try {
            imageReader = GeoTiffImageReader.buildGeoTiffImageReader(file.toPath(), entry);
            final Product product = readProduct(imageReader, FileUtils.getFilenameWithoutExtension(file));
            product.setFileLocation(file);
            success = true;
            return product;
        } catch (IOException | RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e);
        } finally {
            if (!success) {
                closeImageReader();
            }
        }
    }

    /** @return the crop map entry if the archive also holds a confidence raster, else null */
    static String findCropMap(final File archive) throws IOException {
        String cropMap = null;
        boolean hasConfidence = false;
        try (ZipFile zip = new ZipFile(archive)) {
            for (ZipEntry e : (Iterable<ZipEntry>) zip.stream().map(ZipEntry.class::cast)::iterator) {
                final String name = e.getName().toLowerCase(Locale.ROOT);
                if (!name.endsWith(".tif") && !name.endsWith(".tiff")) {
                    continue;
                }
                if (name.substring(name.lastIndexOf('/') + 1).contains("confidence")) {
                    hasConfidence = true;
                } else if (cropMap == null) {
                    cropMap = e.getName();
                }
            }
        }
        if (hasConfidence && cropMap == null) {
            throw new IOException("No crop map in " + archive + ", only its confidence raster");
        }
        return hasConfidence ? cropMap : null;
    }

    @Override
    public void close() throws IOException {
        closeImageReader();
        super.close();
    }

    private void closeImageReader() {
        if (imageReader != null) {
            imageReader.close();
            imageReader = null;
        }
    }
}
