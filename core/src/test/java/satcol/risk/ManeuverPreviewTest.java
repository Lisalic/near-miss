package satcol.risk;

import static org.junit.jupiter.api.Assertions.*;

import org.hipparchus.geometry.euclidean.threed.Vector3D;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

class ManeuverPreviewTest {
    private final double[] a = {7000, 0, 0, 0, Math.sqrt(TwoBody.MU / 7000), 0};

    private double[] secondary() {
        return new double[] {7000.142, 0, 0, 0, 0, a[4]};
    }

    private ManeuverPreview preview(double[] b, double dvMps, double leadOrbits) {
        var encounter =
                new ManeuverPreview.Encounter(a, b, 0, 0, .01, CovarianceModel.SOCRATES);
        return ManeuverPreview.ofFirst(encounter, dvMps, leadOrbits);
    }

    @Test
    void circularOrbitReturnsAfterOnePeriodAndPreservesEnergy() {
        double[] p = TwoBody.propagate(a, TwoBody.periodSec(a));
        assertArrayEquals(a, p, 1e-8);
        double[] quarter = TwoBody.propagate(a, TwoBody.periodSec(a) / 4);
        assertEquals(7000, quarter[1], 1e-8);
        assertEquals(-a[4], quarter[3], 1e-10);
        assertArrayEquals(a, TwoBody.propagate(quarter, -TwoBody.periodSec(a) / 4), 1e-8);
    }

    @Test
    void zeroBurnPreservesMissAndProbabilityAndRtn() {
        var r = preview(secondary(), 0, 3);
        assertEquals(.142, r.missKm(), 1e-9);
        assertEquals(
                Risk.probability(
                                a, secondary(), 0, 0, .01, CovarianceModel.SOCRATES),
                r.pc(),
                1e-12);
        assertArrayEquals(new double[] {.142, 0, 0}, r.rtnKm(), 1e-9);
        assertArrayEquals(new double[] {0, 0, 0}, r.shiftKm(), 1e-9);
    }

    @Test
    void impulseIsProgradeAndRecomputedTcaIsStationary() {
        double[] before = TwoBody.propagate(a, -3 * TwoBody.periodSec(a)),
                after = ManeuverPreview.burn(a, .85, 3);
        double dot = 0, dv2 = 0;
        for (int i = 3; i < 6; i++) {
            double d = after[i] - before[i];
            dot += d * before[i];
            dv2 += d * d;
        }
        assertEquals(.00085, Math.sqrt(dv2), 1e-12);
        assertTrue(dot > 0);
        var r = preview(secondary(), .85, 3);
        double derivative = 0;
        for (int i = 0; i < 3; i++)
            derivative += (r.stateB()[i] - r.stateA()[i]) * (r.stateB()[i + 3] - r.stateA()[i + 3]);
        assertEquals(0, derivative, 2e-5);
        assertTrue(r.missKm() > .142);
        assertTrue(
                r.pc()
                        < Risk.probability(
                                a, secondary(), 0, 0, .01, CovarianceModel.SOCRATES));
    }

    @Test
    void aNegativeBurnSlowsTheObjectAndMovesTheApproachTheOtherWay() {
        double[] before = TwoBody.propagate(a, -2 * TwoBody.periodSec(a)),
                after = ManeuverPreview.burn(a, -.05, 2);
        for (int i = 3; i < 6; i++)
            assertEquals(before[i] * (1 - .00005 / a[4]), after[i], 1e-9);
        var slower = preview(secondary(), -.05, 2);
        var faster = preview(secondary(), .05, 2);
        // A slower object drops to a lower, quicker orbit and is ahead one or more orbits later.
        assertTrue(slower.shiftKm()[1] > 0 && faster.shiftKm()[1] < 0);
        assertEquals(-faster.shiftKm()[1], slower.shiftKm()[1], .01);
    }

    @Test
    void slowProbabilityIsUnknownAndInvalidControlsAreRejected() {
        double[] slow = {7000.142, 0, 0, 0, a[4] + .001, 0};
        assertNull(preview(slow, 0, 1).pc());
        for (double bad : new double[] {Double.NaN, -3, 3})
            assertThrows(IllegalArgumentException.class, () -> ManeuverPreview.burn(a, bad, 1));
        assertThrows(IllegalArgumentException.class, () -> ManeuverPreview.burn(a, 1, 61));
    }

    @Test
    void keplerPropagationMatchesIndependentRk4Integration() {
        double[] state = a.clone();
        state[3] = .2;
        state[4] -= .15;
        double[] reference = state.clone();
        double step = 2;
        for (int i = 0; i < 900; i++) reference = rk4(reference, step);
        assertArrayEquals(reference, TwoBody.propagate(state, 1800), 2e-7);
    }

    private static double[] derivative(double[] s) {
        double r = Math.sqrt(s[0] * s[0] + s[1] * s[1] + s[2] * s[2]),
                k = -TwoBody.MU / (r * r * r);
        return new double[] {s[3], s[4], s[5], k * s[0], k * s[1], k * s[2]};
    }

    private static double[] plus(double[] a, double[] b, double k) {
        double[] r = a.clone();
        for (int i = 0; i < 6; i++) r[i] += k * b[i];
        return r;
    }

    private static double[] rk4(double[] s, double h) {
        double[] a = derivative(s),
                b = derivative(plus(s, a, h / 2)),
                c = derivative(plus(s, b, h / 2)),
                d = derivative(plus(s, c, h));
        double[] r = s.clone();
        for (int i = 0; i < 6; i++) r[i] += h * (a[i] + 2 * b[i] + 2 * c[i] + d[i]) / 6;
        return r;
    }

    @Test
    void theWholeOrbitIsSmoothAlsoWhenItIsStretched() {
        double[] round = {7000, 0, 0, 0, 5, 5.7}, stretched = {6700, 0, 900, -2, 9.6, 2};
        for (double[] state : List.of(round, stretched)) {
            var path = TwoBody.path(state);
            assertArrayEquals(
                    Arrays.copyOf(state, 3), path.getFirst(), 1e-6, "starts at the object");
            assertArrayEquals(path.getFirst(), path.getLast(), 1e-6);
            double sharpest = 0;
            for (int i = 2; i < path.size(); i++) {
                double[] a = path.get(i - 2), b = path.get(i - 1), c = path.get(i);
                var in = new Vector3D(b[0] - a[0], b[1] - a[1], b[2] - a[2]);
                var out = new Vector3D(c[0] - b[0], c[1] - b[1], c[2] - b[2]);
                sharpest = Math.max(sharpest, Vector3D.angle(in, out));
            }
            assertTrue(Math.toDegrees(sharpest) < 1.6, "corner of " + Math.toDegrees(sharpest) + "°");
            // Every point lies on the orbit that the propagation follows.
            double[] later = TwoBody.propagate(state, TwoBody.periodSec(state) * .37);
            double nearest =
                    path.stream()
                            .mapToDouble(p -> Math.hypot(Math.hypot(p[0] - later[0], p[1] - later[1]), p[2] - later[2]))
                            .min()
                            .orElseThrow();
            assertTrue(nearest < 1.1 * Math.PI / 240 * 50000, "off by " + nearest);
        }
    }
}
