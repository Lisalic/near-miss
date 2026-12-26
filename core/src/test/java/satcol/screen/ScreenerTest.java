package satcol.screen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.orekit.time.AbsoluteDate;
import org.orekit.time.TimeScalesFactory;

import satcol.OrekitSetup;
import satcol.catalog.GpElements;
import satcol.catalog.OmmCsv;
import satcol.propagate.Sgp4;
import satcol.util.StateVectors;

import java.io.InputStreamReader;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

class ScreenerTest {
    static final LocalDateTime EPOCH = LocalDateTime.parse("2026-12-01T00:00:00");
    static AbsoluteDate start;
    static List<GpElements> shell;

    @BeforeAll
    static void init() {
        OrekitSetup.init();
        start = new AbsoluteDate(2026, 12, 1, 0, 0, 0.0, TimeScalesFactory.getUTC());
        shell = crowdedShell(300, 42);
    }

    static List<GpElements> crowdedShell(int n, long seed) {
        Random rnd = new Random(seed);
        List<GpElements> out = new ArrayList<>();
        double mu = 398600.4418;
        for (int i = 0; i < n; i++) {
            double a = 6378.135 + 540 + 20 * rnd.nextDouble();
            double revPerDay = Math.sqrt(mu / (a * a * a)) * 86400 / (2 * Math.PI);
            out.add(
                    new GpElements(
                            10000 + i,
                            "SYN-" + i,
                            "",
                            EPOCH,
                            revPerDay,
                            0.0001 + 0.001 * rnd.nextDouble(),
                            40 + 60 * rnd.nextDouble(),
                            360 * rnd.nextDouble(),
                            360 * rnd.nextDouble(),
                            360 * rnd.nextDouble(),
                            1e-4,
                            0,
                            0,
                            0,
                            'U',
                            1,
                            1));
        }
        return out;
    }

    static ScreeningConfig cfg(double hours, double thresholdKm) {
        return new ScreeningConfig(hours * 3600, thresholdKm, 10, 60, 3600, 2.0, true);
    }

    @Test
    void gridFindsExactlyWhatBruteForceFinds() {
        ScreeningConfig c = cfg(3, 20);
        Screener.Result grid = Screener.screen(shell, start, c);
        Screener.Result brute = Screener.screen(shell, start, c.withGrid(false));
        System.out.printf(
                "grid: %s%nbrute: %s%nevents %d, closest %.3f km%n",
                grid.stats(), brute.stats(), grid.events().size(), grid.events().get(0).missKm());
        assertTrue(
                grid.events().size() > 100,
                "test shell should be crowded, got " + grid.events().size());
        assertEquals(brute.stats().candidates(), grid.stats().candidates());
        assertSameEvents(brute.events(), grid.events(), 1e-3);
    }

    @Test
    void cellSizeDoesNotChangeResults() {
        ScreeningConfig c = cfg(2, 20);
        Screener.Result a = Screener.screen(shell, start, c.withCellFactor(1.0));
        Screener.Result b = Screener.screen(shell, start, c.withCellFactor(4.0));
        assertEquals(a.stats().candidates(), b.stats().candidates());
        assertSameEvents(a.events(), b.events(), 1e-3);
    }

    @Test
    void resultsDoNotDependOnFineStep() {
        ScreeningConfig c = cfg(2, 20);
        Screener.Result coarse = Screener.screen(shell, start, c.withStep(30));
        Screener.Result mid = Screener.screen(shell, start, c.withStep(10));
        Screener.Result fine = Screener.screen(shell, start, c.withStep(2));
        assertSameEvents(fine.events(), mid.events(), 1e-3);
        assertSameEvents(fine.events(), coarse.events(), 1e-3);
    }

    @Test
    void reportedTcaIsALocalMinimumOfExactRange() {
        Screener.Result r = Screener.screen(shell, start, cfg(1, 20));
        assertTrue(r.events().size() > 20);
        double[] a = new double[6], b = new double[6];
        for (Conjunction c : r.events().subList(0, 20)) {
            Sgp4 pa = new Sgp4(byId(c.noradA()), start);
            Sgp4 pb = new Sgp4(byId(c.noradB()), start);
            double at = range(pa, pb, c.tcaSec(), a, b);
            assertEquals(c.missKm(), at, 1e-9);
            for (double dt : new double[] {-1, -0.01, 0.01, 1}) {
                assertTrue(
                        range(pa, pb, c.tcaSec() + dt, a, b) > at - 1e-9,
                        "not a minimum at dt=" + dt);
            }
            assertTrue(c.noradA() < c.noradB());
        }
    }

    @Test
    void slowStarlinkPairIsFoundAtEveryStep() throws Exception {
        List<GpElements> pair;
        try (var in =
                new InputStreamReader(
                        ScreenerTest.class.getResourceAsStream("/slow_pair_starlink.csv"))) {
            pair = OmmCsv.parse(in);
        }
        AbsoluteDate t0 = new AbsoluteDate(2026, 12, 11, 12, 58, 0.0, TimeScalesFactory.getUTC());
        ScreeningConfig c = ScreeningConfig.defaults(1.0);
        double expectedTca = 22 * 3600 + 49 * 60 + 2.807;
        List<Conjunction> ref = null;
        for (double h : new double[] {5, 10, 20, 30, 60}) {
            List<Conjunction> ev = Screener.screen(pair, t0, c.withStep(h)).events();
            assertTrue(
                    ev.stream()
                            .anyMatch(
                                    e ->
                                            Math.abs(e.tcaSec() - expectedTca) < 0.01
                                                    && Math.abs(e.missKm() - 3.022) < 0.001),
                    "h=" + h + " missed the 3.022 km minimum; found " + ev.size() + " events");
            if (ref == null) ref = ev;
            else assertSameEvents(ref, ev, 1.0);
        }
    }

    @Test
    void decayingObjectIsExcludedEntirely() {
        double a = 6378.135 + 140;
        double revPerDay = Math.sqrt(398600.4418 / (a * a * a)) * 86400 / (2 * Math.PI);
        GpElements reentering =
                new GpElements(
                        99999, "REENTRY", "", EPOCH, revPerDay, 0.001, 51.6, 10, 0, 0, 0.05, 0, 0,
                        0, 'U', 1, 1);
        List<GpElements> cat = new ArrayList<>(shell);
        cat.add(reentering);
        Screener.Result r = Screener.screen(cat, start, cfg(24, 20));
        assertTrue(r.failedNorad().contains(99999), "decayed object should be reported as failed");
        assertTrue(r.events().stream().noneMatch(c -> c.noradA() == 99999 || c.noradB() == 99999));
        assertEquals(1, r.stats().failed());
    }

    @Test
    void tcaFindHandlesExactBoundaryRootWithoutOscillating() {

        GpElements a =
                new GpElements(
                        90001, "SYM-A", "", EPOCH, 15.0, 0.0, 51.6, 0.0, 0.0, 0.0, 0, 0, 0, 0, 'U',
                        1, 1);
        GpElements b =
                new GpElements(
                        90002, "SYM-B", "", EPOCH, 15.0, 0.0, 51.6, 1.0, 0.0, 0.0, 0, 0, 0, 0, 'U',
                        1, 1);
        Sgp4 pa = new Sgp4(a, start);
        Sgp4 pb = new Sgp4(b, start);

        ClosestApproach ref = ClosestApproach.find(pa, pb, -2000, 2000, -5400, 5400);
        assertNotNull(ref);
        double tMin = ref.sec();

        var fromLeft = ClosestApproach.find(pa, pb, tMin - 10, tMin, tMin - 100, tMin + 100);
        assertNotNull(fromLeft);
        assertEquals(tMin, fromLeft.sec(), 1e-4);
        var fromRight = ClosestApproach.find(pa, pb, tMin, tMin + 10, tMin - 100, tMin + 100);
        assertNotNull(fromRight);
        assertEquals(tMin, fromRight.sec(), 1e-4);
    }

    @Test
    void narrowBracketWalkFindsSlowStarlinkPairBeyond2000StepsAndSubSecondStep() throws Exception {
        List<GpElements> pair;
        try (var in =
                new InputStreamReader(
                        ScreenerTest.class.getResourceAsStream("/slow_pair_starlink.csv"))) {
            pair = OmmCsv.parse(in);
        }
        AbsoluteDate t0 = new AbsoluteDate(2026, 12, 11, 12, 58, 0.0, TimeScalesFactory.getUTC());
        double expectedTca = 22 * 3600 + 49 * 60 + 2.807;

        Sgp4 pa = new Sgp4(pair.get(0), t0);
        Sgp4 pb = new Sgp4(pair.get(1), t0);
        ClosestApproach walked =
                ClosestApproach.find(
                        pa,
                        pb,
                        expectedTca - 1500.25,
                        expectedTca - 1499.75,
                        expectedTca - 3600.0,
                        expectedTca + 3600.0);
        assertNotNull(
                walked, "narrow bracket walk must not terminate early");
        assertEquals(expectedTca, walked.sec(), 0.01);
        assertEquals(3.022, walked.missKm(), 0.001);

        List<Conjunction> ev =
                Screener.screen(pair, t0, ScreeningConfig.defaults(1.0).withStep(0.5)).events();
        assertTrue(
                ev.stream()
                        .anyMatch(
                                e ->
                                        Math.abs(e.tcaSec() - expectedTca) < 0.01
                                                && Math.abs(e.missKm() - 3.022) < 0.001));
    }

    @Test
    void cooperativeCancellationAbortsScreeningPromptly() {
        AtomicInteger polls =
                new AtomicInteger();
        assertThrows(
                CancellationException.class,
                () ->
                        Screener.stream(
                                shell,
                                start,
                                cfg(2, 20),
                                () -> polls.incrementAndGet() > 3,
                                update -> {}));
    }

    @Test
    void invalidScreeningConfigAndDuplicateIdsAreRejected() {
        assertThrows(
                IllegalArgumentException.class,
                () -> Screener.screen(shell.subList(0, 2), start, ScreeningConfig.defaults(0)));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        Screener.screen(
                                shell.subList(0, 2),
                                start,
                                ScreeningConfig.defaults(1).withStep(0)));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        Screener.screen(
                                shell.subList(0, 2),
                                start,
                                ScreeningConfig.defaults(1).withThreshold(-1)));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        Screener.screen(
                                shell.subList(0, 2),
                                start,
                                ScreeningConfig.defaults(1).withCellFactor(0.5)));
        GpElements dup = shell.get(0);
        assertThrows(
                IllegalArgumentException.class,
                () -> Screener.screen(List.of(dup, dup), start, ScreeningConfig.defaults(1)));
    }

    static GpElements byId(int id) {
        return shell.stream().filter(e -> e.noradId() == id).findFirst().orElseThrow();
    }

    static double range(Sgp4 pa, Sgp4 pb, double t, double[] a, double[] b) {
        pa.stateAt(t, a);
        pb.stateAt(t, b);
        return StateVectors.distance(a, b);
    }

    static void assertSameEvents(
            List<Conjunction> expected, List<Conjunction> actual, double tolSec) {
        assertEquals(expected.size(), actual.size(), "event count");
        List<Conjunction> rest = new ArrayList<>(actual);
        for (Conjunction e : expected) {
            Conjunction match = null;
            for (Conjunction a : rest) {
                if (a.noradA() == e.noradA()
                        && a.noradB() == e.noradB()
                        && Math.abs(a.tcaSec() - e.tcaSec()) < tolSec) {
                    match = a;
                    break;
                }
            }
            assertTrue(
                    match != null,
                    "missing event " + e.noradA() + "x" + e.noradB() + " at " + e.tcaSec());
            assertEquals(e.missKm(), match.missKm(), 1e-6);
            rest.remove(match);
        }
    }
}
