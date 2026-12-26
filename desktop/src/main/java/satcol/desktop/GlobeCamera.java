package satcol.desktop;

import javafx.geometry.Point3D;

/** The camera's one position, seen from its own axes: the Earth's center is at (0, drop, ahead). */
final class GlobeCamera {
    static final double EARTH_R = 220, HOME = 1100, FAR = 4500;

    /** The line of sight stops this far short of the Earth, or of the point it passes closest to. */
    static final double NEAR = 100;

    /** Slightly more than the Earth's radius, so that the surface never touches the camera. */
    static final double CLEAR_R = 228;

    /** The edge of the Earth stays within this angle of the line of sight. */
    static final double LIMB = Math.toRadians(14);

    /** Zoom per scrolled pixel, and how quickly zooming out brings the Earth back to the middle. */
    static final double ZOOM = .002, RECENTER = .7;

    record Pose(double[] turn, double ahead, double drop) {}

    private final Trackball ball = new Trackball();
    private double ahead = HOME, drop;
    private Point3D pointer;

    Pose pose() {
        return new Pose(ball.get(), ahead, drop);
    }

    void set(Pose p) {
        between(p, p, 1);
    }

    /** Takes the position a fraction {@code t} of the way from one to another. */
    void between(Pose from, Pose to, double t) {
        ball.between(from.turn(), to.turn(), t);
        drop = from.drop() + (to.drop() - from.drop()) * t;
        ahead = Math.exp(Math.log(from.ahead()) * (1 - t) + Math.log(to.ahead()) * t);
        ahead = Math.max(nearest(), ahead);
    }

    /** The view of an encounter worked out by {@link FocusView}. */
    static Pose of(FocusView v, Point3D encounter) {
        Trackball b = new Trackball();
        b.set(v.right(), v.down(), v.into());
        return new Pose(
                b.get(),
                v.distance() - encounter.dotProduct(v.into()),
                -encounter.dotProduct(v.down()));
    }

    Trackball ball() {
        return ball;
    }

    double ahead() {
        return ahead;
    }

    Point3D earth() {
        return new Point3D(0, drop, ahead);
    }

    /** Distance from the camera to the Earth's center. */
    double distance() {
        return Math.hypot(drop, ahead);
    }

    /** A point given in globe coordinates, as seen from the camera. */
    Point3D see(Point3D globePoint) {
        return ball.rotate(globePoint).add(earth());
    }

    private double surfaceAhead() {
        return Math.sqrt(Math.max(0, CLEAR_R * CLEAR_R - drop * drop));
    }

    private double nearest() {
        return surfaceAhead() + NEAR;
    }

    /** Faster the farther there is to go; zooming out also brings the Earth back to the middle. */
    void zoom(double scrolled) {
        double before = ahead, room = ahead - surfaceAhead();
        ahead += room * (Math.exp(-scrolled * ZOOM) - 1);
        double wanted = Math.max(nearest(), ahead);
        ahead = Math.max(nearest(), Math.min(FAR, ahead));
        if (wanted > before) {
            double slope = drop / before;
            slope =
                    Math.min(
                            slope * before / ahead,
                            slope - RECENTER * Math.log(wanted / before));
            drop = Math.max(0, slope) * ahead;
        } else if (limbBelow(drop) > LIMB) {
            double low = 0, high = drop;
            for (int i = 0; i < 50; i++) {
                double middle = (low + high) / 2;
                if (limbBelow(middle) > LIMB) high = middle;
                else low = middle;
            }
            drop = low;
        }
        ahead = Math.max(nearest(), ahead);
    }

    private double limbBelow(double d) {
        return Math.atan2(d, ahead) - Math.asin(Math.min(1, EARTH_R / Math.hypot(d, ahead)));
    }

    /** The point of the globe in this direction, from the Earth's center; null off the globe. */
    Point3D surface(Point3D direction) {
        Point3D u = direction.normalize(), c = earth();
        double along = u.dotProduct(c),
                disc = along * along - c.dotProduct(c) + EARTH_R * EARTH_R;
        return disc < 0 ? null : u.multiply(along - Math.sqrt(disc)).subtract(c);
    }

    void grab(Point3D direction) {
        pointer = direction.normalize();
        Point3D at = surface(pointer);
        if (at == null) ball.release();
        else ball.hold(at);
    }

    /** Turns the globe about its center so that the point taken hold of follows the pointer. */
    void drag(Point3D direction) {
        if (pointer == null) return;
        Point3D to = direction.normalize(), at = surface(to);
        if (at != null && ball.holding()) ball.moveTo(at);
        else {
            // Off the globe: turn as fast as its edge would follow, and take hold on the way back.
            Point3D axis = to.subtract(pointer).crossProduct(earth().normalize());
            double edge = Math.sqrt(distance() * distance() - EARTH_R * EARTH_R);
            ball.turn(axis, axis.magnitude() * edge / EARTH_R);
            if (at == null) ball.release();
            else ball.hold(at);
        }
        pointer = to;
    }

    void letGo() {
        pointer = null;
        ball.release();
    }
}
