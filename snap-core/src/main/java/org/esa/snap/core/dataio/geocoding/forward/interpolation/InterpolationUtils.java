package org.esa.snap.core.dataio.geocoding.forward.interpolation;

import org.esa.snap.core.util.math.MathUtils;


final class InterpolationUtils {


    private static final double ANTIMERIDIAN_OFFSET = 360.0;
    private static final double ANTIMERIDIAN_THRESHOLD = 180.0;


    private InterpolationUtils() {
    }


    static double interpolateWithWeights(double w00, double w10, double w01, double w11, double d00, double d10, double d01, double d11, double weightSum) {
        return (w00 * d00 + w10 * d10 + w01 * d01 + w11 * d11) / weightSum;
    }

    static double interpolateAcrossAntiMeridian(double wx, double wy, InterpolationContext context) {
        final boolean containsAntiMeridian = containsAntiMeridian(context);
        if (!containsAntiMeridian) {
            return normalize(MathUtils.interpolate2D(wx, wy, context.getD00(), context.getD10(), context.getD01(), context.getD11()));
        }

        final double value = MathUtils.interpolate2D(wx, wy, unwrap(context.getD00(), containsAntiMeridian), unwrap(context.getD10(), containsAntiMeridian), unwrap(context.getD01(), containsAntiMeridian), unwrap(context.getD11(), containsAntiMeridian));
        return normalize(value);
    }

    static double interpolateAcrossAntiMeridianWithValidSupports(double w00, double w10, double w01, double w11, InterpolationContext context, boolean use00, boolean use10, boolean use01, boolean use11, double weightSum) {
        final boolean containsAntiMeridian = containsAntiMeridian(context, use00, use10, use01, use11);
        final double value = interpolateWithWeights(w00, w10, w01, w11,
                                use00 ? unwrap(context.getD00(), containsAntiMeridian) : 0.0,
                                use10 ? unwrap(context.getD10(), containsAntiMeridian) : 0.0,
                                use01 ? unwrap(context.getD01(), containsAntiMeridian) : 0.0,
                                use11 ? unwrap(context.getD11(), containsAntiMeridian) : 0.0,
                                weightSum);

        return containsAntiMeridian ? normalize(value) : value;
    }

    static boolean containsAntiMeridian(InterpolationContext context) {
        return crossesAntiMeridian(context.getD10(), context.getD00())
                || crossesAntiMeridian(context.getD11(), context.getD01())
                || crossesAntiMeridian(context.getD11(), context.getD10())
                || crossesAntiMeridian(context.getD01(), context.getD00());
    }

    static boolean containsAntiMeridian(InterpolationContext context, boolean use00, boolean use10, boolean use01, boolean use11) {
        return crossesAntiMeridian(use00, context.getD00(), use10, context.getD10())
                || crossesAntiMeridian(use00, context.getD00(), use01, context.getD01())
                || crossesAntiMeridian(use00, context.getD00(), use11, context.getD11())
                || crossesAntiMeridian(use10, context.getD10(), use01, context.getD01())
                || crossesAntiMeridian(use10, context.getD10(), use11, context.getD11())
                || crossesAntiMeridian(use01, context.getD01(), use11, context.getD11());
    }

    static boolean crossesAntiMeridian(double first, double second) {
        return Math.abs(first - second) > ANTIMERIDIAN_THRESHOLD;
    }

    static boolean crossesAntiMeridian(boolean useFirst, double first, boolean useSecond, double second) {
        return useFirst && useSecond && crossesAntiMeridian(first, second);
    }

    static double unwrap(double value, boolean containsAntiMeridian) {
        return containsAntiMeridian && value < 0.0 ? value + ANTIMERIDIAN_OFFSET : value;
    }

    static double normalize(double value) {
        return value > ANTIMERIDIAN_THRESHOLD ? value - ANTIMERIDIAN_OFFSET : value;
    }
}
