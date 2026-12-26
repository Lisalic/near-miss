package satcol.screen;

import satcol.util.StateVectors;

import java.util.stream.IntStream;

/** Picks the candidates around which a pair's distance has a minimum that may be close enough. */
final class MinimumFinder {
    private final long[] candidates;
    private final Ephemeris ephemeris;
    private final double stepSec, limitKm;

    private MinimumFinder(long[] candidates, Ephemeris ephemeris, ScreeningConfig config) {
        this.candidates = candidates;
        this.ephemeris = ephemeris;
        stepSec = config.stepSec();
        limitKm =
                config.thresholdKm()
                        + CandidateFilter.MAX_ACCELERATION * stepSec * stepSec
                        + CandidateFilter.INTERPOLATION_ERROR_KM;
    }

    /** @param candidates sorted {@link SampleKey}s; the result is a sorted part of them */
    static long[] find(long[] candidates, Ephemeris ephemeris, ScreeningConfig config) {
        return new MinimumFinder(candidates, ephemeris, config).find();
    }

    private long[] find() {
        double[] distances =
                IntStream.range(0, candidates.length)
                        .parallel()
                        .mapToDouble(k -> StateVectors.radius(relativeState(k)))
                        .toArray();
        return IntStream.range(0, candidates.length)
                .parallel()
                .filter(k -> !followed(k - 1) || distances[k] <= distances[k - 1])
                .filter(k -> !followed(k) || distances[k] <= distances[k + 1])
                .filter(k -> distanceOnStraightLine(relativeState(k)) < limitKm)
                .mapToLong(k -> candidates[k])
                .toArray();
    }

    private boolean followed(int k) {
        return k >= 0 && k + 1 < candidates.length && candidates[k + 1] == candidates[k] + 1;
    }

    private double[] relativeState(int k) {
        long key = candidates[k];
        double sec = SampleKey.step(key) * stepSec;
        double[] a = new double[6], b = new double[6];
        ephemeris.interpolate(SampleKey.first(key), sec, a, 0);
        ephemeris.interpolate(SampleKey.second(key), sec, b, 0);
        for (int c = 0; c < 6; c++) a[c] -= b[c];
        return a;
    }

    /** The smallest distance within one step either way if neither object turned. */
    private double distanceOnStraightLine(double[] r) {
        double speed2 = r[3] * r[3] + r[4] * r[4] + r[5] * r[5];
        double sec = speed2 > 0 ? -(r[0] * r[3] + r[1] * r[4] + r[2] * r[5]) / speed2 : 0;
        sec = Math.clamp(sec, -stepSec, stepSec);
        return StateVectors.norm(r[0] + r[3] * sec, r[1] + r[4] * sec, r[2] + r[5] * sec);
    }
}
