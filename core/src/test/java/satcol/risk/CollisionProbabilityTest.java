package satcol.risk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static satcol.risk.CollisionProbability.chan;
import static satcol.risk.CollisionProbability.foster;
import static satcol.risk.CollisionProbability.maxOverScale;

import org.junit.jupiter.api.Test;

import java.util.Random;

class CollisionProbabilityTest {

    @Test
    void zeroMissIsotropicMatchesClosedForm() {
        for (double r : new double[] {0.001, 0.05, 0.3, 1.0, 3.0}) {
            double s = 0.4;
            double exact = 1 - Math.exp(-r * r / (2 * s * s)), tolerance = 1e-10 + 1e-8 * exact;
            var round = new PlaneGaussian(0, 0, s * s, 0, s * s);
            assertEquals(exact, foster(round, r), tolerance, "R=" + r);
            assertEquals(exact, chan(round, r), tolerance, "chan R=" + r);
        }
    }

    @Test
    void fosterMatchesMonteCarloForLargeBodyAndCorrelatedCovariance() {
        double mx = 0.12, my = -0.05, cxx = 0.04, cxy = 0.012, cyy = 0.01, r = 0.1;
        double p = foster(new PlaneGaussian(mx, my, cxx, cxy, cyy), r);

        double l11 = Math.sqrt(cxx), l21 = cxy / l11, l22 = Math.sqrt(cyy - l21 * l21);
        Random rnd = new Random(1);
        int n = 2_000_000, hit = 0;
        for (int i = 0; i < n; i++) {
            double z1 = rnd.nextGaussian(), z2 = rnd.nextGaussian();
            double x = mx + l11 * z1, y = my + l21 * z1 + l22 * z2;
            if (x * x + y * y <= r * r) hit++;
        }
        double mc = hit / (double) n;
        double se = Math.sqrt(mc * (1 - mc) / n);
        assertEquals(mc, p, 4 * se, "foster " + p + " vs MC " + mc);
    }

    @Test
    void chanAgreesWithFosterWhenBodyIsSmall() {
        double[][] cases = {
            {1.0, 0.0, 0.25, 0.0, 0.01, 0.01},
            {0.3, 0.2, 0.5, 0.1, 0.09, 0.005},
            {2.5, -1.0, 4.0, -0.5, 1.0, 0.02},
        };
        for (double[] c : cases) {
            var gaussian = new PlaneGaussian(c[0], c[1], c[2], c[3], c[4]);
            double f = foster(gaussian, c[5]), ch = chan(gaussian, c[5]);
            assertTrue(f > 0);
            assertEquals(f, ch, 0.01 * f, "foster " + f + " chan " + ch);
        }
    }

    @Test
    void maxOverScaleMatchesSmallBodyClosedForm() {
        double s1 = 0.3, s2 = 0.1, phi = Math.toRadians(30);
        double c = Math.cos(phi), s = Math.sin(phi);
        double cxx = c * c * s1 * s1 + s * s * s2 * s2;
        double cyy = s * s * s1 * s1 + c * c * s2 * s2;
        double cxy = c * s * (s1 * s1 - s2 * s2);
        double r = 0.002;
        var gaussian = new PlaneGaussian(1, 0, cxx, cxy, cyy);
        CollisionProbability.Max m = maxOverScale(gaussian, r);
        double m1 = c * 1, m2 = -s * 1;
        double q = m1 * m1 / (s1 * s1) + m2 * m2 / (s2 * s2);
        double closed = r * r / (s1 * s2 * q * Math.E);
        assertEquals(closed, m.probability(), 1e-3 * closed);
        assertEquals(Math.sqrt(q / 2), m.scale(), 1e-3 * m.scale());

        double k = m.scale();
        assertTrue(foster(gaussian.scaled(1.2 * k), r) < m.probability());
        assertTrue(foster(gaussian.scaled(.8 * k), r) < m.probability());
    }

    @Test
    void maxOverScaleNumericalBranchAgreesWithClosedFormBoundary() {
        double cxx = 0.09, cxy = 0.0, cyy = 0.01, miss = 1.0;
        var gaussian = new PlaneGaussian(miss, 0, cxx, cxy, cyy);
        var p = gaussian.principal();
        double q = miss * miss / (p.sigmaMajor() * p.sigmaMajor());
        double k0 = Math.sqrt(q / 2);
        double rClosed = 0.019 * k0 * p.sigmaMinor(), rNum = 0.021 * k0 * p.sigmaMinor();
        CollisionProbability.Max a = maxOverScale(gaussian, rClosed);
        CollisionProbability.Max b = maxOverScale(gaussian, rNum);
        double scaled = a.probability() * (rNum * rNum) / (rClosed * rClosed);
        assertEquals(scaled, b.probability(), 2e-3 * scaled);
    }

    @Test
    void encounterPlaneGeometry() {
        double[] a = {7000.8, 0, 0, 0, 7.5, 0};
        double[] b = {7000.0, 0, 0, 0, 0, 7.5};
        EncounterPlane e = new EncounterPlane(a, b);
        assertEquals(0.8, e.missKm(), 1e-12);
        assertEquals(7.5 * Math.sqrt(2), e.speedKmS(), 1e-12);
        assertEquals(90, EncounterPlane.crossingAngleDeg(a, b), 1e-9);

        double[] iso = {0.04, 0, 0, 0, 0.04, 0, 0, 0, 0.04};
        PlaneGaussian p = e.gaussian(iso, new double[9]);
        assertEquals(0.04, p.varX(), 1e-15);
        assertEquals(0.0, p.covXY(), 1e-15);
        assertEquals(0.04, p.varY(), 1e-15);

        double[] radial = EncounterPlane.covariance(b, new double[] {0.1, 0, 0});
        PlaneGaussian q = e.gaussian(new double[9], radial);
        assertEquals(0.01, q.varX(), 1e-15);
        assertEquals(0.0, q.varY(), 1e-15);
    }

    @Test
    void assessCombinesModelAndGeometry() {
        double[] a = {7000.2, 0, 0, 0, 7.5, 0.1};
        double[] b = {7000.0, 0, 0, 0, -7.5, 0.1};
        Risk r = Risk.assess(a, b, 1.0, 2.0, 0.01, CovarianceModel.TLE_DEFAULT);
        assertEquals(0.2, r.missKm(), 1e-12);
        assertTrue(r.probability() > 0 && r.probability() < 1);
        assertTrue(
                r.maxProbability() >= r.probability(),
                "max over scale bounds the assumed-σ value for the same shape family");
        assertEquals(r.probability(), r.chanProbability(), 0.02 * r.probability());
    }
}
