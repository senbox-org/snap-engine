/*
 * Copyright (C) 2014 by Array Systems Computing Inc. http://www.array.ca
 *
 * This program is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the Free
 * Software Foundation; either version 3 of the License, or (at your option)
 * any later version.
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for
 * more details.
 *
 * You should have received a copy of the GNU General Public License along
 * with this program; if not, see http://www.gnu.org/licenses/
 */
package org.esa.snap.engine_utilities.eo;

import Jama.Matrix;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.engine_utilities.datamodel.Orbits;
import org.esa.snap.engine_utilities.datamodel.PosVector;

public final class GeoUtils {

    public enum EarthModel {WGS84, GRS80}

    private GeoUtils() {
    }

    /**
     * Convert geodetic coordinate into cartesian XYZ coordinate (WGS84 geodetic system is used).
     *
     * @param geoPos The geodetic coordinate of a given pixel.
     * @param xyz    The xyz coordinates of the given pixel.
     */
    public static void geo2xyz(final GeoPos geoPos, final double[] xyz) {
        geo2xyz(geoPos.lat, geoPos.lon, 0.0, xyz, EarthModel.WGS84);
    }

    /**
     * Convert geodetic coordinate into cartesian XYZ coordinate with specified geodetic system.
     *
     * @param latitude  The latitude of a given pixel (in degree).
     * @param longitude The longitude of the given pixel (in degree).
     * @param altitude  The altitude of the given pixel (in m)
     * @param xyz       The xyz coordinates of the given pixel.
     * @param geoSystem The geodetic system.
     */
    public static void geo2xyz(final double latitude, final double longitude, final double altitude,
                               final double[] xyz, final EarthModel geoSystem) {

        double a;
        double e2;
        if (geoSystem == EarthModel.WGS84) {
            a = WGS84.a;
            e2 = WGS84.e2;
        } else if (geoSystem == EarthModel.GRS80) {
            a = GRS80.a;
            e2 = GRS80.e2;
        } else {
            throw new OperatorException("Incorrect geodetic system");
        }

        final double lat = latitude * Constants.DTOR;
        final double lon = longitude * Constants.DTOR;

        final double sinLat = Math.sin(lat);
        final double cosLat = Math.cos(lat);
        final double N = a / Math.sqrt(1 - e2 * sinLat * sinLat);

        xyz[0] = (N + altitude) * cosLat * Math.cos(lon); // in m
        xyz[1] = (N + altitude) * cosLat * Math.sin(lon); // in m
        xyz[2] = ((1 - e2) * N + altitude) * sinLat;   // in m
    }

    /**
     * Convert geodetic coordinate into cartesian XYZ coordinate with specified geodetic system.
     *
     * @param latitude  The latitude of a given pixel (in degree).
     * @param longitude The longitude of the given pixel (in degree).
     * @param altitude  The altitude of the given pixel (in m)
     * @param xyz       The xyz coordinates of the given pixel.
     */
    public static void geo2xyzWGS84(final double latitude, final double longitude, final double altitude,
                                    final PosVector xyz) {

        final double lat = latitude * Constants.DTOR;
        final double lon = longitude * Constants.DTOR;

        final double sinLat = Math.sin(lat);
        final double N = (WGS84.a / Math.sqrt(1.0 - WGS84.e2 * sinLat * sinLat));
        final double NcosLat = (N + altitude) * Math.cos(lat);

        xyz.x = NcosLat * Math.cos(lon); // in m
        xyz.y = NcosLat * Math.sin(lon); // in m
        xyz.z = (N + altitude - WGS84.e2 * N) * sinLat;
        //xyz.z = (WGS84.e2inv * N  + altitude) * sinLat;    // in m
    }

    public static class Geo2xyzWGS84 {
        private final double lat, sinLat, N;

        public Geo2xyzWGS84(final double latitude) {
            lat = latitude * Constants.DTOR;
            sinLat = Math.sin(lat);
            N = (WGS84.a / Math.sqrt(1.0 - WGS84.e2 * sinLat * sinLat));
        }

        public PosVector getXYZ(final double longitude, final double altitude) {
            final double lon = longitude * Constants.DTOR;
            final double NcosLat = (N + altitude) * Math.cos(lat);

            final PosVector xyz = new PosVector();
            xyz.x = NcosLat * Math.cos(lon); // in m
            xyz.y = NcosLat * Math.sin(lon); // in m
            xyz.z = (N + altitude - WGS84.e2 * N) * sinLat;
            return xyz;
        }
    }

    /**
     * Convert cartesian XYZ coordinate into geodetic coordinate (WGS84 geodetic system is used).
     *
     * @param xyz    The xyz coordinate of the given pixel.
     * @param geoPos The geodetic coordinate of the given pixel.
     */
    public static void xyz2geo(final double xyz[], final GeoPos geoPos) {
        xyz2geoWGS84(xyz, geoPos);
    }

    /**
     * Convert cartesian XYZ coordinate into geodetic coordinate with specified geodetic system (single-step Bowring
     * in double precision: about 1e-14 deg at the surface, a few mm at satellite altitude; poles and the antimeridian
     * are handled).
     *
     * @param xyz       The xyz coordinate of the given pixel.
     * @param geoPos    The geodetic coordinate of the given pixel.
     * @param geoSystem The geodetic system.
     */
    public static void xyz2geo(final double[] xyz, final GeoPos geoPos, final EarthModel geoSystem) {
        if (geoSystem == EarthModel.WGS84) {
            xyz2geo(xyz, geoPos, WGS84.a, WGS84.b, WGS84.e2, WGS84.ep2);
        } else if (geoSystem == EarthModel.GRS80) {
            xyz2geo(xyz, geoPos, GRS80.a, GRS80.b, GRS80.e2, GRS80.ep2);
        } else {
            throw new OperatorException("Incorrect geodetic system");
        }
    }

    /**
     * Convert cartesian XYZ coordinate into geodetic coordinate with specified geodetic system.
     *
     * @param xyz    The xyz coordinate of the given pixel.
     * @param geoPos The geodetic coordinate of the given pixel.
     */
    public static void xyz2geoWGS84(final double[] xyz, final GeoPos geoPos) {
        xyz2geo(xyz, geoPos, WGS84.a, WGS84.b, WGS84.e2, WGS84.ep2);
    }

    private static void xyz2geo(final double[] xyz, final GeoPos geoPos,
                                final double a, final double b, final double e2, final double ep2) {
        final double x = xyz[0];
        final double y = xyz[1];
        final double z = xyz[2];
        final double s = Math.sqrt(x * x + y * y);
        final double theta = Math.atan2(z * a, s * b);
        final double sinTheta = Math.sin(theta);
        final double cosTheta = Math.cos(theta);

        // atan2 gives the right quadrant everywhere (lon 180 for x < 0, y = 0; lon 0 on the polar axis)
        geoPos.lon = Math.atan2(y, x) * Constants.RTOD;
        final double lat = Math.atan2(z + ep2 * b * sinTheta * sinTheta * sinTheta,
                                      s - e2 * a * cosTheta * cosTheta * cosTheta) * Constants.RTOD;
        geoPos.lat = Math.max(-90.0, Math.min(90.0, lat));
    }

    /**
     * Convert polar coordinates to Cartesian vector.
     * <p>
     * <b>Definitions:</b>
     * <ul>
     * <li>Latitude: angle from XY-plane towards +Z-axis.</li>
     * <li>Longitude: angle in XY-plane measured from +X-axis towards +Y-axis.</li>
     * </ul>
     * <p>
     *
     * @param latitude  The latitude of a given pixel (in degree).
     * @param longitude The longitude of the given pixel (in degree).
     * @param radius    The radius of the given point (in m)
     * @param xyz       The return array vector of X, Y and Z coordinates for the input point.
     * @author Petar Marikovic, PPO.labs
     */
    public static void polar2cartesian(final double latitude, final double longitude, final double radius, final double xyz[]) {

        final double latRad = latitude * Constants.DTOR;
        final double lonRad = longitude * Constants.DTOR;

        final double sinLat = Math.sin(latRad);
        final double cosLat = Math.cos(latRad);

        xyz[0] = radius * cosLat * Math.cos(lonRad);
        xyz[1] = radius * cosLat * Math.sin(lonRad);
        xyz[2] = radius * sinLat;
    }

    /**
     * Convert Cartesian to Polar coordinates.
     * <p>
     * <b>Definitions:</b>
     * <ul>
     * <li>Latitude: angle from XY-plane towards +Z-axis.</li>
     * <li>Longitude: angle in XY-plane measured from +X-axis towards +Y-axis.</li>
     * </ul>
     * <p>
     * Implementation Details: Unlike for rest of utility methods GeoPos class container is not used for storing polar
     * coordinates. GeoPos fields are declared as floats and can introduced numerical errors, especially in radius/height.
     *
     * <p>
     *
     *
     * @param xyz          Array of x, y, and z coordinates.
     * @param phiLamHeight Array of latitude (in radians), longitude (in radians), and radius (in meters).
     * @author Petar Marikovic, PPO.labs
     */
    public static void cartesian2polar(final double[] xyz, final double[] phiLamHeight) {

        phiLamHeight[2] = Math.sqrt(xyz[0] * xyz[0] + xyz[1] * xyz[1] + xyz[2] * xyz[2]);
        phiLamHeight[1] = Math.atan2(xyz[1], xyz[0]);
        phiLamHeight[0] = Math.asin(xyz[2] / phiLamHeight[2]);

    }

    /**
     * Compute accurate target position for given orbit information using Newton's method.
     *
     * @param data The orbit data.
     * @param xyz  The xyz coordinate for the target.
     * @param time The slant range time in seconds.
     */
    public static void computeAccurateXYZ(final Orbits.OrbitVector data, final double[] xyz, final double time) {

        final double a = Constants.semiMajorAxis;
        final double b = Constants.semiMinorAxis;
        final double a2 = a * a;
        final double b2 = b * b;
        final double del = 0.001;
        final int maxIter = 10;

        Matrix X = new Matrix(3, 1);
        final Matrix F = new Matrix(3, 1);
        final Matrix J = new Matrix(3, 3);

        X.set(0, 0, xyz[0]);
        X.set(1, 0, xyz[1]);
        X.set(2, 0, xyz[2]);

        J.set(0, 0, data.xVel);
        J.set(0, 1, data.yVel);
        J.set(0, 2, data.zVel);

        final double time2 = Math.pow(time * Constants.halfLightSpeed, 2.0);
        for (int i = 0; i < maxIter; i++) {

            final double x = X.get(0, 0);
            final double y = X.get(1, 0);
            final double z = X.get(2, 0);

            final double dx = x - data.xPos;
            final double dy = y - data.yPos;
            final double dz = z - data.zPos;

            F.set(0, 0, data.xVel * dx + data.yVel * dy + data.zVel * dz);
            F.set(1, 0, dx * dx + dy * dy + dz * dz - time2);
            F.set(2, 0, x * x / a2 + y * y / a2 + z * z / b2 - 1);

            J.set(1, 0, 2.0 * dx);
            J.set(1, 1, 2.0 * dy);
            J.set(1, 2, 2.0 * dz);
            J.set(2, 0, 2.0 * x / a2);
            J.set(2, 1, 2.0 * y / a2);
            J.set(2, 2, 2.0 * z / b2);

            X = X.minus(J.inverse().times(F));

            if (Math.abs(F.get(0, 0)) <= del && Math.abs(F.get(1, 0)) <= del && Math.abs(F.get(2, 0)) <= del) {
                break;
            }
        }

        xyz[0] = X.get(0, 0);
        xyz[1] = X.get(1, 0);
        xyz[2] = X.get(2, 0);
    }

    /** WGS84 flattening */
    private static final double WGS84_F = (WGS84.a - WGS84.b) / WGS84.a;
    private static final double VINCENTY_EPS = 1e-12;
    private static final int VINCENTY_MAX_ITER = 200;

    /**
     * Vincenty's direct solution on the WGS84 ellipsoid: given a starting point, an initial heading and a distance,
     * computes the destination point and the heading from the destination back to the starting point.
     *
     * @param pos1  lat lon position
     * @param dist  distance in m
     * @param head1 azimuth in degree measured in the direction North east south west
     * @return lat, lon (in -180..180) and heading from the destination back to pos1 (0..360)
     */
    public static LatLonHeading vincenty_direct(final GeoPos pos1, final double dist, final double head1) {
        final double a = WGS84.a;
        final double b = WGS84.b;
        final double f = WGS84_F;

        final double alpha1 = head1 * Constants.DTOR;
        final double sinAlpha1 = Math.sin(alpha1);
        final double cosAlpha1 = Math.cos(alpha1);

        final double tanU1 = (1 - f) * Math.tan(pos1.lat * Constants.DTOR);
        final double cosU1 = 1 / Math.sqrt(1 + tanU1 * tanU1);
        final double sinU1 = tanU1 * cosU1;
        final double sigma1 = Math.atan2(tanU1, cosAlpha1);
        final double sinAlpha = cosU1 * sinAlpha1;
        final double cosSqAlpha = 1 - sinAlpha * sinAlpha;
        final double uSq = cosSqAlpha * (a * a - b * b) / (b * b);
        final double A = 1 + uSq / 16384 * (4096 + uSq * (-768 + uSq * (320 - 175 * uSq)));
        final double B = uSq / 1024 * (256 + uSq * (-128 + uSq * (74 - 47 * uSq)));

        double sigma = dist / (b * A);
        double sigmaP;
        double sinSigma, cosSigma, cos2SigmaM;
        int iter = 0;
        do {
            cos2SigmaM = Math.cos(2 * sigma1 + sigma);
            sinSigma = Math.sin(sigma);
            cosSigma = Math.cos(sigma);
            final double deltaSigma = B * sinSigma * (cos2SigmaM + B / 4 * (cosSigma * (-1 + 2 * cos2SigmaM * cos2SigmaM)
                    - B / 6 * cos2SigmaM * (-3 + 4 * sinSigma * sinSigma) * (-3 + 4 * cos2SigmaM * cos2SigmaM)));
            sigmaP = sigma;
            sigma = dist / (b * A) + deltaSigma;
        } while (Math.abs(sigma - sigmaP) > VINCENTY_EPS && ++iter < VINCENTY_MAX_ITER);
        cos2SigmaM = Math.cos(2 * sigma1 + sigma);
        sinSigma = Math.sin(sigma);
        cosSigma = Math.cos(sigma);

        final double tmp = sinU1 * sinSigma - cosU1 * cosSigma * cosAlpha1;
        final double lat2 = Math.atan2(sinU1 * cosSigma + cosU1 * sinSigma * cosAlpha1,
                                       (1 - f) * Math.sqrt(sinAlpha * sinAlpha + tmp * tmp));
        final double lambda = Math.atan2(sinSigma * sinAlpha1, cosU1 * cosSigma - sinU1 * sinSigma * cosAlpha1);
        final double C = f / 16 * cosSqAlpha * (4 + f * (4 - 3 * cosSqAlpha));
        final double L = lambda - (1 - C) * f * sinAlpha
                * (sigma + C * sinSigma * (cos2SigmaM + C * cosSigma * (-1 + 2 * cos2SigmaM * cos2SigmaM)));
        final double alpha2 = Math.atan2(sinAlpha, -tmp); // final heading at the destination

        final LatLonHeading pos2 = new LatLonHeading();
        pos2.lat = lat2 * Constants.RTOD;
        pos2.lon = normalizeLongitude(pos1.lon + L * Constants.RTOD);
        pos2.heading = normalizeHeading(alpha2 * Constants.RTOD + 180.0);
        return pos2;
    }

    /**
     * Vincenty's inverse solution on the WGS84 ellipsoid: distance between two points and the headings from start to
     * end (head1) and from end to start (head2). Coincident points give distance 0 and headings 0. For nearly antipodal
     * points, where the iteration does not converge, the spherical great circle is used instead: distance within
     * ~0.12 %, headings only approximate (logged once).
     *
     * @param pos1 first position
     * @param pos2 second position
     * @return distance and heading
     * dist:	distance in m
     * head1:	azimuth in degrees mesured in the direction North east south west
     * 			from (lon1,lat1) to (lon2, lat2)
     * head2:	azimuth in degrees mesured in the direction North east south west
     * 			from (lon2,lat2) to (lon1, lat1)
     */
    public static DistanceHeading vincenty_inverse(final GeoPos pos1, final GeoPos pos2) {
        final double a = WGS84.a;
        final double b = WGS84.b;
        final double f = WGS84_F;
        final DistanceHeading output = new DistanceHeading();

        final double L = (pos2.lon - pos1.lon) * Constants.DTOR;
        final double tanU1 = (1 - f) * Math.tan(pos1.lat * Constants.DTOR);
        final double cosU1 = 1 / Math.sqrt(1 + tanU1 * tanU1);
        final double sinU1 = tanU1 * cosU1;
        final double tanU2 = (1 - f) * Math.tan(pos2.lat * Constants.DTOR);
        final double cosU2 = 1 / Math.sqrt(1 + tanU2 * tanU2);
        final double sinU2 = tanU2 * cosU2;

        double lambda = L;
        double lambdaP;
        double sinLambda, cosLambda, sinSigma, cosSigma, sigma, cosSqAlpha, cos2SigmaM;
        int iter = 0;
        do {
            sinLambda = Math.sin(lambda);
            cosLambda = Math.cos(lambda);
            final double t1 = cosU2 * sinLambda;
            final double t2 = cosU1 * sinU2 - sinU1 * cosU2 * cosLambda;
            final double sinSqSigma = t1 * t1 + t2 * t2;
            if (sinSqSigma == 0) {
                return output; // coincident points: distance 0, headings 0
            }
            sinSigma = Math.sqrt(sinSqSigma);
            cosSigma = sinU1 * sinU2 + cosU1 * cosU2 * cosLambda;
            sigma = Math.atan2(sinSigma, cosSigma);
            final double sinAlpha = cosU1 * cosU2 * sinLambda / sinSigma;
            cosSqAlpha = 1 - sinAlpha * sinAlpha;
            cos2SigmaM = cosSqAlpha != 0 ? cosSigma - 2 * sinU1 * sinU2 / cosSqAlpha : 0; // equatorial line
            final double C = f / 16 * cosSqAlpha * (4 + f * (4 - 3 * cosSqAlpha));
            lambdaP = lambda;
            lambda = L + (1 - C) * f * sinAlpha
                    * (sigma + C * sinSigma * (cos2SigmaM + C * cosSigma * (-1 + 2 * cos2SigmaM * cos2SigmaM)));
        } while (Math.abs(lambda - lambdaP) > VINCENTY_EPS && ++iter < VINCENTY_MAX_ITER);

        if (Math.abs(lambda - lambdaP) > VINCENTY_EPS) {
            // nearly antipodal points: Vincenty does not converge and its last iterate can be ~100 km off; the
            // great circle on the mean sphere is within ~0.12 % in distance there; the headings are only approximate
            // (azimuths are ill-conditioned next to the antipode: tens of degrees off are possible)
            if (!VINCENTY_FALLBACK_LOGGED.getAndSet(true)) {
                org.esa.snap.core.util.SystemUtils.LOG.warning("vincenty_inverse did not converge for nearly antipodal"
                        + " points (" + pos1 + ", " + pos2 + "); using the spherical great circle");
            }
            return greatCircleInverse(pos1, pos2);
        }

        final double uSq = cosSqAlpha * (a * a - b * b) / (b * b);
        final double A = 1 + uSq / 16384 * (4096 + uSq * (-768 + uSq * (320 - 175 * uSq)));
        final double B = uSq / 1024 * (256 + uSq * (-128 + uSq * (74 - 47 * uSq)));
        final double deltaSigma = B * sinSigma * (cos2SigmaM + B / 4 * (cosSigma * (-1 + 2 * cos2SigmaM * cos2SigmaM)
                - B / 6 * cos2SigmaM * (-3 + 4 * sinSigma * sinSigma) * (-3 + 4 * cos2SigmaM * cos2SigmaM)));

        output.distance = b * A * (sigma - deltaSigma);
        final double alpha1 = Math.atan2(cosU2 * sinLambda, cosU1 * sinU2 - sinU1 * cosU2 * cosLambda);
        final double alpha2 = Math.atan2(cosU1 * sinLambda, -sinU1 * cosU2 + cosU1 * sinU2 * cosLambda);
        output.heading1 = normalizeHeading(alpha1 * Constants.RTOD);
        output.heading2 = normalizeHeading(alpha2 * Constants.RTOD + 180.0);
        return output;
    }

    private static final java.util.concurrent.atomic.AtomicBoolean VINCENTY_FALLBACK_LOGGED =
            new java.util.concurrent.atomic.AtomicBoolean();

    /** distance and headings (same conventions as {@link #vincenty_inverse}) on the sphere of mean radius (2a+b)/3 */
    static DistanceHeading greatCircleInverse(final GeoPos pos1, final GeoPos pos2) {
        final double r = (2 * WGS84.a + WGS84.b) / 3;
        final double lat1 = pos1.lat * Constants.DTOR;
        final double lat2 = pos2.lat * Constants.DTOR;
        final double dLon = (pos2.lon - pos1.lon) * Constants.DTOR;
        final double sinDLat = Math.sin((lat2 - lat1) / 2);
        final double sinDLon = Math.sin(dLon / 2);
        final double h = sinDLat * sinDLat + Math.cos(lat1) * Math.cos(lat2) * sinDLon * sinDLon;
        final DistanceHeading output = new DistanceHeading();
        output.distance = 2 * r * Math.atan2(Math.sqrt(h), Math.sqrt(Math.max(0, 1 - h)));
        output.heading1 = normalizeHeading(Math.atan2(Math.sin(dLon) * Math.cos(lat2),
                Math.cos(lat1) * Math.sin(lat2) - Math.sin(lat1) * Math.cos(lat2) * Math.cos(dLon)) * Constants.RTOD);
        // the reverse azimuth: the heading from pos2 back to pos1
        output.heading2 = normalizeHeading(Math.atan2(-Math.sin(dLon) * Math.cos(lat1),
                Math.cos(lat2) * Math.sin(lat1) - Math.sin(lat2) * Math.cos(lat1) * Math.cos(dLon)) * Constants.RTOD);
        return output;
    }

    private static double normalizeHeading(final double deg) {
        final double h = deg % 360.0;
        return h < 0 ? h + 360.0 : h;
    }

    private static double normalizeLongitude(final double deg) {
        double lon = (deg + 180.0) % 360.0;
        if (lon < 0) {
            lon += 360.0;
        }
        return lon - 180.0;
    }

    public static class LatLonHeading {
        public double lat;
        public double lon;
        public double heading;
    }

    public static class DistanceHeading {
        public double distance;
        public double heading1;
        public double heading2;
    }

    public interface WGS84 {
        double a = 6378137.0; // m
        double b = 6356752.3142451794975639665996337; //6356752.31424518; // m
        double earthFlatCoef = 1.0 / ((a - b) / a); //298.257223563;
        double e2 = 2.0 / earthFlatCoef - 1.0 / (earthFlatCoef * earthFlatCoef);
        double e2inv = 1 - WGS84.e2;
        double ep2 = e2 / (1 - e2);
    }

    public interface GRS80 {
        double a = 6378137; // m
        double b = 6356752.314140; // m
        double earthFlatCoef = 1.0 / ((a - b) / a); //298.257222101;
        double e2 = 2.0 / earthFlatCoef - 1.0 / (earthFlatCoef * earthFlatCoef);
        double ep2 = e2 / (1 - e2);
    }
}
