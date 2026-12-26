package satcol.plan;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.orekit.time.AbsoluteDate;
import org.orekit.time.TimeScalesFactory;

import satcol.OrekitSetup;
import satcol.catalog.GpElements;
import satcol.propagate.Burn;
import satcol.propagate.BurnedOrbits;
import satcol.screen.Screener;
import satcol.screen.ScreeningConfig;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CancellationException;

class PlanTest {
    static final double DAY = 12 * 3600;
    static AbsoluteDate start;
    static List<GpElements> shell;
    static Scenario crowded;

    @BeforeAll
    static void init() {
        OrekitSetup.init();
        start = new AbsoluteDate(2026, 12, 1, 0, 0, 0.0, TimeScalesFactory.getUTC());
        shell = new ArrayList<>();
        Random rnd = new Random(5);
        for (int i = 0; i < 400; i++)
            shell.add(
                    sat(
                            10000 + i,
                            i % 10 == 0 ? "OLD " + i + " DEB" : "SAT " + i,
                            15.1 + .02 * rnd.nextDouble(),
                            40 + 60 * rnd.nextDouble(),
                            360 * rnd.nextDouble(),
                            360 * rnd.nextDouble()));
        crowded = new Scenario(shell, Set.of(), start, DAY, full(BurnedOrbits.NONE));
    }

    static GpElements sat(int id, String name, double n, double inc, double raan, double anomaly) {
        return new GpElements(
                id, name, "", LocalDateTime.parse("2026-12-01T00:00:00"), n, .0003, inc, raan, 0,
                anomaly, 1e-4, 0, 0, 0, 'U', 1, 1);
    }

    /** Every approach within 5 km, from the usual screening of the whole catalog. */
    static List<Approach> full(BurnedOrbits burns) {
        var cfg = new ScreeningConfig(DAY, Scenario.KNOWN_KM, 10, 60, 3600, 2, true);
        return Screener.stream(shell, start, cfg, burns, null, update -> {}).events().stream()
                .map(Approach::of)
                .toList();
    }

    static void assertSame(List<Approach> expected, List<Approach> actual) {
        Comparator<Approach> order =
                Comparator.comparingInt(Approach::noradA)
                        .thenComparingInt(Approach::noradB)
                        .thenComparingDouble(Approach::tcaSec);
        var x = expected.stream().sorted(order).toList();
        var y = actual.stream().sorted(order).toList();
        assertEquals(x.size(), y.size());
        for (int i = 0; i < x.size(); i++) {
            assertEquals(x.get(i).pair(), y.get(i).pair());
            assertEquals(x.get(i).tcaSec(), y.get(i).tcaSec(), .01);
            assertEquals(x.get(i).missKm(), y.get(i).missKm(), 1e-4);
        }
    }

    @Test
    void theApproachesOfAMovedObjectAreGivenInFull() {
        Approach p =
                crowded.approaches().stream()
                        .filter(x -> !x.isSlow() && x.tcaSec() > 20000 && x.missKm() < 4)
                        .findFirst()
                        .orElseThrow();
        var burns = List.of(new Burn(p.noradA(), 5000, .03));
        var all = crowded.approachesWith(burns, null, null);
        var moved = crowded.conjunctionsWith(burns, null, null);
        assertEquals(all.stream().filter(x -> x.has(p.noradA())).count(), moved.size());
        for (var c : moved) {
            assertTrue(c.noradA() == p.noradA() || c.noradB() == p.noradA());
            double d = 0;
            for (int i = 0; i < 3; i++) d += Math.pow(c.stateA()[i] - c.stateB()[i], 2);
            assertEquals(c.missKm(), Math.sqrt(d), 1e-6);
            var alone = crowded.conjunctionWith(c.noradA(), c.noradB(), c.tcaSec(), burns);
            assertEquals(c.tcaSec(), alone.tcaSec(), .01);
            assertEquals(c.missKm(), alone.missKm(), 1e-4);
            assertEquals(c.elementAgeDaysA(), alone.elementAgeDaysA(), 1e-6);
        }
        var unmoved = crowded.conjunctionWith(p.noradA(), p.noradB(), p.tcaSec(), List.of());
        assertEquals(p.missKm(), unmoved.missKm(), 1e-4);
    }

    @Test
    void checkingOnlyTheMovedObjectsEqualsScreeningEverythingAgain() {
        assertTrue(crowded.approaches().size() > 100, "got " + crowded.approaches().size());
        var burns =
                List.of(
                        new Burn(10003, 1800, .15),
                        new Burn(10007, 9000, -.05),
                        new Burn(10007, 20000, .02),
                        new Burn(10011, 0, .01));
        Map<Integer, GpElements> byId = new HashMap<>();
        for (var e : shell) byId.put(e.noradId(), e);
        List<Approach> quick = crowded.approachesWith(burns, () -> false, d -> {});
        assertSame(full(BurnedOrbits.of(byId, start, burns)), quick);
        assertNotEquals(crowded.approaches().size(), 0);
        assertNotEquals(
                Set.copyOf(crowded.approaches()), Set.copyOf(quick), "the burns changed something");
        assertSame(crowded.approaches(), crowded.approachesWith(List.of(), () -> false, d -> {}));
    }

    @Test
    void theGreedyPlanHoldsWhenEverythingIsScreenedAgain() {
        double limit = 2, max = .2;
        // One burn is already planned and has to stay as it is.
        var kept = new Burn(10003, 2500, .004);
        var taken = crowded.approaches().stream().filter(p -> p.has(10003)).findFirst().get();
        var r =
                GreedyOptimizer.run(
                        crowded,
                        List.of(new GreedyOptimizer.Move(kept, taken)),
                        new GreedyOptimizer.Limits(limit, max),
                        () -> false,
                        (s, d) -> {});
        List<Burn> all = new ArrayList<>(List.of(kept));
        r.moves().forEach(m -> all.add(m.burn()));
        Map<Integer, GpElements> byId = new HashMap<>();
        for (var e : shell) byId.put(e.noradId(), e);
        List<Approach> check = full(BurnedOrbits.of(byId, start, all));
        assertEquals(crowded.count(crowded.approaches(), limit), r.change().before());
        assertEquals(crowded.count(check, limit), r.change().after());
        assertEquals(r.change().after(), r.immovable() + r.tooSoon() + r.unsolved());
        assertTrue(r.change().before() >= 20, "got " + r.change());
        assertTrue(r.change().after() < r.change().before() / 2, "got " + r.change());
        for (var m : r.moves()) {
            assertTrue(crowded.canMove(m.burn().noradId()));
            assertTrue(Math.abs(m.burn().dvMps()) <= max + 1e-9);
            assertTrue(m.reason().has(m.burn().noradId()));
            assertTrue(crowded.approaches().contains(m.reason()) && !taken.equals(m.reason()));
        }
        assertEquals(all.size(), all.stream().map(Burn::noradId).distinct().count());
        assertEquals(
                r.moves().size(), r.moves().stream().map(m -> m.reason()).distinct().count());

        // Checking the same plan again, or with one change less, starts from what is known.
        assertSame(check, crowded.approachesWith(all, () -> false, d -> {}));
        List<Burn> fewer = all.subList(0, all.size() - 1);
        assertSame(
                full(BurnedOrbits.of(byId, start, fewer)),
                crowded.approachesWith(fewer, () -> false, d -> {}));
    }

    @Test
    void theOptimizerCanBeCancelled() {
        assertThrows(
                CancellationException.class,
                () ->
                        GreedyOptimizer.run(
                                crowded,
                                List.of(),
                                new GreedyOptimizer.Limits(2, .2),
                                () -> true,
                                (s, d) -> {}));
    }

    @Test
    void onlyActiveFreeFlyingSatellitesCanMove() {
        var list =
                List.of(
                        sat(1, "COSMOS 2251 DEB", 15, 50, 0, 0),
                        sat(2, "SL-16 R/B", 15, 50, 0, 0),
                        sat(3, "DEAD", 15, 50, 0, 0),
                        sat(4, "STATION", 15, 50, 0, 0),
                        sat(5, "SHIP", 15, 50, 0, 0),
                        sat(6, "ALIVE", 15, 50, 0, 0));
        var s =
                new Scenario(
                        list,
                        Set.of(1, 2, 4, 5, 6),
                        start,
                        DAY,
                        List.of(
                                new Approach(5, 4, 100, .05, .0001),
                                new Approach(4, 6, 100, .3, 12)));
        assertEquals("Debris can't maneuver", s.cannotMove(1));
        assertEquals("Rocket bodies can't maneuver", s.cannotMove(2));
        assertTrue(s.cannotMove(3).contains("active"));
        assertTrue(s.cannotMove(4).contains("Docked"));
        assertTrue(s.cannotMove(5).contains("Docked"));
        assertNull(s.cannotMove(6));
        assertNotNull(s.cannotMove(99));
        assertNull(new Scenario(list, Set.of(), start, DAY, List.of()).cannotMove(3));
    }

    @Test
    void changesAreCountedByPairAndTimeWithoutDockedObjects() {
        var docked = new Approach(4, 5, 100, .05, .0001);
        var before =
                List.of(
                        docked,
                        new Approach(1, 2, 1000, .2, 10),
                        new Approach(1, 2, 7000, .3, 10),
                        new Approach(1, 3, 500, .9, 10));
        var after =
                List.of(
                        docked,
                        new Approach(1, 2, 1004, .8, 10),
                        new Approach(1, 2, 7010, .4, 10),
                        new Approach(1, 3, 503, .1, 10),
                        new Approach(1, 6, 900, .2, .1));
        var s = new Scenario(shell, Set.of(), start, DAY, before);
        assertEquals(new Scenario.Change(2, 3, 1, 2), s.change(before, after, .5));
        assertEquals(new Scenario.Change(2, 2, 0, 0), s.change(before, before, .5));
    }
}
