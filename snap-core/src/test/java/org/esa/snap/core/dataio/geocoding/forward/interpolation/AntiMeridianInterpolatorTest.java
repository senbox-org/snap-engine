package org.esa.snap.core.dataio.geocoding.forward.interpolation;

import com.bc.ceres.annotation.STTM;
import org.junit.Test;

import static org.junit.Assert.assertEquals;


public class AntiMeridianInterpolatorTest {


    @Test
    @STTM("SNAP-4406")
    public void testInterpolate_crossingAntiMeridian() {
        final Interpolator interpolator = new AntiMeridianInterpolator();
        final InterpolationContext context = new InterpolationContext(179.0, -179.0, 179.0, -179.0);

        final double value = interpolator.interpolate(0.1, 0.1, context);

        assertEquals(179.2, value, 1.0e-8);
    }

    @Test
    @STTM("SNAP-4406")
    public void testInterpolate_withoutAntiMeridian() {
        final Interpolator interpolator = new AntiMeridianInterpolator();
        final InterpolationContext context = new InterpolationContext(10.0, 20.0, 30.0, 40.0);

        final double value = interpolator.interpolate(0.1, 0.1, context);

        assertEquals(13.0, value, 1.0e-8);
    }
}
