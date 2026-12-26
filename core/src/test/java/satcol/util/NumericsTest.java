package satcol.util;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.stream.DoubleStream;

class NumericsTest {
    @Test
    void goldenSectionFindsAPeakInsideOrAtTheEdge() {
        assertEquals(2, GoldenSection.maximize(x -> -(x - 2) * (x - 2), -5, 7, 1e-6), 1e-5);
        assertEquals(7, GoldenSection.maximize(x -> x, -5, 7, 1e-6), 1e-5);
    }

    @Test
    void quantilesTakeTheNearestValue() {
        var q = new Quantiles(DoubleStream.of(5, 1, 3, 2, 4));
        assertEquals(1, q.at(0));
        assertEquals(3, q.median());
        assertEquals(5, q.max());
        assertEquals(.4, q.shareUpTo(2.5));
        assertTrue(Double.isNaN(new Quantiles(DoubleStream.empty()).median()));
    }

    @Test
    void stateVectorsMeasureRelativeMotion() {
        double[] a = {3, 0, 0, 0, 0, 0}, b = {0, 4, 0, 1, 0, 0};
        assertEquals(5, StateVectors.distance(a, b));
        assertEquals(1, StateVectors.relativeSpeed(a, b));
        assertTrue(StateVectors.closingRate(a, b) < 0, "b moves towards a");
        assertThrows(
                IllegalArgumentException.class, () -> StateVectors.requireFinite(new double[5]));
    }

    @Test
    void secondsSurviveTheWayToATimeAndBack() {
        Instant start = Instant.parse("2026-12-11T12:58:00Z");
        double[] seconds = {0, 1.234567891, 86399.999};
        double[] back = new double[seconds.length];
        for (int i = 0; i < seconds.length; i++)
            back[i] = UtcTime.secondsBetween(start, UtcTime.plusSeconds(start, seconds[i]));
        assertArrayEquals(seconds, back, 1e-9);
    }
}
