package satcol.desktop;

import javafx.geometry.Point3D;

/** Free rotation stored as a unit quaternion, so no direction is special and nothing locks. */
final class Trackball {
    private double w = 1, x, y, z;
    private double w0 = 1, x0, y0, z0;
    private Point3D held;

    /** Tilt about the screen's X axis after a spin about the globe's polar (Y) axis. */
    void set(double spinDeg, double tiltDeg) {
        double s = Math.toRadians(spinDeg) / 2, t = Math.toRadians(tiltDeg) / 2;
        w = Math.cos(t) * Math.cos(s);
        x = Math.sin(t) * Math.cos(s);
        y = Math.cos(t) * Math.sin(s);
        z = Math.sin(t) * Math.sin(s);
        release();
    }

    /** Turns the globe so that these globe directions point right, down and away on the screen. */
    void set(Point3D right, Point3D down, Point3D into) {
        double a = right.getX(), b = down.getY(), c = into.getZ();
        double qw = Math.sqrt(Math.max(0, 1 + a + b + c)) / 2,
                qx = Math.sqrt(Math.max(0, 1 + a - b - c)) / 2,
                qy = Math.sqrt(Math.max(0, 1 - a + b - c)) / 2,
                qz = Math.sqrt(Math.max(0, 1 - a - b + c)) / 2;
        double yz = into.getY() - down.getZ(),
                zx = right.getZ() - into.getX(),
                xy = down.getX() - right.getY(),
                sxy = down.getX() + right.getY(),
                szx = right.getZ() + into.getX(),
                syz = into.getY() + down.getZ();
        // Divide by the largest part, so that no direction loses precision.
        double most = Math.max(Math.max(qw, qx), Math.max(qy, qz)), k = 1 / (4 * most);
        if (most == qw) set(qw, yz * k, zx * k, xy * k);
        else if (most == qx) set(yz * k, qx, sxy * k, szx * k);
        else if (most == qy) set(zx * k, sxy * k, qy, syz * k);
        else set(xy * k, szx * k, syz * k, qz);
        release();
    }

    private void set(double qw, double qx, double qy, double qz) {
        w = qw;
        x = qx;
        y = qy;
        z = qz;
    }

    double[] get() {
        return new double[] {w, x, y, z};
    }

    /** Sets the rotation a fraction {@code t} of the shortest way between two others. */
    void between(double[] from, double[] to, double t) {
        double dot = 0;
        for (int i = 0; i < 4; i++) dot += from[i] * to[i];
        double side = dot < 0 ? -1 : 1, angle = Math.acos(Math.min(1, Math.abs(dot)));
        double p = 1 - t, q = t;
        if (angle > 1e-6) {
            p = Math.sin((1 - t) * angle) / Math.sin(angle);
            q = Math.sin(t * angle) / Math.sin(angle);
        }
        double[] v = new double[4];
        double n = 0;
        for (int i = 0; i < 4; i++) {
            v[i] = p * from[i] + side * q * to[i];
            n += v[i] * v[i];
        }
        n = Math.sqrt(n);
        set(v[0] / n, v[1] / n, v[2] / n, v[3] / n);
        release();
    }

    /** Takes hold of the globe in view direction {@code at}. */
    void hold(Point3D at) {
        held = at.normalize();
        w0 = w;
        x0 = x;
        y0 = y;
        z0 = z;
    }

    void release() {
        held = null;
    }

    boolean holding() {
        return held != null;
    }

    /** Turns so that the direction taken in {@link #hold} now points along {@code to}. */
    void moveTo(Point3D to) {
        Point3D b = to.normalize(), c = held.crossProduct(b);
        double d = 1 + held.dotProduct(b);
        if (d < 1e-9) return;
        apply(d, c.getX(), c.getY(), c.getZ(), w0, x0, y0, z0);
    }

    /** Turns about an axis given in view coordinates. */
    void turn(Point3D axis, double radians) {
        if (axis.magnitude() < 1e-12 || radians == 0) return;
        Point3D a = axis.normalize().multiply(Math.sin(radians / 2));
        apply(Math.cos(radians / 2), a.getX(), a.getY(), a.getZ(), w, x, y, z);
    }

    private void apply(
            double aw, double ax, double ay, double az, double bw, double bx, double by, double bz) {
        double nw = aw * bw - ax * bx - ay * by - az * bz,
                nx = aw * bx + ax * bw + ay * bz - az * by,
                ny = aw * by - ax * bz + ay * bw + az * bx,
                nz = aw * bz + ax * by - ay * bx + az * bw,
                n = Math.sqrt(nw * nw + nx * nx + ny * ny + nz * nz);
        w = nw / n;
        x = nx / n;
        y = ny / n;
        z = nz / n;
    }

    /** Row-major 3×3 matrix from globe to view coordinates. */
    double[] matrix() {
        return new double[] {
            1 - 2 * (y * y + z * z), 2 * (x * y - w * z), 2 * (x * z + w * y),
            2 * (x * y + w * z), 1 - 2 * (x * x + z * z), 2 * (y * z - w * x),
            2 * (x * z - w * y), 2 * (y * z + w * x), 1 - 2 * (x * x + y * y)
        };
    }

    Point3D rotate(Point3D p) {
        double[] m = matrix();
        return new Point3D(
                m[0] * p.getX() + m[1] * p.getY() + m[2] * p.getZ(),
                m[3] * p.getX() + m[4] * p.getY() + m[5] * p.getZ(),
                m[6] * p.getX() + m[7] * p.getY() + m[8] * p.getZ());
    }

    Point3D unrotate(Point3D v) {
        double[] m = matrix();
        return new Point3D(
                m[0] * v.getX() + m[3] * v.getY() + m[6] * v.getZ(),
                m[1] * v.getX() + m[4] * v.getY() + m[7] * v.getZ(),
                m[2] * v.getX() + m[5] * v.getY() + m[8] * v.getZ());
    }
}
