package org.esa.snap.core.dataio.geocoding.forward.interpolation;


public class AntiMeridianInterpolator extends StandardInterpolator {


    @Override
    public double interpolate(double wx, double wy, InterpolationContext context) {
        return InterpolationUtils.interpolateAcrossAntiMeridian(wx, wy, context);
    }
}
