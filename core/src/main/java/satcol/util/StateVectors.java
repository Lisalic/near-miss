package satcol.util;

import org.hipparchus.geometry.euclidean.threed.Vector3D;

/** Operations on states: arrays of x, y, z in km and vx, vy, vz in km/s, all in one frame. */
public final class StateVectors {
    private StateVectors() {}

    public static double norm(double x, double y, double z) {
        return Math.sqrt(x * x + y * y + z * z);
    }

    public static double radius(double[] s) {
        return norm(s[0], s[1], s[2]);
    }

    public static double speed(double[] s) {
        return norm(s[3], s[4], s[5]);
    }

    public static double distance(double[] a, double[] b) {
        return norm(a[0] - b[0], a[1] - b[1], a[2] - b[2]);
    }

    public static double relativeSpeed(double[] a, double[] b) {
        return norm(a[3] - b[3], a[4] - b[4], a[5] - b[5]);
    }

    /** Below zero while two objects close in on each other. */
    public static double closingRate(double[] a, double[] b) {
        return (a[0] - b[0]) * (a[3] - b[3])
                + (a[1] - b[1]) * (a[4] - b[4])
                + (a[2] - b[2]) * (a[5] - b[5]);
    }

    public static Vector3D position(double[] s) {
        return new Vector3D(s[0], s[1], s[2]);
    }

    public static Vector3D velocity(double[] s) {
        return new Vector3D(s[3], s[4], s[5]);
    }

    public static void requireFinite(double[] s) {
        if (s == null || s.length != 6)
            throw new IllegalArgumentException("A state needs six components");
        for (double v : s)
            if (!Double.isFinite(v))
                throw new IllegalArgumentException("State components must be finite");
    }
}
