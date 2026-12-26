package satcol.screen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.orekit.time.AbsoluteDate;
import org.orekit.time.TimeScalesFactory;

import satcol.OrekitSetup;
import satcol.catalog.GpElements;
import satcol.catalog.OmmCsv;

import java.io.InputStreamReader;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

class StreamingScreenerTest {
    static AbsoluteDate start;
    static List<GpElements> shell;

    @BeforeAll
    static void init() {
        OrekitSetup.init();
        start = new AbsoluteDate(2026, 12, 1, 0, 0, 0.0, TimeScalesFactory.getUTC());
        shell = ScreenerTest.crowdedShell(300, 42);
    }

    static List<Conjunction> replay(List<Screener.Update> updates) {
        Map<Long, Conjunction> live = new HashMap<>();
        for (Screener.Update u : updates) {
            for (Long k : u.removed())
                assertTrue(live.remove(k) != null, "removed key was never published: " + k);
            for (Screener.KeyedEvent k : u.upserts()) live.put(k.key(), k.event());
        }
        return new ArrayList<>(live.values());
    }

    static List<Screener.Update> stream(
            List<GpElements> cat,
            AbsoluteDate t0,
            ScreeningConfig c,
            double blockSec,
            List<Conjunction> resultOut) {
        List<Screener.Update> updates = new ArrayList<>();
        Screener.Result r = Screener.stream(cat, t0, c.withBlock(blockSec), null, updates::add);
        resultOut.addAll(r.events());
        return updates;
    }

    @Test
    void streamedBlocksEqualTheBatchScreenForSeveralBlockSizes() {
        ScreeningConfig c = ScreenerTest.cfg(3, 20);
        List<Conjunction> batch = Screener.screen(shell, start, c).events();
        assertTrue(batch.size() > 50, "fixture should be crowded, got " + batch.size());
        for (double block : new double[] {600, 1234, 3600, 10, 4 * 3600}) {
            List<Conjunction> result = new ArrayList<>();
            List<Screener.Update> updates = stream(shell, start, c, block, result);
            ScreenerTest.assertSameEvents(batch, result, 1e-3);
            ScreenerTest.assertSameEvents(batch, replay(updates), 1e-3);
            double prev = -1;
            for (Screener.Update u : updates) {
                assertTrue(
                        u.checkedSec() > prev && u.checkedSec() <= c.durationSec(),
                        "coverage must grow monotonically");
                prev = u.checkedSec();
            }
            assertEquals(c.durationSec(), updates.getLast().checkedSec(), 0);
            assertEquals(updates.size(), updates.getLast().blocks());
        }
    }

    @Test
    void firstResultsArriveBeforeTheWholeWindowIsScreened() {
        ScreeningConfig c = ScreenerTest.cfg(3, 20);
        List<Conjunction> result = new ArrayList<>();
        List<Screener.Update> updates = stream(shell, start, c, 900, result);
        int firstWithEvents = -1;
        for (int i = 0; i < updates.size(); i++)
            if (!updates.get(i).upserts().isEmpty()) {
                firstWithEvents = i;
                break;
            }
        assertTrue(
                firstWithEvents >= 0 && firstWithEvents < updates.size() - 1,
                "events should stream before the last block");
        assertTrue(updates.get(firstWithEvents).checkedSec() < c.durationSec());
    }

    @Test
    void slowPairAcrossBlockBoundariesIsFoundOnceAndMatchesBatch() throws Exception {
        List<GpElements> pair;
        try (var in =
                new InputStreamReader(
                        ScreenerTest.class.getResourceAsStream("/slow_pair_starlink.csv"))) {
            pair = OmmCsv.parse(in);
        }
        AbsoluteDate t0 = new AbsoluteDate(2026, 12, 11, 12, 58, 0.0, TimeScalesFactory.getUTC());
        ScreeningConfig c = ScreeningConfig.defaults(1.0);
        double expectedTca = 22 * 3600 + 49 * 60 + 2.807;
        List<Conjunction> batch = Screener.screen(pair, t0, c).events();
        for (double block : new double[] {600, 82140, 82150, 3600}) {
            List<Conjunction> result = new ArrayList<>();
            List<Screener.Update> updates = stream(pair, t0, c, block, result);
            ScreenerTest.assertSameEvents(batch, result, 1.0);
            List<Conjunction> replayed = replay(updates);
            ScreenerTest.assertSameEvents(batch, replayed, 1.0);
            long near =
                    replayed.stream().filter(e -> Math.abs(e.tcaSec() - expectedTca) < 120).count();
            assertEquals(
                    1, near, "block " + block + ": the slow minimum must be reported exactly once");
            assertTrue(
                    replayed.stream()
                            .anyMatch(
                                    e ->
                                            Math.abs(e.tcaSec() - expectedTca) < 0.01
                                                    && Math.abs(e.missKm() - 3.022) < 0.001));
        }
    }

    @Test
    void eventsOfObjectsThatFailLaterAreWithdrawnLikeTheBatchExcludesThem() {
        double revPerDay = 8.0;
        LocalDateTime epoch = LocalDateTime.parse("2026-12-01T00:00:00");
        GpElements a =
                new GpElements(
                        90001,
                        "LOW-PERIGEE A",
                        "",
                        epoch,
                        revPerDay,
                        0.4008,
                        30,
                        10,
                        0,
                        170.0,
                        1e-5,
                        0,
                        0,
                        0,
                        'U',
                        1,
                        1);
        GpElements b =
                new GpElements(
                        90002,
                        "LOW-PERIGEE B",
                        "",
                        epoch,
                        revPerDay,
                        0.4008,
                        30,
                        10,
                        0,
                        170.05,
                        1e-5,
                        0,
                        0,
                        0,
                        'U',
                        1,
                        1);
        List<GpElements> cat = new ArrayList<>(shell.subList(0, 40));
        cat.add(a);
        cat.add(b);
        ScreeningConfig c = ScreenerTest.cfg(6, 20);
        Screener.Result batch = Screener.screen(cat, start, c);
        assertTrue(
                batch.failedNorad().contains(90001) && batch.failedNorad().contains(90002),
                "fixture must fail mid-window");
        List<Conjunction> result = new ArrayList<>();
        List<Screener.Update> updates = stream(cat, start, c, 1800, result);
        assertTrue(
                updates.getFirst().newlyFailedNorad().isEmpty(),
                "the objects must pass the initial check");
        boolean published = false, withdrawn = false;
        Map<Long, Conjunction> seen = new HashMap<>();
        for (Screener.Update u : updates) {
            for (Screener.KeyedEvent k : u.upserts()) {
                seen.put(k.key(), k.event());
                if (k.event().noradA() == 90001 && k.event().noradB() == 90002) published = true;
            }
            for (Long k : u.removed()) if (seen.get(k).noradA() == 90001) withdrawn = true;
        }
        assertTrue(published, "an early event of the doomed pair should have been published");
        assertTrue(withdrawn, "it must be withdrawn once the failure is detected");
        ScreenerTest.assertSameEvents(batch.events(), result, 1e-3);
        ScreenerTest.assertSameEvents(batch.events(), replay(updates), 1e-3);
        assertEquals(
                batch.failedNorad().stream().sorted().toList(),
                updates.stream().flatMap(u -> u.newlyFailedNorad().stream()).sorted().toList());
    }

    @Test
    void cancellationStopsPromptlyAndKeepsDeliveredUpdates() {
        AtomicBoolean cancel = new AtomicBoolean();
        List<Screener.Update> got = new ArrayList<>();
        assertThrows(
                CancellationException.class,
                () ->
                        Screener.stream(
                                shell,
                                start,
                                ScreenerTest.cfg(3, 20).withBlock(600),
                                cancel::get,
                                u -> {
                                    got.add(u);
                                    cancel.set(true);
                                }));
        assertEquals(1, got.size());
    }
}
