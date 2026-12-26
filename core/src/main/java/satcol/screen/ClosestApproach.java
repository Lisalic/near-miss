package satcol.screen;

import org.hipparchus.analysis.solvers.BrentSolver;

import satcol.propagate.Sgp4;
import satcol.util.Cancellation;
import satcol.util.StateVectors;

public record ClosestApproach(double sec, double[] stateA, double[] stateB) {
    private static final double TIME_ACCURACY_SEC = 1e-6;
    private static final int MAX_EVALUATIONS = 100;

    public double missKm() {
        return StateVectors.distance(stateA, stateB);
    }

    public double speedKmS() {
        return StateVectors.relativeSpeed(stateA, stateB);
    }

    /** The closest approach between two times; null if the distance has no minimum there. */
    public static ClosestApproach find(Sgp4 a, Sgp4 b, double lo, double hi) {
        return find(a, b, lo, hi, lo, hi);
    }

    public static ClosestApproach find(
            Sgp4 a, Sgp4 b, double lo, double hi, double minSec, double maxSec) {
        return find(a, b, lo, hi, minSec, maxSec, new Cancellation(null));
    }

    /** Moves the interval {@code lo} to {@code hi} towards the minimum, within the outer limits. */
    static ClosestApproach find(
            Sgp4 a,
            Sgp4 b,
            double lo,
            double hi,
            double minSec,
            double maxSec,
            Cancellation cancellation) {
        if (!(minSec <= lo && lo < hi && hi <= maxSec)
                || Double.isInfinite(minSec)
                || Double.isInfinite(maxSec))
            throw new IllegalArgumentException("invalid search interval");
        double width = hi - lo, rateLo = closingRate(a, b, lo), rateHi = closingRate(a, b, hi);
        // The minimum is where the objects stop closing in and start to move apart.
        while (!(rateLo <= 0 && rateHi >= 0)) {
            cancellation.check();
            if (rateLo < 0 && hi < maxSec) {
                lo = hi;
                rateLo = rateHi;
                hi = Math.min(maxSec, hi + width);
                rateHi = closingRate(a, b, hi);
            } else if (rateHi > 0 && lo > minSec) {
                hi = lo;
                rateHi = rateLo;
                lo = Math.max(minSec, lo - width);
                rateLo = closingRate(a, b, lo);
            } else return null;
        }
        if (rateLo == 0 && rateHi == 0) return null;
        double sec;
        if (rateLo == 0) sec = lo;
        else if (rateHi == 0) sec = hi;
        else {
            try {
                sec =
                        new BrentSolver(TIME_ACCURACY_SEC)
                                .solve(MAX_EVALUATIONS, t -> closingRate(a, b, t), lo, hi);
            } catch (RuntimeException ex) {
                return null;
            }
        }
        return new ClosestApproach(sec, a.stateAt(sec), b.stateAt(sec));
    }

    private static double closingRate(Sgp4 a, Sgp4 b, double sec) {
        return StateVectors.closingRate(a.stateAt(sec), b.stateAt(sec));
    }
}
