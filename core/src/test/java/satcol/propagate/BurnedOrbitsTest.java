package satcol.propagate;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.orekit.time.AbsoluteDate;
import org.orekit.time.TimeScalesFactory;

import satcol.OrekitSetup;
import satcol.catalog.GpElements;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

class BurnedOrbitsTest {
    static AbsoluteDate start;
    static final GpElements SAT =
            new GpElements(
                    7, "SAT", "", LocalDateTime.parse("2026-11-30T03:00:00"), 15.2, .0004, 53, 20,
                    80, 40, 2e-4, 0, 0, 0, 'U', 1, 1);

    @BeforeAll
    static void init() {
        OrekitSetup.init();
        start = new AbsoluteDate(2026, 12, 1, 0, 0, 0.0, TimeScalesFactory.getUTC());
    }

    static double[] at(Sgp4 s, double t) {
        return s.stateAt(t);
    }

    static Sgp4 with(Burn... burns) {
        return BurnedOrbits.of(Map.of(7, SAT), start, List.of(burns)).orbit(SAT, start);
    }

    static double along(double[] now, double[] was) {
        double d = 0, v = 0;
        for (int i = 0; i < 3; i++) {
            d += (now[i] - was[i]) * was[i + 3];
            v += was[i + 3] * was[i + 3];
        }
        return d / Math.sqrt(v);
    }

    @Test
    void theBurnChangesOnlyTheSpeedAndOnlyFromItsTimeOn() {
        Sgp4 old = new Sgp4(SAT, start), moved = with(new Burn(7, 3600, .05));
        assertArrayEquals(at(old, 3599), at(moved, 3599), 0);
        double[] a = at(old, 3600), b = at(moved, 3600);
        double before = Math.sqrt(a[3] * a[3] + a[4] * a[4] + a[5] * a[5]);
        for (int i = 0; i < 3; i++) {
            assertEquals(a[i], b[i], 1e-6);
            assertEquals(a[i + 3] * (1 + .00005 / before), b[i + 3], 1e-9);
        }
        assertEquals(
                old.elementAgeDays(0),
                moved.elementAgeDays(0),
                "the orbit data is as old as before");
    }

    @Test
    void theShiftGrowsAsOrbitalMechanicsSays() {
        Sgp4 old = new Sgp4(SAT, start);
        double n = SAT.meanMotion() * 2 * Math.PI / 86400, t = 86400;
        for (double mps : new double[] {.01, -.01, .2}) {
            // Clohessy-Wiltshire: a faster object falls behind by about 3 times speed times time.
            double expected = mps / 1000 / n * (4 * Math.sin(n * t) - 3 * n * t);
            double[] was = at(old, t + 60), now = at(with(new Burn(7, 60, mps)), t + 60);
            assertEquals(expected, along(now, was), Math.abs(expected) * .02);
        }
    }

    @Test
    void anOppositeBurnOneOrbitLaterStopsTheDrift() {
        Sgp4 old = new Sgp4(SAT, start);
        double period = 86400 / SAT.meanMotion();
        Sgp4 moved = with(new Burn(7, 600 + period, -.1), new Burn(7, 600, .1));
        double day = along(at(moved, 86400), at(old, 86400)),
                later = along(at(moved, 2 * 86400), at(old, 2 * 86400));
        assertTrue(Math.abs(day) > 1, "it has shifted by " + day);
        assertEquals(day, later, .15 * Math.abs(day));
    }

    @Test
    void impossibleBurnsAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> new Burn(7, -1, .1));
        assertThrows(IllegalArgumentException.class, () -> new Burn(7, 1, 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> BurnedOrbits.of(Map.of(), start, List.of(new Burn(7, 1, .1))));
    }
}
