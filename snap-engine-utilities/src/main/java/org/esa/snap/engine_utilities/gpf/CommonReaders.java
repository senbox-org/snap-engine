package org.esa.snap.engine_utilities.gpf;

import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.dataio.ProductIOPlugInManager;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.dataio.ProductReaderPlugIn;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.util.SystemUtils;

import java.io.File;
import java.io.IOException;
import java.util.Iterator;
import java.util.Locale;

/**
 * Optimize getting readers for common data products
 */
public class CommonReaders {

    private static final String COSMO_GDAL = "CosmoSkymedGDAL";
    private static final String SENTINEL1_COG = "SENTINEL-1 COG";

    private static ProductReaderPlugIn getReaderPlugIn(final String format) {
        final ProductIOPlugInManager registry = ProductIOPlugInManager.getInstance();
        final Iterator<ProductReaderPlugIn> itr = registry.getReaderPlugIns(format);
        return itr != null && itr.hasNext() ? itr.next() : null;
    }

    private static boolean isRegistered(final String format) {
        return getReaderPlugIn(format) != null;
    }

    /**
     * Reads a product with the reader chosen from its file name, and with {@link ProductIO#readProduct(File)} when no
     * reader is chosen or the chosen one fails.
     */
    public static Product readProduct(final File file) throws IOException {
        Product product = null;
        try {
            product = CommonReaders.readCommonProductReader(file);
        } catch (IOException | RuntimeException e) {
            SystemUtils.LOG.fine("Common reader failed for " + file + ", trying all readers: " + e.getMessage());
        }
        if(product == null) {
            product = ProductIO.readProduct(file);
        }
        return product;
    }

    /**
     * Quickly return the product read by the right reader without testing many readers
     *
     * @param file input file
     * @return the product, or null if no reader is chosen from the file name
     * @throws java.io.IOException if can't be read
     */
    public static Product readCommonProductReader(final File file) throws IOException {
        final String format = findFormat(file.getName().toLowerCase(Locale.ROOT), true);
        if (format == null) {
            return null;
        }
        return read(file, getReaderPlugIn(format));
    }

    private static Product read(final File file, final ProductReaderPlugIn selectedPlugIn) throws IOException {
        if(selectedPlugIn == null)
            return null;
        final ProductReader productReader = selectedPlugIn.createReaderInstance();
        if (productReader == null) {
            return null;
        }
        try {
            return productReader.readProductNodes(file, null);
        } catch (IOException | RuntimeException e) {
            productReader.close();
            throw e;
        }
    }

    /**
     * Quickly return the product format without testing many readers
     *
     * @param file input file
     * @return the product format or null
     */
    public static String findCommonProductFormat(final File file) {
        return findFormat(file.getName().toLowerCase(Locale.ROOT), false);
    }

    /**
     * The one place where file names are mapped to formats, for both {@link #readCommonProductReader(File)} and
     * {@link #findCommonProductFormat(File)}.
     *
     * @param filename     lower-case file name
     * @param includeImage also map png images
     */
    static String findFormat(final String filename, final boolean includeImage) {
        if (filename.endsWith(".dim")) {
            return "BEAM-DIMAP";
        } else if (filename.endsWith(".n1") || filename.endsWith(".e1") || filename.endsWith(".e2")) {
            return "ENVISAT";
        } else if ((filename.startsWith("tsx") || filename.startsWith("tdx")) && filename.endsWith(".xml")) {
            return "TerraSarX";
        } else if (filename.equals("product.xml")) {
            return "RADARSAT-2";
        } else if (filename.endsWith(".attribs.xml")) {
            if (isCosmoSkyMed(filename) && isRegistered(COSMO_GDAL)) {
                return COSMO_GDAL;
            }
        } else if (filename.endsWith(".tif") || filename.endsWith(".tiff")) {
            // COSMO-SkyMed CSK/CSG GeoTIFF products carry their metadata in a
            // sidecar .attribs.xml - they must go through the COSMO-specific
            // reader, not the generic GeoTIFF reader, to get a populated
            // metadata root (start/end times, orbit vectors, etc.). Without that
            // reader (no GDAL), the generic GeoTIFF reader still reads the image.
            if (isCosmoSkyMed(filename) && isRegistered(COSMO_GDAL)) {
                return COSMO_GDAL;
            }
            return "GeoTIFF";
        } else if (filename.endsWith(".dbl")) {
            return "SMOS-DBL";
        } else if (filename.endsWith(".zip")) {
            if (filename.startsWith("asa")) {
                return "ENVISAT";
            } else if (filename.startsWith("s1")) {
                if(filename.contains("_eta_")) {
                    return "SENTINEL-1 ETAD";
                }
                if (isSentinel1COG(filename)) {
                    // COG products belong to the GDAL-based reader: their tiffs can be ZSTD compressed, which the
                    // SENTINEL-1 reader cannot decode, and its plug-in declines them. Without that reader no format
                    // is named and the caller's search over all readers decides, as for an unzipped COG product.
                    return isRegistered(SENTINEL1_COG) ? SENTINEL1_COG : null;
                }
                return "SENTINEL-1";
            } else if (filename.startsWith("rs2")) {
                return "RADARSAT-2";
            }
        } else if (includeImage && filename.endsWith(".png")) {
            return "PNG";
        }
        return null;
    }

    /** CSG_..., CSK_... and the first-generation CSKS1_ ... CSKS4_ names */
    static boolean isCosmoSkyMed(final String lowerCaseName) {
        return lowerCaseName.startsWith("csk") || lowerCaseName.startsWith("csg_");
    }

    /** Sentinel-1 GRD products in cloud-optimised GeoTIFF, named ..._GRDH_..._COG.SAFE.zip */
    static boolean isSentinel1COG(final String lowerCaseName) {
        return lowerCaseName.contains("_grd") && lowerCaseName.contains("_cog");
    }

    /**
     * Quickly return the product reader without testing many readers
     *
     * @param file input file
     * @return the product reader or null
     */
    public static ProductReader findCommonProductReader(final File file) {
        final String format = findCommonProductFormat(file);
        if (format != null) {
            return ProductIO.getProductReader(format);
        }
        return null;
    }
}
