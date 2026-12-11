package org.esa.snap.core.dataio.geocoding.forward.interpolation;


public final class InterpolationContext {


    private final double d00;
    private final double d10;
    private final double d01;
    private final double d11;


    public InterpolationContext(double d00, double d10, double d01, double d11) {
        this.d00 = d00;
        this.d10 = d10;
        this.d01 = d01;
        this.d11 = d11;
    }


    public double getD00() {
        return d00;
    }

    public double getD10() {
        return d10;
    }

    public double getD01() {
        return d01;
    }

    public double getD11() {
        return d11;
    }

    boolean containsNaN() {
        return Double.isNaN(d00) || Double.isNaN(d10) || Double.isNaN(d01) || Double.isNaN(d11);
    }
}
