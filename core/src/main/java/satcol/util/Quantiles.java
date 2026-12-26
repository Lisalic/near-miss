package satcol.util;

import java.util.Arrays;
import java.util.stream.DoubleStream;

/** Quantiles of a set of numbers; NaN if there are none. */
public final class Quantiles {
    private final double[] sorted;

    public Quantiles(DoubleStream values) {
        sorted = values.sorted().toArray();
    }

    /** @param p from 0, the smallest, to 1, the largest */
    public double at(double p) {
        if (sorted.length == 0) return Double.NaN;
        return sorted[(int) Math.min(sorted.length - 1, Math.floor(p * (sorted.length - 1) + .5))];
    }

    public double median() {
        return at(.5);
    }

    public double max() {
        return at(1);
    }

    public int count() {
        return sorted.length;
    }

    public double shareUpTo(double limit) {
        return Arrays.stream(sorted).filter(v -> v <= limit).count() / (double) sorted.length;
    }
}
