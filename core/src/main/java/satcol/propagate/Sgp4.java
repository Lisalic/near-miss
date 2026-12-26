package satcol.propagate;

import org.orekit.propagation.analytical.tle.TLE;
import org.orekit.propagation.analytical.tle.TLEPropagator;
import org.orekit.time.AbsoluteDate;
import org.orekit.time.TimeScalesFactory;
import org.orekit.utils.PVCoordinates;

import satcol.OrekitSetup;
import satcol.catalog.GpElements;
import satcol.util.StateVectors;
import satcol.util.UtcTime;

import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** One object's path in TEME. Not thread-safe: use one instance per thread. */
public final class Sgp4 {
    private static final double REV_PER_DAY2 = Math.PI / 1.86624e9;
    private static final double REV_PER_DAY3 = Math.PI / 5.3747712e13;
    private static final Pattern LAUNCH = Pattern.compile("(\\d{4})-(\\d{3})([A-Z]{0,3})");

    private static final double EARTH_RADIUS_KM = 6378.135;

    /** Slightly above escape speed at the surface. */
    private static final double MAX_SPEED_KMS = 11.5;

    /** A path that counts from a time on, added or subtracted. */
    private record Term(TLEPropagator path, double fromSec, double weight) {}

    private final AbsoluteDate start;
    private final double epochSec;
    private final Term[] terms;

    public Sgp4(GpElements elements, AbsoluteDate start) {
        this(elements, start, List.of());
    }

    /** @param burns in the order of their times; see {@link BurnedOrbits} */
    Sgp4(GpElements elements, AbsoluteDate start, List<BurnedOrbits.FittedBurn> burns) {
        TLE tle = toTle(elements);
        this.start = start;
        this.epochSec = tle.getDate().durationFrom(start);
        terms = new Term[1 + 2 * burns.size()];
        int n = 0;
        terms[n++] = term(tle, Double.NEGATIVE_INFINITY, 1);
        for (var b : burns) {
            terms[n++] = term(b.burned(), b.atSec(), 1);
            terms[n++] = term(b.unburned(), b.atSec(), -1);
        }
    }

    private static Term term(TLE tle, double fromSec, double weight) {
        return new Term(TLEPropagator.selectExtrapolator(tle), fromSec, weight);
    }

    public double[] stateAt(double sec) {
        double[] state = new double[6];
        stateAt(sec, state);
        return state;
    }

    /** Writes the state to {@code out}, for loops that would otherwise create many arrays. */
    public void stateAt(double sec, double[] out) {
        AbsoluteDate date = start.shiftedBy(sec);
        Arrays.fill(out, 0);
        for (Term term : terms) {
            if (term.fromSec > sec) break;
            PVCoordinates pv = term.path.getPVCoordinates(date);
            var p = pv.getPosition();
            var v = pv.getVelocity();
            double km = term.weight * 1e-3;
            out[0] += p.getX() * km;
            out[1] += p.getY() * km;
            out[2] += p.getZ() * km;
            out[3] += v.getX() * km;
            out[4] += v.getY() * km;
            out[5] += v.getZ() * km;
        }
    }

    /** The age of the elements at a time, in days; below zero before their epoch. */
    public double elementAgeDays(double sec) {
        return (sec - epochSec) / UtcTime.DAY_SEC;
    }

    /** After a decay, Orekit's SGP4 returns absurd states instead of failing. */
    public static boolean isPhysical(double[] state) {
        double radius = StateVectors.radius(state), speed = StateVectors.speed(state);
        return Double.isFinite(radius) && radius >= EARTH_RADIUS_KM && speed < MAX_SPEED_KMS;
    }

    public static TLE toTle(GpElements e) {
        OrekitSetup.init();
        Matcher launch = LAUNCH.matcher(e.objectId() == null ? "" : e.objectId().trim());
        boolean known = launch.matches();
        return new TLE(
                e.noradId(),
                e.classification(),
                known ? Integer.parseInt(launch.group(1)) : 0,
                known ? Integer.parseInt(launch.group(2)) : 0,
                known ? launch.group(3) : "",
                e.ephemerisType(),
                e.elementSetNo(),
                UtcTime.orekit(e.epoch()),
                e.meanMotion() * 2 * Math.PI / UtcTime.DAY_SEC,
                e.meanMotionDot() * REV_PER_DAY2,
                e.meanMotionDdot() * REV_PER_DAY3,
                e.eccentricity(),
                Math.toRadians(e.inclination()),
                Math.toRadians(e.argPerigee()),
                Math.toRadians(e.raan()),
                Math.toRadians(e.meanAnomaly()),
                e.revAtEpoch(),
                e.bstar(),
                TimeScalesFactory.getUTC());
    }
}
