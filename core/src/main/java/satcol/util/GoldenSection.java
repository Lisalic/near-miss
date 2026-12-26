package satcol.util;

import java.util.function.DoubleUnaryOperator;

/** Golden-section search for the highest point of a function with a single peak. */
public final class GoldenSection {
    private static final double RATIO = (Math.sqrt(5) - 1) / 2;

    private GoldenSection() {}

    public static double maximize(DoubleUnaryOperator f, double lo, double hi, double tolerance) {
        double a = hi - RATIO * (hi - lo), b = lo + RATIO * (hi - lo);
        double fa = f.applyAsDouble(a), fb = f.applyAsDouble(b);
        while (hi - lo > tolerance) {
            if (fa < fb) {
                lo = a;
                a = b;
                fa = fb;
                b = lo + RATIO * (hi - lo);
                fb = f.applyAsDouble(b);
            } else {
                hi = b;
                b = a;
                fb = fa;
                a = hi - RATIO * (hi - lo);
                fa = f.applyAsDouble(a);
            }
        }
        return (lo + hi) / 2;
    }
}
