package org.esa.snap.core.dataio.geocoding.forward.interpolation;

import com.bc.ceres.annotation.STTM;
import org.junit.Test;

import static org.junit.Assert.assertEquals;


public class StandardInterpolatorTest {


    @Test
    @STTM("SNAP-4406")
    public void testInterpolate() {
        final Interpolator interpolator = new StandardInterpolator();
        final InterpolationContext context = new InterpolationContext(10.0, 20.0, 30.0, 40.0);

        final double value = interpolator.interpolate(0.1, 0.1, context);

        assertEquals(13.0, value, 1.0e-8);
    }
}
