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
}
