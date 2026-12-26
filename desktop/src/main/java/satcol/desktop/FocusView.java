package satcol.desktop;

import javafx.geometry.Point3D;

/** The camera angle and distance that show one close approach best, in globe coordinates. */
record FocusView(Point3D right, Point3D down, Point3D into, double distance) {
    static final double NEAR = 260, FAR = 900;
    static final double MIN_TILT = 45, MAX_TILT = 62;

    /** How far below the encounter the edge of the Earth may be, in degrees. */
    static final double LIMB_DEG = 6;

    /** Position and both velocities in globe coordinates; only the velocities' directions matter. */
    static FocusView of(Point3D at, Point3D velocityA, Point3D velocityB) {
        Point3D up = at.normalize(), a = horizontal(velocityA, up), b = horizontal(velocityB, up);
        if (a == null) a = b;
        if (a == null) a = horizontal(new Point3D(0, 1, 0), up);
        if (a == null) a = horizontal(new Point3D(1, 0, 0), up);
        if (b == null) b = a;
        if (a.dotProduct(b) < 0) b = b.multiply(-1);
        Point3D along = a.add(b).normalize();
        double half = Math.acos(Math.min(1, a.dotProduct(b))) / 2,
                distance = Math.max(NEAR, Math.min(FAR, at.magnitude() * 1.1)),
                tilt = Math.toDegrees(Math.acos(Math.min(1, Math.tan(half) / Math.tan(.61))));
        tilt = Math.max(MIN_TILT, Math.min(MAX_TILT, tilt));
        while (tilt > 0 && limbBelow(at.magnitude(), distance, tilt) > LIMB_DEG) tilt--;
        double c = Math.cos(Math.toRadians(tilt)), s = Math.sin(Math.toRadians(tilt));
        Point3D into = along.multiply(s).subtract(up.multiply(c)),
                down = up.multiply(-s).subtract(along.multiply(c));
        return new FocusView(down.crossProduct(into), down, into, distance);
    }

    private static double limbBelow(double r, double distance, double tilt) {
        double t = Math.toRadians(tilt),
                across = r * Math.sin(t),
                ahead = distance + r * Math.cos(t);
        return Math.toDegrees(
                Math.atan2(across, ahead)
                        - Math.asin(Math.min(1, OrbitalView.EARTH_R / Math.hypot(across, ahead))));
    }

    private static Point3D horizontal(Point3D v, Point3D up) {
        Point3D h = v.subtract(up.multiply(v.dotProduct(up)));
        return h.magnitude() < 1e-6 ? null : h.normalize();
    }
}
