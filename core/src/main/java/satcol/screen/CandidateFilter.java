package satcol.screen;

import satcol.util.Cancellation;

import java.util.Arrays;
import java.util.stream.IntStream;
import java.util.stream.LongStream;

/** A fast first pass over interpolated positions. It may keep too many pairs, but misses none. */
final class CandidateFilter {
    /** More than two orbiting objects can accelerate towards each other, in km/s². */
    static final double MAX_ACCELERATION = .01;

    /** More than the interpolation can be off, in km. */
    static final double INTERPOLATION_ERROR_KM = .02;

    private final Ephemeris ephemeris;
    private final boolean[] failed;
    private final int[] only;
    private final boolean[] isOnly;
    private final Cancellation cancellation;
    private final double stepSec, halfStepSec, thresholdKm, driftKm, reachKm;

    /** Null when every pair is compared. */
    private final SpatialGrid grid;

    /** All objects at the current step, six numbers each. */
    private final double[] states;

    private final LongStream.Builder candidates = LongStream.builder();

    private CandidateFilter(
            Ephemeris ephemeris,
            boolean[] failed,
            int[] only,
            ScreeningConfig config,
            Cancellation cancellation) {
        this.ephemeris = ephemeris;
        this.failed = failed;
        this.only = only;
        this.cancellation = cancellation;
        isOnly = new boolean[failed.length];
        if (only != null) for (int i : only) isOnly[i] = true;
        stepSec = config.stepSec();
        halfStepSec = stepSec / 2;
        thresholdKm = config.thresholdKm();
        driftKm = MAX_ACCELERATION * halfStepSec * halfStepSec + INTERPOLATION_ERROR_KM;
        reachKm = thresholdKm + 2 * ephemeris.maxSpeed() * halfStepSec + driftKm;
        states = new double[failed.length * 6];
        grid =
                config.useGrid() && only == null
                        ? new SpatialGrid(failed.length, config.cellFactor() * reachKm)
                        : null;
    }

    /** Sorted {@link SampleKey}s of pairs with one of {@code only}, or of all pairs if null. */
    static long[] find(
            Ephemeris ephemeris,
            boolean[] failed,
            int[] only,
            ScreeningConfig config,
            long firstStep,
            long lastStep,
            Cancellation cancellation) {
        long steps = lastStep - firstStep + 1;
        int parts = (int) Math.min(steps, 4L * Runtime.getRuntime().availableProcessors());
        long[] found =
                IntStream.range(0, parts)
                        .parallel()
                        .mapToObj(
                                part -> {
                                    var filter =
                                            new CandidateFilter(
                                                    ephemeris, failed, only, config, cancellation);
                                    long end = firstStep + steps * (part + 1) / parts;
                                    for (long s = firstStep + steps * part / parts; s < end; s++)
                                        filter.compareAt(s);
                                    return filter.candidates.build();
                                })
                        .flatMapToLong(keys -> keys)
                        .toArray();
        Arrays.parallelSort(found);
        return found;
    }

    private void compareAt(long step) {
        for (int i = 0; i < failed.length; i++) {
            if ((i & 511) == 0) cancellation.check();
            if (!failed[i]) ephemeris.interpolate(i, step * stepSec, states, i * 6);
        }
        if (only != null) compareSome(step);
        else if (grid != null) compareNeighbours(step);
        else compareAll(step);
    }

    private void compareAll(long step) {
        for (int i = 0; i < failed.length; i++) {
            if ((i & 127) == 0) cancellation.check();
            if (failed[i]) continue;
            for (int j = i + 1; j < failed.length; j++) if (!failed[j]) compare(i, j, step);
        }
    }

    private void compareSome(long step) {
        for (int i : only) {
            cancellation.check();
            if (failed[i]) continue;
            for (int j = 0; j < failed.length; j++) {
                boolean twice = isOnly[j] && j <= i;
                if (!failed[j] && !twice) compare(Math.min(i, j), Math.max(i, j), step);
            }
        }
    }

    private void compareNeighbours(long step) {
        grid.clear();
        for (int i = 0; i < failed.length; i++)
            if (!failed[i])
                grid.insert(
                        i,
                        SpatialGrid.cell(
                                grid.index(states[i * 6]),
                                grid.index(states[i * 6 + 1]),
                                grid.index(states[i * 6 + 2])));
        for (int i = 0; i < failed.length; i++) {
            if ((i & 511) == 0) cancellation.check();
            if (failed[i]) continue;
            double x = states[i * 6], y = states[i * 6 + 1], z = states[i * 6 + 2];
            long cx = grid.index(x), cy = grid.index(y), cz = grid.index(z);
            long lastX = cx + after(x, cx), lastY = cy + after(y, cy), lastZ = cz + after(z, cz);
            for (long gx = cx - before(x, cx); gx <= lastX; gx++)
                for (long gy = cy - before(y, cy); gy <= lastY; gy++)
                    for (long gz = cz - before(z, cz); gz <= lastZ; gz++) {
                        int j = grid.first(SpatialGrid.cell(gx, gy, gz));
                        for (; j >= 0; j = grid.next(j)) if (j > i) compare(i, j, step);
                    }
        }
    }

    /** 1 if the cell before this one is within reach, otherwise 0. */
    private int before(double km, long cell) {
        return km - cell * grid.cellKm() < reachKm ? 1 : 0;
    }

    /** 1 if the cell after this one is within reach, otherwise 0. */
    private int after(double km, long cell) {
        return (cell + 1) * grid.cellKm() - km < reachKm ? 1 : 0;
    }

    /** Keeps a pair that is close enough for its relative speed. */
    private void compare(int i, int j, long step) {
        int a = i * 6, b = j * 6;
        double x = states[a] - states[b],
                y = states[a + 1] - states[b + 1],
                z = states[a + 2] - states[b + 2];
        double distance2 = x * x + y * y + z * z;
        if (distance2 >= reachKm * reachKm) return;
        double vx = states[a + 3] - states[b + 3],
                vy = states[a + 4] - states[b + 4],
                vz = states[a + 5] - states[b + 5];
        double speed = Math.sqrt(vx * vx + vy * vy + vz * vz);
        double bound = thresholdKm + speed * halfStepSec + driftKm;
        if (distance2 < bound * bound) candidates.add(SampleKey.of(i, j, step));
    }
}
