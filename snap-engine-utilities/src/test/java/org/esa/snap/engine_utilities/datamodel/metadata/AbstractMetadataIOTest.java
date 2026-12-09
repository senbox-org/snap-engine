package org.esa.snap.engine_utilities.datamodel.metadata;

import org.esa.snap.core.datamodel.MetadataAttribute;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.*;

public class AbstractMetadataIOTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void testSaveLoadRoundTrip() throws Exception {
        final Product product = TestUtils.createProduct("SLC", 20, 20);
        final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(product);
        abs.setAttributeString(AbstractMetadata.MISSION, "SENTINEL-1A");
        abs.setAttributeDouble(AbstractMetadata.range_spacing, 2.33);
        abs.setAttributeInt(AbstractMetadata.num_output_lines, 20);
        final MetadataAttribute array = new MetadataAttribute("weights", ProductData.TYPE_FLOAT64, 3);
        array.getData().setElems(new double[]{1.5, 2.5, 3.5});
        abs.addAttribute(array);

        final File file = new File(tmp.getRoot(), "metadata.xml");
        AbstractMetadataIO.Save(product, abs, file);

        final Product loaded = new Product("p", "SLC", 20, 20);
        final MetadataElement absLoaded = AbstractMetadata.addAbstractedMetadataHeader(loaded.getMetadataRoot());
        assertTrue(AbstractMetadataIO.Load(loaded, absLoaded, file));

        assertEquals("SENTINEL-1A", absLoaded.getAttributeString(AbstractMetadata.MISSION));
        assertEquals(2.33, absLoaded.getAttributeDouble(AbstractMetadata.range_spacing), 1e-12);
        assertEquals(20, absLoaded.getAttributeInt(AbstractMetadata.num_output_lines));
        assertEquals(abs.getAttributeUTC(AbstractMetadata.first_line_time).getMJD(),
                     absLoaded.getAttributeUTC(AbstractMetadata.first_line_time).getMJD(), 1e-11);
        // arrays used to throw NumberFormatException ("1.5,2.5,3.5") and abort the whole load
        final MetadataAttribute loadedArray = absLoaded.getAttribute("weights");
        assertNotNull(loadedArray);
        assertEquals(3, loadedArray.getData().getNumElems());
        assertEquals(2.5, loadedArray.getData().getElemDoubleAt(1), 0);
        // tie point grids and geocoding
        assertNotNull(loaded.getTiePointGrid("latitude"));
        assertNotNull(loaded.getSceneGeoCoding());
    }

    @Test
    public void testBadEntriesAreSkipped() throws Exception {
        final File file = new File(tmp.getRoot(), "metadata.xml");
        Files.write(file.toPath(), ("<Metadata><Abstracted_Metadata>"
                + "<attrib name=\"no_type\" value=\"1\"/>"
                + "<attrib name=\"bad_type\" value=\"1\" type=\"x\"/>"
                + "<attrib name=\"bad_value\" value=\"abc\" type=\"" + ProductData.TYPE_FLOAT64 + "\"/>"
                + "<attrib name=\"big_int\" value=\"1.0\" type=\"" + ProductData.TYPE_INT32 + "\"/>"
                + "<attrib name=\"good\" value=\"7.5\" type=\"" + ProductData.TYPE_FLOAT64 + "\"/>"
                + "</Abstracted_Metadata></Metadata>").getBytes(StandardCharsets.UTF_8));
        final Product product = new Product("p", "t", 4, 4);
        final MetadataElement abs = new MetadataElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        assertTrue(AbstractMetadataIO.Load(product, abs, file));
        assertEquals(7.5, abs.getAttributeDouble("good"), 0);   // reached despite the bad entries before it
        assertEquals(1, abs.getAttributeInt("big_int"));
        assertFalse(abs.containsAttribute("no_type"));
    }

    @Test
    public void testOriginalMetadataGoesToItsOwnRoot() throws Exception {
        final File file = new File(tmp.getRoot(), "metadata.xml");
        Files.write(file.toPath(), ("<Metadata>"
                + "<Abstracted_Metadata><attrib name=\"PRODUCT\" value=\"ABS\" type=\"" + ProductData.TYPE_ASCII + "\"/></Abstracted_Metadata>"
                + "<Original_Product_Metadata><attrib name=\"PRODUCT\" value=\"ORIG\" type=\"" + ProductData.TYPE_ASCII + "\"/></Original_Product_Metadata>"
                + "</Metadata>").getBytes(StandardCharsets.UTF_8));
        final Product product = new Product("p", "t", 4, 4);
        final MetadataElement abs = new MetadataElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        AbstractMetadataIO.Load(product, abs, file);
        assertEquals("ABS", abs.getAttributeString("PRODUCT"));
        assertEquals("ORIG", AbstractMetadata.getOriginalProductMetadata(product).getAttributeString("PRODUCT"));
    }

    /** a file saved from the metadata root, loaded into the abstracted metadata (generic/ImageIO/PolSARPro readers) */
    @Test
    public void testNestedOriginalMetadataIsNotNestedTwice() throws Exception {
        final File file = new File(tmp.getRoot(), "metadata.xml");
        Files.write(file.toPath(), ("<Metadata>"
                + "<Abstracted_Metadata><attrib name=\"PRODUCT\" value=\"ABS\" type=\"" + ProductData.TYPE_ASCII + "\"/></Abstracted_Metadata>"
                + "<Original_Product_Metadata><Original_Product_Metadata><annotation><attrib name=\"x\" value=\"1\" type=\"" + ProductData.TYPE_ASCII + "\"/></annotation></Original_Product_Metadata></Original_Product_Metadata>"
                + "</Metadata>").getBytes(StandardCharsets.UTF_8));
        final Product product = new Product("p", "t", 4, 4);
        final MetadataElement abs = new MetadataElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        AbstractMetadataIO.Load(product, abs, file);
        final MetadataElement orig = AbstractMetadata.getOriginalProductMetadata(product);
        assertNotNull(orig.getElement("annotation"));
        assertNull(orig.getElement(AbstractMetadata.ORIGINAL_PRODUCT_METADATA));
    }

    /** microwave-toolbox's calibration tests load a whole metadata file into the product's metadata root */
    @Test
    public void testLoadIntoTheMetadataRoot() throws Exception {
        final File file = new File(tmp.getRoot(), "metadata.xml");
        Files.write(file.toPath(), ("<Metadata>"
                + "<Abstracted_Metadata><Abstracted_Metadata><attrib name=\"PRODUCT\" value=\"ABS\" type=\"" + ProductData.TYPE_ASCII + "\"/></Abstracted_Metadata></Abstracted_Metadata>"
                + "<Original_Product_Metadata><Original_Product_Metadata><annotation><attrib name=\"x\" value=\"1\" type=\"" + ProductData.TYPE_ASCII + "\"/></annotation></Original_Product_Metadata></Original_Product_Metadata>"
                + "</Metadata>").getBytes(StandardCharsets.UTF_8));
        final Product product = new Product("p", "t", 4, 4);
        AbstractMetadataIO.Load(product, product.getMetadataRoot(), file);
        assertEquals("ABS", AbstractMetadata.getAbstractedMetadata(product).getAttributeString("PRODUCT"));
        assertNotNull(AbstractMetadata.getOriginalProductMetadata(product).getElement("annotation"));
    }
}
