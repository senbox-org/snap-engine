package org.esa.snap.engine_utilities.eo;

import org.esa.snap.core.datamodel.GeoPos;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class GeoUtilsTest {

    @Test
    public void testGeo2xyz() {
        final double[] xyz = new double[3];
        final GeoPos geoPos = new GeoPos(22.8, -122.67);

        GeoUtils.geo2xyz(geoPos, xyz);

        assertEquals(-3175493.9396992284, xyz[0], 1e-8);
        assertEquals(-4952041.666332033, xyz[1], 1e-8);
        assertEquals(2456316.444437012, xyz[2], 1e-8);
    }

    @Test
    public void testGeo2xyz_parametrized() {
        final double[] xyz = new double[3];

        GeoUtils.geo2xyz(22.8, -122.67, 0, xyz, GeoUtils.EarthModel.WGS84);

        assertEquals(-3175493.9396992284, xyz[0], 1e-8);
        assertEquals(-4952041.666332033, xyz[1], 1e-8);
        assertEquals(2456316.444437012, xyz[2], 1e-8);

        GeoUtils.geo2xyz(22.8, -122.67, 1200, xyz, GeoUtils.EarthModel.WGS84);

        assertEquals(-3176091.0853676796, xyz[0], 1e-8);
        assertEquals(-4952972.888462258, xyz[1], 1e-8);
        assertEquals(2456781.4631407545, xyz[2], 1e-8);

        GeoUtils.geo2xyz(22.8, -122.67, 0, xyz, GeoUtils.EarthModel.GRS80);

        assertEquals(-3175493.9397070734, xyz[0], 1e-8);
        assertEquals(-4952041.666344267, xyz[1], 1e-8);
        assertEquals(2456316.4443617957, xyz[2], 1e-8);
    }

    /**
     * Re-baselined (P3d): the old expectations (-122.66999435424805, 22.799999237060547) were float-truncated values;
     * xyz2geo now keeps double precision. The input is geo2xyz(22.8, -122.67) rounded to the metre.
     */
    @Test
    public void testXyz2Geo() {
        final double[] xyz = new double[] {-3175493, -4952041, 2456316};
        final GeoPos geoPos = new GeoPos();

        GeoUtils.xyz2geo(xyz, geoPos);
        // one metre is ~1e-5 degree
        assertEquals(-122.67, geoPos.lon, 2e-5);
        assertEquals(22.8, geoPos.lat, 2e-5);
        // and not float-truncated: the exact point maps back exactly
        GeoUtils.geo2xyz(22.8, -122.67, 0, xyz, GeoUtils.EarthModel.WGS84);
        GeoUtils.xyz2geo(xyz, geoPos);
        assertEquals(-122.67, geoPos.lon, 1e-11);
        assertEquals(22.8, geoPos.lat, 1e-11);
    }

    @Test
    public void testXyz2Geo_parametrized() {
        final double[] xyz = new double[3];
        final GeoPos geoPos = new GeoPos();
        for (GeoUtils.EarthModel model : GeoUtils.EarthModel.values()) {
            GeoUtils.geo2xyz(22.8, -122.67, 0, xyz, model);
            GeoUtils.xyz2geo(xyz, geoPos, model);
            assertEquals(-122.67, geoPos.lon, 1e-11);
            assertEquals(22.8, geoPos.lat, 1e-11);
        }
    }

    @Test
    public void testRoundTripIncludingPolesAndAntimeridian() {
        final double[] xyz = new double[3];
        final GeoPos geoPos = new GeoPos();
        for (double lat = -90; lat <= 90; lat += 7.5) {
            for (double lon = -180; lon <= 180; lon += 15) {
                for (double h : new double[]{-400, 0, 8000}) {
                    GeoUtils.geo2xyz(lat, lon, h, xyz, GeoUtils.EarthModel.WGS84);
                    GeoUtils.xyz2geo(xyz, geoPos);
                    assertEquals("lat at " + lat + "," + lon, lat, geoPos.lat, 1e-9);
                    if (Math.abs(lat) < 90) {
                        // +180 and -180 are the same meridian
                        double dLon = Math.abs(geoPos.lon - lon) % 360;
                        dLon = Math.min(dLon, 360 - dLon);
                        assertEquals("lon at " + lat + "," + lon, 0, dLon, 1e-9);
                    }
                }
            }
        }
    }

    @Test
    public void testXyz2GeoSpecialCases() {
        final GeoPos geoPos = new GeoPos();
        GeoUtils.xyz2geo(new double[]{-GeoUtils.WGS84.a, -0.0, 0}, geoPos);
        assertEquals(180.0, Math.abs(geoPos.lon), 1e-12);   // x < 0, y = -0.0 used to give 0
        assertEquals(0.0, geoPos.lat, 1e-12);

        GeoUtils.xyz2geo(new double[]{0, 0, GeoUtils.WGS84.b}, geoPos);
        assertEquals(90.0, geoPos.lat, 1e-12);              // north pole used to give -90
        assertEquals(0.0, geoPos.lon, 0);                   // used to be NaN

        GeoUtils.xyz2geo(new double[]{0, 0, -GeoUtils.WGS84.b}, geoPos);
        assertEquals(-90.0, geoPos.lat, 1e-12);
    }

    /**
     * Vincenty's own test line (Flinders Peak to Buninyong), on WGS84 instead of the paper's ANS ellipsoid, checked
     * against the paper: s = 54972.271 m, azimuth 306.86816 deg, reverse azimuth 127.17363 deg.
     */
    @Test
    public void testVincentyInverseIsEllipsoidal() {
        final GeoPos flindersPeak = new GeoPos(-(37 + 57 / 60.0 + 3.72030 / 3600), 144 + 25 / 60.0 + 29.52440 / 3600);
        final GeoPos buninyong = new GeoPos(-(37 + 39 / 60.0 + 10.15610 / 3600), 143 + 55 / 60.0 + 35.38390 / 3600);
        final GeoUtils.DistanceHeading dh = GeoUtils.vincenty_inverse(flindersPeak, buninyong);
        assertEquals(54972.271, dh.distance, 0.01);
        assertEquals(306.86816, dh.heading1, 1e-4);
        assertEquals(127.17363, dh.heading2, 1e-4);   // heading from the end back to the start (reverse azimuth)
    }

    @Test
    public void testVincentyDirectInverseRoundTrip() {
        final GeoPos start = new GeoPos(52.2, 21.0);
        for (double heading : new double[]{0, 45, 90, 135, 180, 270, 359}) {
            for (double dist : new double[]{0.5, 1000, 250000, 5e6}) {
                final GeoUtils.LatLonHeading end = GeoUtils.vincenty_direct(start, dist, heading);
                final GeoUtils.DistanceHeading back = GeoUtils.vincenty_inverse(start, new GeoPos(end.lat, end.lon));
                assertEquals("dist " + dist + " heading " + heading, dist, back.distance, 1e-4);
                if (dist > 1) {
                    double dh = Math.abs(back.heading1 - heading) % 360;
                    assertEquals(0, Math.min(dh, 360 - dh), 1e-6);
                    double db = Math.abs(back.heading2 - end.heading) % 360;
                    assertEquals(0, Math.min(db, 360 - db), 1e-6);
                }
            }
        }
    }

    @Test
    public void testVincentyShortAndDegenerateDistances() {
        final GeoPos p = new GeoPos(10.0, 20.0);
        // ~0.5 m apart used to be reported as 0 m with heading -1
        final GeoUtils.DistanceHeading small = GeoUtils.vincenty_inverse(p, new GeoPos(10.0 + 4.5e-6, 20.0));
        assertEquals(0.498, small.distance, 0.002);
        assertEquals(0.0, small.heading1, 1e-6);

        final GeoUtils.DistanceHeading same = GeoUtils.vincenty_inverse(p, new GeoPos(10.0, 20.0));
        assertEquals(0.0, same.distance, 0);
        assertEquals(0.0, same.heading1, 0);

        final GeoUtils.LatLonHeading wrapped = GeoUtils.vincenty_direct(new GeoPos(0, 179.99), 10000, 90);
        assertEquals(179.99 + 10000 / 111319.49 - 360, wrapped.lon, 1e-4);
    }

    @Test
    public void testVincentyNearlyAntipodalFallsBackToTheGreatCircle() {
        // Vincenty does not converge here; its last iterate was 19,903,593 m (100 km short) with heading 270
        final GeoUtils.DistanceHeading antipodal = GeoUtils.vincenty_inverse(new GeoPos(0, 0), new GeoPos(0, 180));
        assertEquals(20003931.5, antipodal.distance, 0.002 * 20003931.5);
        final GeoUtils.DistanceHeading near = GeoUtils.vincenty_inverse(new GeoPos(0, 0), new GeoPos(0.2, 179.5));
        org.junit.Assert.assertTrue(near.distance > 19.9e6 && near.distance < 20.02e6);
        org.junit.Assert.assertTrue(near.heading1 >= 0 && near.heading1 < 360);
        org.junit.Assert.assertTrue(near.heading2 >= 0 && near.heading2 < 360);

        // the fallback agrees with Vincenty where both apply (to the sphere/ellipsoid difference)
        final GeoPos a = new GeoPos(-37.95, 144.42);
        final GeoPos b = new GeoPos(51.5, -0.12);
        final GeoUtils.DistanceHeading v = GeoUtils.vincenty_inverse(a, b);
        final GeoUtils.DistanceHeading g = GeoUtils.greatCircleInverse(a, b);
        assertEquals(v.distance, g.distance, 0.005 * v.distance);
        assertEquals(v.heading1, g.heading1, 1.0);
        assertEquals(v.heading2, g.heading2, 1.0);
    }

    @Test
    public void testComputeAccurateXYZConverges() {
        // a satellite 700 km above the equator moving north; look to the east
        final org.esa.snap.engine_utilities.datamodel.Orbits.OrbitVector sat =
                new org.esa.snap.engine_utilities.datamodel.Orbits.OrbitVector(0);
        sat.xPos = GeoUtils.WGS84.a + 700e3;
        sat.zVel = 7500;
        final double range = 850e3;
        final double time = range / Constants.halfLightSpeed;
        // first guess: a point on the equator roughly at that slant range
        final double[] xyz = new double[3];
        GeoUtils.geo2xyz(0.0, 4.0, 0.0, xyz, GeoUtils.EarthModel.WGS84);
        GeoUtils.computeAccurateXYZ(sat, xyz, time);

        final double dx = xyz[0] - sat.xPos, dy = xyz[1] - sat.yPos, dz = xyz[2] - sat.zPos;
        assertEquals("slant range", range, Math.sqrt(dx * dx + dy * dy + dz * dz), 1e-3);
        assertEquals("zero Doppler", 0, sat.zVel * dz, 1e-3);
        final double a2 = GeoUtils.WGS84.a * GeoUtils.WGS84.a, b2 = GeoUtils.WGS84.b * GeoUtils.WGS84.b;
        assertEquals("on the ellipsoid", 1.0, (xyz[0] * xyz[0] + xyz[1] * xyz[1]) / a2 + xyz[2] * xyz[2] / b2, 1e-9);
    }
}
