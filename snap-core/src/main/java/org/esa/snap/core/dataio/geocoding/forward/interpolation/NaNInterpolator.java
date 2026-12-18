package org.esa.snap.core.dataio.geocoding.forward.interpolation;


public class NaNInterpolator extends StandardInterpolator {


    @Override
    public final double interpolate(double wx, double wy, InterpolationContext context) {
        if (!context.containsNaN()) {
            return interpolateWithoutNaN(wx, wy, context);
        }

        final double w00 = (1.0 - wx) * (1.0 - wy);
        final double w10 = wx * (1.0 - wy);
        final double w01 = (1.0 - wx) * wy;
        final double w11 = wx * wy;

        final boolean valid00 = !Double.isNaN(context.getD00());
        final boolean valid10 = !Double.isNaN(context.getD10());
        final boolean valid01 = !Double.isNaN(context.getD01());
        final boolean valid11 = !Double.isNaN(context.getD11());

        final boolean hasInvalidSupportWithNonZeroWeight = (w00 != 0.0 && !valid00) || (w10 != 0.0 && !valid10) || (w01 != 0.0 && !valid01) || (w11 != 0.0 && !valid11);

        final int validSupportCount = (valid00 ? 1 : 0) + (valid10 ? 1 : 0) + (valid01 ? 1 : 0) + (valid11 ? 1 : 0);
        if (hasInvalidSupportWithNonZeroWeight && validSupportCount < 3) {
            return Double.NaN;
        }

        final boolean use00 = w00 != 0.0 && valid00;
        final boolean use10 = w10 != 0.0 && valid10;
        final boolean use01 = w01 != 0.0 && valid01;
        final boolean use11 = w11 != 0.0 && valid11;
        final double weightSum = (use00 ? w00 : 0.0) + (use10 ? w10 : 0.0) + (use01 ? w01 : 0.0) + (use11 ? w11 : 0.0);

        if (weightSum == 0.0) {
            return Double.NaN;
        }

        return interpolateWithValidSupports(w00, w10, w01, w11, context, use00, use10, use01, use11, weightSum);
    }

    protected double interpolateWithoutNaN(double wx, double wy, InterpolationContext context) {
        return super.interpolate(wx, wy, context);
    }

    protected double interpolateWithValidSupports(double w00, double w10, double w01, double w11, InterpolationContext context, boolean use00, boolean use10, boolean use01, boolean use11, double weightSum) {
        return InterpolationUtils.interpolateWithWeights(w00, w10, w01, w11, use00 ? context.getD00() : 0.0, use10 ? context.getD10() : 0.0, use01 ? context.getD01() : 0.0, use11 ? context.getD11() : 0.0, weightSum);
    }
}
