package org.esa.snap.core.dataio.geocoding.forward.interpolation;


public class NaNAntiMeridianInterpolator extends NaNInterpolator {


    @Override
    protected double interpolateWithoutNaN(double wx, double wy, InterpolationContext context) {
        return InterpolationUtils.interpolateAcrossAntiMeridian(wx, wy, context);
    }

    @Override
    protected double interpolateWithValidSupports(double w00, double w10, double w01, double w11, InterpolationContext context, boolean use00, boolean use10, boolean use01, boolean use11, double weightSum) {
        return InterpolationUtils.interpolateAcrossAntiMeridianWithValidSupports(w00, w10, w01, w11, context, use00, use10, use01, use11, weightSum);
    }
}
