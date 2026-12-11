package org.esa.snap.core.dataio.geocoding.forward.interpolation;

import com.bc.ceres.annotation.STTM;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;


public class NaNInterpolatorTest {


    private final Interpolator interpolator = new NaNInterpolator();


    @Test
    @STTM("SNAP-4406")
    public void testInterpolate_withoutNaN_usesStandardInterpolation() {
        final InterpolationContext context = new InterpolationContext(10.0, 20.0, 30.0, 40.0);

        final double value = interpolator.interpolate(0.1, 0.1, context);

        assertEquals(13.0, value, 1.0e-8);
    }

    @Test
    @STTM("SNAP-4406")
    public void testInterpolate_NaNAtZeroWeightSupport_returnsStoredValue() {
        final InterpolationContext context = new InterpolationContext(10.0, Double.NaN, Double.NaN, Double.NaN);

        final double value = interpolator.interpolate(0.0, 0.0, context);

        assertEquals(10.0, value, 1.0e-8);
    }

    @Test
    @STTM("SNAP-4406")
    public void testInterpolate_oneNaNAtNonZeroWeightSupport_renormalizesValidSupports() {
        final InterpolationContext context = new InterpolationContext(10.0, 20.0, 30.0, Double.NaN);

        final double value = interpolator.interpolate(0.1, 0.1, context);

        assertEquals(12.727272727272727, value, 1.0e-8);
    }

    @Test
    @STTM("SNAP-4406")
    public void testInterpolate_twoNaNAtNonZeroWeightSupports_returnsNaN() {
        final InterpolationContext context = new InterpolationContext(10.0, Double.NaN, 30.0, Double.NaN);

        final double value = interpolator.interpolate(0.1, 0.1, context);

        assertTrue(Double.isNaN(value));
    }

    @Test
    @STTM("SNAP-4406")
    public void testInterpolate_threeNaNAtNonZeroWeightSupports_returnsNaN() {
        final InterpolationContext context = new InterpolationContext(10.0, Double.NaN, Double.NaN, Double.NaN);

        final double value = interpolator.interpolate(0.1, 0.1, context);

        assertTrue(Double.isNaN(value));
    }

    @Test
    @STTM("SNAP-4406")
    public void testInterpolate_fourNaNAtNonZeroWeightSupports_returnsNaN() {
        final InterpolationContext context = new InterpolationContext(Double.NaN, Double.NaN, Double.NaN, Double.NaN);

        final double value = interpolator.interpolate(0.1, 0.1, context);

        assertTrue(Double.isNaN(value));
    }
}
