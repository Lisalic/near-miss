package satcol.desktop;

import java.time.Instant;

final class SolarGeometry {
    private SolarGeometry() {}

    static double julianDate(Instant t) {
        return t.getEpochSecond() / 86400.0 + t.getNano() / 86.4e12 + 2440587.5;
    }

    static double gmstDeg(Instant t) {
        double d = julianDate(t) - 2451545.0, c = d / 36525.0;
        double g =
                280.46061837 + 360.98564736629 * d + 0.000387933 * c * c - c * c * c / 38710000.0;
        return norm(g);
    }

    static double[] sunRaDec(Instant t) {
        double n = julianDate(t) - 2451545.0;
        double l = norm(280.460 + 0.9856474 * n), g = Math.toRadians(norm(357.528 + 0.9856003 * n));
        double lambda = Math.toRadians(l + 1.915 * Math.sin(g) + 0.020 * Math.sin(2 * g));
        double eps = Math.toRadians(23.439 - 0.0000004 * n);
        double ra = Math.toDegrees(Math.atan2(Math.cos(eps) * Math.sin(lambda), Math.cos(lambda)));
        double dec = Math.toDegrees(Math.asin(Math.sin(eps) * Math.sin(lambda)));
        return new double[] {norm(ra), dec};
    }

    static double[] sunDirection(Instant t) {
        double[] rd = sunRaDec(t);
        double ra = Math.toRadians(rd[0]), dec = Math.toRadians(rd[1]);
        return new double[] {
            Math.cos(dec) * Math.cos(ra), Math.cos(dec) * Math.sin(ra), Math.sin(dec)
        };
    }

    static double[] subsolarPoint(Instant t) {
        double[] rd = sunRaDec(t);
        double lon = norm(rd[0] - gmstDeg(t));
        if (lon > 180) lon -= 360;
        return new double[] {rd[1], lon};
    }

    static double sunElevation(double latDeg, double lonDeg, double[] subsolar) {
        double p = Math.toRadians(latDeg),
                d = Math.toRadians(subsolar[0]),
                h = Math.toRadians(lonDeg - subsolar[1]);
        return Math.toDegrees(
                Math.asin(
                        Math.max(
                                -1,
                                Math.min(
                                        1,
                                        Math.sin(p) * Math.sin(d)
                                                + Math.cos(p) * Math.cos(d) * Math.cos(h)))));
    }

    static double norm(double deg) {
        double r = deg % 360;
        return r < 0 ? r + 360 : r;
    }
}
