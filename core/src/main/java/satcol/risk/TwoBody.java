package satcol.risk;

import static satcol.util.StateVectors.position;
import static satcol.util.StateVectors.velocity;

import org.hipparchus.geometry.euclidean.threed.Vector3D;
import org.orekit.frames.FramesFactory;
import org.orekit.orbits.CartesianOrbit;
import org.orekit.propagation.analytical.KeplerianPropagator;
import org.orekit.time.AbsoluteDate;
import org.orekit.utils.PVCoordinates;

import satcol.util.StateVectors;
import satcol.util.UtcTime;

/** Motion around a point-like Earth: good enough for a few orbits around a close approach. */
public final class TwoBody {
    /** km³/s² */
    public static final double MU = 398600.4418;

    private static final double MIN_RADIUS_KM = 6378, MAX_RADIUS_KM = 100000;
    private static final double MAX_SEC = 7 * UtcTime.DAY_SEC;

    private TwoBody() {}

    /** @throws IllegalArgumentException unless the state belongs to a closed orbit around Earth */
    public static void requireOrbit(double[] state) {
        StateVectors.requireFinite(state);
        double r = StateVectors.radius(state), v = StateVectors.speed(state);
        if (r < MIN_RADIUS_KM || r > MAX_RADIUS_KM || v <= 0 || v >= Math.sqrt(2 * MU / r))
            throw new IllegalArgumentException(
                    "Preview requires a bound Earth orbit above the surface");
        if (position(state).crossProduct(velocity(state)).getNorm() < 1e-6)
            throw new IllegalArgumentException("Degenerate orbital plane");
    }

    public static double periodSec(double[] state) {
        requireOrbit(state);
        double v = StateVectors.speed(state);
        double axis = 1 / (2 / StateVectors.radius(state) - v * v / MU);
        return 2 * Math.PI * Math.sqrt(axis * axis * axis / MU);
    }

    public static double[] propagate(double[] state, double sec) {
        requireOrbit(state);
        if (!Double.isFinite(sec) || Math.abs(sec) > MAX_SEC)
            throw new IllegalArgumentException("Propagation outside the seven-day preview bound");
        if (sec == 0) return state.clone();
        // The frame and date don't matter for the motion, but Orekit needs some.
        var frame = FramesFactory.getEME2000();
        var date = AbsoluteDate.J2000_EPOCH;
        var orbit =
                new CartesianOrbit(
                        new PVCoordinates(
                                position(state).scalarMultiply(1000),
                                velocity(state).scalarMultiply(1000)),
                        frame,
                        date,
                        MU * 1e9);
        var pv = new KeplerianPropagator(orbit).getPVCoordinates(date.shiftedBy(sec), frame);
        Vector3D p = pv.getPosition().scalarMultiply(.001),
                v = pv.getVelocity().scalarMultiply(.001);
        return new double[] {p.getX(), p.getY(), p.getZ(), v.getX(), v.getY(), v.getZ()};
    }

    /** The way from the first object to the second along the first's R, T and N axes. */
    public static double[] rtnOffset(double[] from, double[] to) {
        Vector3D offset = position(to).subtract(position(from)),
                radial = position(from).normalize(),
                normal = position(from).crossProduct(velocity(from)).normalize(),
                transverse = normal.crossProduct(radial);
        return new double[] {
            offset.dotProduct(radial), offset.dotProduct(transverse), offset.dotProduct(normal)
        };
    }
}
