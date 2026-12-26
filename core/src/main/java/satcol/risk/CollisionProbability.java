package satcol.risk;

import org.hipparchus.special.Erf;

import satcol.util.GoldenSection;

import java.util.function.DoubleUnaryOperator;

/** The probability that a Gaussian relative position lies within the combined radius (km). */
public final class CollisionProbability {
    private static final double SQRT2 = Math.sqrt(2);

    /** With a body this small against the narrower σ the density across it is constant. */
    private static final double SMALL_BODY = .02;

    /** Largest probability and the scale of the covariance at which it occurs. */
    public record Max(double probability, double scale) {
        private static final Max CERTAIN = new Max(1, 0);
    }

    private CollisionProbability() {}

    /** Error functions along one axis, Gauss–Legendre panels along the other (x = R·sin θ). */
    public static double foster(PlaneGaussian gaussian, double radiusKm) {
        var g = gaussian.principal();
        int panels = Math.clamp((long) Math.ceil(8 * radiusKm / g.sigmaMinor()), 8, 4000);
        double width = Math.PI / panels, sum = 0;
        for (int panel = 0; panel < panels; panel++) {
            double from = -Math.PI / 2 + panel * width;
            for (int i = 0; i < GaussLegendre.POINTS; i++) {
                double angle = from + width * (GaussLegendre.NODES[i] + 1) / 2;
                double cos = Math.cos(angle), halfChord = radiusKm * cos;
                double u = (radiusKm * Math.sin(angle) - g.meanMajor()) / g.sigmaMajor();
                double density =
                        Math.exp(-.5 * u * u) / (Math.sqrt(2 * Math.PI) * g.sigmaMajor());
                if (density == 0) continue;
                double acrossChord =
                        .5
                                * Erf.erf(
                                        (-halfChord - g.meanMinor()) / (SQRT2 * g.sigmaMinor()),
                                        (halfChord - g.meanMinor()) / (SQRT2 * g.sigmaMinor()));
                sum +=
                        GaussLegendre.WEIGHTS[i]
                                * width
                                / 2
                                * radiusKm
                                * cos
                                * density
                                * acrossChord;
            }
        }
        return Math.clamp(sum, 0, 1);
    }

    /** Chan's series for an equivalent circular Gaussian: fast, good for small bodies. */
    public static double chan(PlaneGaussian gaussian, double radiusKm) {
        var g = gaussian.principal();
        double u = radiusKm * radiusKm / (g.sigmaMajor() * g.sigmaMinor());
        double v = g.mahalanobis2();
        double sum = 0, vTerm = 1, uTerm = 1, uSum = 0;
        for (int m = 0; m < 500; m++) {
            if (m > 0) {
                vTerm *= v / 2 / m;
                uTerm *= u / 2 / m;
            }
            uSum += uTerm;
            double term = vTerm * (1 - Math.exp(-u / 2) * uSum);
            sum += term;
            if (m > v / 2 + 5 && term < 1e-17 * Math.max(sum, 1e-300)) break;
        }
        return Math.clamp(Math.exp(-v / 2) * sum, 0, 1);
    }

    /** The most over all sizes of the covariance, with its shape and direction as given. */
    public static Max maxOverScale(PlaneGaussian gaussian, double radiusKm) {
        if (gaussian.miss() <= radiusKm) return Max.CERTAIN;
        var g = gaussian.principal();
        double q = g.mahalanobis2(), scale = Math.sqrt(q / 2);
        if (radiusKm < SMALL_BODY * scale * g.sigmaMinor())
            return new Max(
                    radiusKm * radiusKm / (g.sigmaMajor() * g.sigmaMinor() * q * Math.E), scale);
        return maxNear(scale, k -> foster(gaussian.scaled(k), radiusKm));
    }

    /** The most over all sizes and directions: the major axis lies along the miss. */
    public static Max maxOverScaleAndOrientation(
            double missKm, double aspectRatio, double radiusKm) {
        if (missKm <= radiusKm) return Max.CERTAIN;
        double minor = missKm / (SQRT2 * aspectRatio);
        if (radiusKm < SMALL_BODY * minor)
            return new Max(aspectRatio * radiusKm * radiusKm / (Math.E * missKm * missKm), minor);
        return maxNear(
                minor,
                s ->
                        foster(
                                new PlaneGaussian(
                                        missKm, 0, aspectRatio * aspectRatio * s * s, 0, s * s),
                                radiusKm));
    }

    /** Searches within a factor of e³ of the scale that is best for a small body. */
    private static Max maxNear(double scale, DoubleUnaryOperator probability) {
        double center = Math.log(scale);
        double best =
                Math.exp(
                        GoldenSection.maximize(
                                log -> probability.applyAsDouble(Math.exp(log)),
                                center - 3,
                                center + 3,
                                1e-5));
        return new Max(probability.applyAsDouble(best), best);
    }

    /** Nodes and weights on [-1, 1], by Newton's method on the Legendre polynomial. */
    private static final class GaussLegendre {
        static final int POINTS = 16;
        static final double[] NODES = new double[POINTS], WEIGHTS = new double[POINTS];

        static {
            for (int i = 0; i < POINTS; i++) {
                double x = Math.cos(Math.PI * (i + .75) / (POINTS + .5)), slope, change;
                int steps = 0;
                do {
                    double previous = 1, value = x;
                    for (int k = 2; k <= POINTS; k++) {
                        double next = ((2 * k - 1) * x * value - (k - 1) * previous) / k;
                        previous = value;
                        value = next;
                    }
                    slope = POINTS * (x * value - previous) / (x * x - 1);
                    change = value / slope;
                    x -= change;
                } while (Math.abs(change) >= 1e-16 && ++steps < 100);
                NODES[i] = x;
                WEIGHTS[i] = 2 / ((1 - x * x) * slope * slope);
            }
        }
    }
}
