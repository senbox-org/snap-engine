package org.esa.snap.core.dataio.geocoding.forward.interpolation;

import com.bc.ceres.annotation.STTM;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;


public class InterpolationUtilsTest {


    @Test
    @STTM("SNAP-4406")
    public void testInterpolateWithWeights() {
        final double value = InterpolationUtils.interpolateWithWeights(0.81, 0.09, 0.09, 0.01, 10.0, 20.0, 30.0, 40.0, 1.0);

        assertEquals(13.0, value, 1.0e-8);
    }

    @Test
    @STTM("SNAP-4406")
    public void testContainsAntiMeridian() {
        final InterpolationContext crossingContext = new InterpolationContext(179.0, -179.0, 179.0, -179.0);
        final InterpolationContext nonCrossingContext = new InterpolationContext(10.0, 20.0, 30.0, 40.0);

        assertTrue(InterpolationUtils.containsAntiMeridian(crossingContext));
        assertFalse(InterpolationUtils.containsAntiMeridian(nonCrossingContext));
    }

    @Test
    @STTM("SNAP-4406")
    public void testContainsAntiMeridian_ignoresExcludedSupports() {
        final InterpolationContext context = new InterpolationContext(179.0, -179.0, 20.0, Double.NaN);

        assertFalse(InterpolationUtils.containsAntiMeridian(context, true, false, true, false));
        assertTrue(InterpolationUtils.containsAntiMeridian(context, true, true, true, false));
    }

    @Test
    @STTM("SNAP-4406")
    public void testUnwrapAndNormalize() {
        assertEquals(181.0, InterpolationUtils.unwrap(-179.0, true), 1.0e-8);
        assertEquals(-179.0, InterpolationUtils.unwrap(-179.0, false), 1.0e-8);
        assertEquals(-179.0, InterpolationUtils.normalize(181.0), 1.0e-8);
        assertEquals(179.0, InterpolationUtils.normalize(179.0), 1.0e-8);
    }
}
