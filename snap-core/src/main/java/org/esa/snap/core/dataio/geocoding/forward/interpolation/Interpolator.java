package org.esa.snap.core.dataio.geocoding.forward.interpolation;


public interface Interpolator {


    double interpolate(double wx, double wy, InterpolationContext context);
}
