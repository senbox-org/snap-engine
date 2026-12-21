package org.esa.snap.core.dataio.geocoding.forward.interpolation;

import org.esa.snap.core.util.math.MathUtils;


public class StandardInterpolator implements Interpolator {


    @Override
    public double interpolate(double wx, double wy, InterpolationContext context) {
        return MathUtils.interpolate2D(wx, wy, context.getD00(), context.getD10(), context.getD01(), context.getD11());
    }
}
