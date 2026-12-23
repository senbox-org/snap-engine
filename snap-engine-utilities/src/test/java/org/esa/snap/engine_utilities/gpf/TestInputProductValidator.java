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
package org.esa.snap.engine_utilities.gpf;

import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.Test;

import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

/**
 * Validates input products using commonly used verifications
 */
public class TestInputProductValidator {

    private final static File inputASAR_WSM = new File(TestUtils.TEST_SAR_UNITTESTS + "ASAR/subset_1_of_ENVISAT-ASA_WSM_1PNPDE20080119_093446_000000852065_00165_30780_2977.dim");

    private static Product createAsarProduct() {
        final Product product = TestUtils.createProduct("ASA_WSM_1P", 20, 20);
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        absRoot.setAttributeString(AbstractMetadata.MISSION, "ENVISAT");
        absRoot.setAttributeString(AbstractMetadata.PRODUCT_TYPE, "ASA_WSM_1P");
        absRoot.setAttributeString(AbstractMetadata.ACQUISITION_MODE, "WSM");
        TestUtils.createBand(product, "Amplitude_VV", 20, 20);
        return product;
    }

    @Test
    public void testNotSentinel1ProductSynthetic() {
        assertNotSentinel1Checks(new InputProductValidator(createAsarProduct()));
    }

    @Test
    public void testNotSentinel1ProductFromFile() throws Exception {
        assumeTrue(inputASAR_WSM + " not found.", inputASAR_WSM.exists());
        final Product sourceProduct = TestUtils.readSourceProduct(inputASAR_WSM);
        try {
            assertNotSentinel1Checks(new InputProductValidator(sourceProduct));
        } finally {
            sourceProduct.dispose();
        }
    }

    private static void assertNotSentinel1Checks(final InputProductValidator validator) {
        assertFalse(validator.isSentinel1Product());
        try {
            validator.checkIfSentinel1Product();
            fail("not a Sentinel-1 product");
        } catch (OperatorException e) {
            assertEquals("Input should be a Sentinel-1 product.", e.getMessage());
        }
        try {
            validator.checkProductType(new String[]{"GRD"});
            fail("GRD is not the product type");
        } catch (OperatorException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("is not a valid product type"));
        }
        // not map projected: must pass silently
        validator.checkIfMapProjected(false);
        try {
            validator.checkIfMapProjected(true);
            fail("product is not map projected");
        } catch (OperatorException e) {
            assertEquals("Source product should be map projected.", e.getMessage());
        }
        try {
            validator.checkIfTOPSARBurstProduct(true);
            fail("not a TOPS burst product");
        } catch (OperatorException e) {
            assertEquals("Source product should be an SLC burst product", e.getMessage());
        }
        try {
            validator.checkAcquisitionMode(new String[]{"IW", "EW"});
            fail("WSM is not IW/EW");
        } catch (OperatorException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("is not a valid acquisition mode"));
        }
    }

    private static Product createComplexProduct(final String... bandNames) {
        final Product product = TestUtils.createProduct("SLC", 4, 4);
        for (String name : bandNames) {
            TestUtils.createBand(product, name, org.esa.snap.core.datamodel.ProductData.TYPE_FLOAT32,
                                 name.startsWith("i_") ? org.esa.snap.engine_utilities.datamodel.Unit.REAL
                                         : org.esa.snap.engine_utilities.datamodel.Unit.IMAGINARY, 4, 4, true);
        }
        return product;
    }

    @Test
    public void testFullPolSLC() {
        final Product quad = createComplexProduct("i_HH", "q_HH", "i_HV", "q_HV", "i_VH", "q_VH", "i_VV", "q_VV");
        assertTrue(new InputProductValidator(quad).isFullPolSLC());
        new InputProductValidator(quad).checkIfQuadPolSLC();

        // a two-date dual-pol stack also has eight complex bands
        final Product dualStack = createComplexProduct("i_HH_mst_01Jan20", "q_HH_mst_01Jan20", "i_HV_mst_01Jan20", "q_HV_mst_01Jan20",
                                                       "i_HH_slv1_13Jan20", "q_HH_slv1_13Jan20", "i_HV_slv1_13Jan20", "q_HV_slv1_13Jan20");
        assertFalse(new InputProductValidator(dualStack).isFullPolSLC());
        try {
            new InputProductValidator(dualStack).checkIfQuadPolSLC();
            fail("dual-pol stack is not full pol");
        } catch (OperatorException expected) {
            // ok
        }
    }

    private static Product createS1BurstProduct(final String burstCount) {
        final Product product = TestUtils.createProduct("SLC", 4, 4);
        AbstractMetadata.getAbstractedMetadata(product).setAttributeString(AbstractMetadata.MISSION, "SENTINEL-1A");
        TestUtils.createBand(product, "i_IW1_VV", 4, 4);
        final MetadataElement orig = AbstractMetadata.addOriginalProductMetadata(product.getMetadataRoot());
        final MetadataElement annotation = new MetadataElement("annotation");
        final MetadataElement file = new MetadataElement("s1a-iw1-slc-vv.xml");
        final MetadataElement prod = new MetadataElement("product");
        final MetadataElement timing = new MetadataElement("swathTiming");
        final MetadataElement bursts = new MetadataElement("burstList");
        if (burstCount != null) {
            bursts.setAttributeString("count", burstCount);
        }
        timing.addElement(bursts);
        prod.addElement(timing);
        file.addElement(prod);
        annotation.addElement(file);
        orig.addElement(annotation);
        return product;
    }

    @Test
    public void testIsDebursted() {
        assertFalse(new InputProductValidator(createS1BurstProduct("9")).isDebursted());
        assertTrue(new InputProductValidator(createS1BurstProduct("0")).isDebursted());
        // a missing count used to throw NumberFormatException / NPE
        assertTrue(new InputProductValidator(createS1BurstProduct(null)).isDebursted());
        try {
            new InputProductValidator(createS1BurstProduct("9")).checkIfTOPSARBurstProduct(false);
            fail("burst product must be debursted first");
        } catch (OperatorException e) {
            assertEquals("Source product should first be deburst.", e.getMessage());
        }
    }

    @Test
    public void testMissingAttributesDoNotThrowIllegalArgument() {
        final Product product = new Product("p", "t", 2, 2);
        product.getMetadataRoot().addElement(new MetadataElement(AbstractMetadata.ABSTRACT_METADATA_ROOT));
        final InputProductValidator validator = new InputProductValidator(product);
        assertFalse(validator.isSentinel1Product());
        assertFalse(validator.isCalibrated());
        try {
            validator.checkAcquisitionMode(new String[]{"IW"});
            fail();
        } catch (OperatorException expected) {
            // ok: was IllegalArgumentException
        }
        try {
            validator.checkIfTanDEMXProduct();
            fail();
        } catch (OperatorException expected) {
            // ok
        }
    }
}
