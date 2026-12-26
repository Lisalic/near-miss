package satcol.risk;

import org.hipparchus.analysis.solvers.BrentSolver;

import satcol.util.StateVectors;
import satcol.util.UtcTime;

import java.util.function.DoubleFunction;
import java.util.function.DoubleUnaryOperator;

/** A burn's effect by {@link TwoBody} motion. Slow encounters have a null pc and NaN sigmas. */
public record ManeuverPreview(
        double[] stateA,
        double[] stateB,
        double tcaShiftSec,
        double missKm,
        double speedKmS,
        Double pc,
        double[] rtnKm,
        double[] shiftKm,
        double burnOffsetSec,
        double periodSec,
        double sigmaMajorKm,
        double sigmaMinorKm) {

    public static final double MAX_DV_MPS = 2.5, MAX_LEAD_ORBITS = 60;

    /** The new closest approach is looked for this long before and after the original one. */
    private static final int WINDOW_SEC = 600, STEP_SEC = 20;

    public record Encounter(
            double[] stateA,
            double[] stateB,
            double ageDaysA,
            double ageDaysB,
            double radiusKm,
            CovarianceModel covariance) {
        public Encounter {
            TwoBody.requireOrbit(stateA);
            TwoBody.requireOrbit(stateB);
            if (!(radiusKm > 0 && radiusKm <= 10)
                    || covariance == null
                    || !Double.isFinite(ageDaysA)
                    || !Double.isFinite(ageDaysB))
                throw new IllegalArgumentException("Invalid risk assumptions");
        }

        private Encounter swapped() {
            return new Encounter(stateB, stateA, ageDaysB, ageDaysA, radiusKm, covariance);
        }
    }

    public static boolean isAllowed(double dvMps, double leadOrbits) {
        return Math.abs(dvMps) <= MAX_DV_MPS && leadOrbits > 0 && leadOrbits <= MAX_LEAD_ORBITS;
    }

    /** A burn of the first object, {@code leadOrbits} of its orbits before the closest approach. */
    public static ManeuverPreview ofFirst(Encounter encounter, double dvMps, double leadOrbits) {
        double[] a = encounter.stateA, b = encounter.stateB;
        requireAllowed(dvMps, leadOrbits);
        double period = TwoBody.periodSec(a), burnAt = -leadOrbits * period;
        double[] from = dvMps == 0 ? a : burn(a, dvMps, leadOrbits);
        double fromSec = dvMps == 0 ? 0 : burnAt;
        DoubleFunction<double[]> pathA = t -> TwoBody.propagate(from, t - fromSec);
        double tca = closestApproach(pathA, t -> TwoBody.propagate(b, t));
        // Without a burn the original time stands, not the solver's within its tolerance.
        if (dvMps == 0) tca = nearerOf(0, tca, a, b);
        double[] newA = pathA.apply(tca), newB = TwoBody.propagate(b, tca);
        double speed = StateVectors.relativeSpeed(newA, newB);
        double days = tca / UtcTime.DAY_SEC;
        Risk risk =
                speed < Risk.SLOW_KMS
                        ? null
                        : Risk.assess(
                                newA,
                                newB,
                                encounter.ageDaysA + days,
                                encounter.ageDaysB + days,
                                encounter.radiusKm,
                                encounter.covariance);
        double[] shifted = pathA.apply(0);
        return new ManeuverPreview(
                newA,
                newB,
                tca,
                StateVectors.distance(newA, newB),
                speed,
                risk == null ? null : risk.probability(),
                TwoBody.rtnOffset(newA, newB),
                new double[] {shifted[0] - a[0], shifted[1] - a[1], shifted[2] - a[2]},
                burnAt,
                period,
                risk == null ? Double.NaN : risk.sigmaMajorKm(),
                risk == null ? Double.NaN : risk.sigmaMinorKm());
    }

    public static ManeuverPreview ofSecond(Encounter encounter, double dvMps, double leadOrbits) {
        var p = ofFirst(encounter.swapped(), dvMps, leadOrbits);
        return new ManeuverPreview(
                p.stateB,
                p.stateA,
                p.tcaShiftSec,
                p.missKm,
                p.speedKmS,
                p.pc,
                TwoBody.rtnOffset(p.stateB, p.stateA),
                p.shiftKm,
                p.burnOffsetSec,
                p.periodSec,
                p.sigmaMajorKm,
                p.sigmaMinorKm);
    }

    static double[] burn(double[] stateAtTca, double dvMps, double leadOrbits) {
        requireAllowed(dvMps, leadOrbits);
        double[] s =
                TwoBody.propagate(stateAtTca, -TwoBody.periodSec(stateAtTca) * leadOrbits);
        var change = StateVectors.velocity(s).normalize().scalarMultiply(dvMps / 1000);
        s[3] += change.getX();
        s[4] += change.getY();
        s[5] += change.getZ();
        return s;
    }

    private static void requireAllowed(double dvMps, double leadOrbits) {
        if (!isAllowed(dvMps, leadOrbits))
            throw new IllegalArgumentException(
                    "Use Δv −2.5 to 2.5 m/s and a burn up to 60 orbits before");
    }

    private static double closestApproach(
            DoubleFunction<double[]> pathA, DoubleFunction<double[]> pathB) {
        double nearest = 0, least = StateVectors.distance(pathA.apply(0), pathB.apply(0));
        for (int t = -WINDOW_SEC; t <= WINDOW_SEC; t += STEP_SEC) {
            double distance = StateVectors.distance(pathA.apply(t), pathB.apply(t));
            if (distance < least) {
                least = distance;
                nearest = t;
            }
        }
        if (Math.abs(nearest) >= WINDOW_SEC)
            throw new IllegalArgumentException(
                    "Shifted TCA is outside the ±10 minute local assessment window");
        double lo = nearest - STEP_SEC, hi = nearest + STEP_SEC;
        DoubleUnaryOperator rate =
                t -> StateVectors.closingRate(pathA.apply(t), pathB.apply(t));
        if (rate.applyAsDouble(lo) > 0 || rate.applyAsDouble(hi) < 0)
            throw new IllegalArgumentException(
                    "Cannot bracket a stationary local closest approach");
        return new BrentSolver(1e-9).solve(100, rate::applyAsDouble, lo, hi);
    }

    private static double nearerOf(double t, double other, double[] a, double[] b) {
        double d = distance2(a, b, t), dOther = distance2(a, b, other);
        return d <= dOther + 1e-14 ? t : other;
    }

    private static double distance2(double[] a, double[] b, double t) {
        double d = StateVectors.distance(TwoBody.propagate(a, t), TwoBody.propagate(b, t));
        return d * d;
    }
}
