package satcol.assessment;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import satcol.OrekitSetup;
import satcol.catalog.feed.CatalogFeed;
import satcol.catalog.feed.CatalogService;
import satcol.catalog.feed.OmmValidator;
import satcol.catalog.feed.SnapshotMetadata;
import satcol.catalog.feed.SnapshotStore;
import satcol.risk.CovarianceModel;
import satcol.risk.Risk;
import satcol.util.Sha256;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

class AssessmentTest {
    static final Instant START = Instant.parse("2026-12-11T12:58:00Z");
    @TempDir Path temp;
    AssessmentRunner runner;

    @AfterEach
    void stop() {
        if (runner != null) runner.shutdown();
    }

    AssessmentRunner runner() throws Exception {
        FixtureFeed feed;
        try (var csv = getClass().getResourceAsStream("/fast-crossers.csv")) {
            assertNotNull(csv, "missing synthetic catalog fixture");
            feed = new FixtureFeed(csv.readAllBytes(), "synthetic polar crossing");
        }
        var service = new CatalogService(feed, null, temp.resolve("snapshots"));
        runner = new AssessmentRunner(service, new AssessmentStore(temp.resolve("assessments")), 2);
        return runner;
    }

    static final class Recorder implements AssessmentRunner.Listener {
        final List<String> callbackRunIds = Collections.synchronizedList(new ArrayList<>());
        final List<AssessmentRunner.Delta> deltas = Collections.synchronizedList(new ArrayList<>());
        final CountDownLatch done = new CountDownLatch(1);
        final Runnable onFirstDelta;

        Recorder() {
            this(() -> {});
        }

        Recorder(Runnable onFirstDelta) {
            this.onFirstDelta = onFirstDelta;
        }

        volatile Assessment started, finished;
        volatile List<ConjunctionEvent> finalEvents;

        @Override
        public void stage(String id, String s) {
            callbackRunIds.add(id);
        }

        @Override
        public void started(Assessment a) {
            callbackRunIds.add(a.runId);
            started = a;
        }

        @Override
        public void delta(AssessmentRunner.Delta d) {
            callbackRunIds.add(d.runId());
            deltas.add(d);
            if (deltas.size() == 1) onFirstDelta.run();
        }

        @Override
        public void finished(Assessment a, List<ConjunctionEvent> fin) {
            callbackRunIds.add(a.runId);
            finished = a;
            finalEvents = fin;
            done.countDown();
        }

        Map<String, ConjunctionEvent> replay() {
            Map<String, ConjunctionEvent> m = new LinkedHashMap<>();
            synchronized (deltas) {
                for (var d : deltas) {
                    for (var e : d.upserts()) m.put(e.id(), e);
                    for (var r : d.removed()) m.remove(r);
                }
            }
            return m;
        }

        void await() throws InterruptedException {
            assertTrue(done.await(180, TimeUnit.SECONDS), "run did not finish");
        }
    }

    @Test
    void streamedDeltasReplayToTheFinalStoredAssessment() throws Exception {
        var r = runner();
        var rec = new Recorder();
        var run = r.start(START, Duration.ofHours(2), rec);
        rec.await();
        assertEquals(Assessment.Status.COMPLETE, rec.finished.status);
        assertEquals(7200, rec.finished.checkedSec, 1e-9);
        assertTrue(rec.deltas.size() >= 4, "progressive updates per time block");
        double previous = -1;
        for (var d : rec.deltas) {
            assertTrue(d.checkedSec() >= previous);
            previous = d.checkedSec();
        }
        assertTrue(
                rec.deltas.getFirst().checkedSec() < 7200,
                "first results before the whole window is checked");
        var replay = rec.replay();
        assertEquals(ids(rec.finalEvents), new HashSet<>(replay.keySet()));
        assertFalse(rec.finalEvents.isEmpty());
        assertTrue(rec.callbackRunIds.stream().allMatch(run::equals));
        var t = rec.finished.timings;
        assertNotNull(t);
        assertTrue(t.totalSec() > 0 && t.peakHeapMb() > 0 && t.firstResultSec() > 0);

        var loaded = new AssessmentStore(temp.resolve("assessments")).latest().orElseThrow();
        assertEquals(rec.finished.key, loaded.assessment().key);
        assertEquals(rec.finalEvents.size(), loaded.events().size());
        var byId = new LinkedHashMap<String, ConjunctionEvent>();
        for (var e : loaded.events()) byId.put(e.id(), e);
        for (var e : rec.finalEvents) {
            var l = byId.get(e.id());
            assertNotNull(l);
            assertEquals(e.tca(), l.tca());
            assertEquals(e.missKm(), l.missKm(), 1e-12);
            assertEquals(e.tier(), l.tier());
            if (e.pc() == null) assertNull(l.pc());
            else assertEquals(e.pc(), l.pc(), Math.abs(e.pc()) * 1e-12);
            assertEquals(e.previewable(), l.previewable());
            assertEquals(e.planKey(), l.planKey());
        }
        System.out.printf(
                "runner: %d encounters, %d updates, %s%n",
                rec.finalEvents.size(), rec.deltas.size(), t);
    }

    @Test
    void plansMoveToTheSameApproachesInALaterRun() throws Exception {
        var r = runner();
        var first = new Recorder();
        r.start(START, Duration.ofHours(2), first);
        first.await();
        var later = new Recorder();
        r.start(START.plusSeconds(600), Duration.ofHours(2), later);
        later.await();

        var plans = new PlanStore(temp.resolve("plans.properties"));
        for (var e : first.finalEvents)
            plans.put(new PlanStore.Plan(e.planKey(), .05, 1, START, 1e-8, 2, false));
        int all = plans.plans().size();
        var carried =
                CarriedPlans.find(plans.plans(), first.finalEvents, later.finalEvents, (e, p) -> true);
        assertFalse(carried.moved().isEmpty());
        assertEquals(all, carried.moved().size() + carried.lost());
        long passed =
                first.finalEvents.stream()
                        .filter(e -> e.tca().isBefore(START.plusSeconds(600)))
                        .count();
        assertEquals(passed, carried.lost());

        plans.move(carried.moved());
        long found =
                later.finalEvents.stream()
                        .filter(e -> plans.plans().containsKey(e.planKey()))
                        .count();
        assertEquals(carried.moved().size(), found);
        assertEquals(all, plans.plans().size(), "no plan is there twice");
        assertEquals(
                all - (int) passed,
                CarriedPlans.find(
                                Map.copyOf(plans.plans()),
                                later.finalEvents,
                                later.finalEvents,
                                (e, p) -> false)
                        .lost());
    }

    @Test
    void identicalInputsReuseTheCacheUnderTheNewRunAndOtherWindowsDoNot() throws Exception {
        var r = runner();
        var first = new Recorder();
        r.start(START, Duration.ofHours(1), first);
        first.await();
        var again = new Recorder();
        var run = r.start(START, Duration.ofHours(1), again);
        again.await();
        assertEquals(Assessment.Status.COMPLETE, again.finished.status);
        assertEquals(first.finished.key, again.finished.key);
        assertEquals(ids(first.finalEvents), ids(again.finalEvents));

        assertTrue(
                again.callbackRunIds.stream().allMatch(run::equals),
                again.callbackRunIds.toString());
        assertEquals(1, again.deltas.size());

        assertNotEquals(
                first.finished.key,
                Assessment.key(first.finished.catalog.contentId(), START, Duration.ofHours(2)));
        assertNotEquals(
                first.finished.key,
                Assessment.key(
                        first.finished.catalog.contentId(),
                        START.plusSeconds(1),
                        Duration.ofHours(1)));
        assertNotEquals(
                first.finished.key, Assessment.key("other-snapshot", START, Duration.ofHours(1)));
        var store = new AssessmentStore(temp.resolve("assessments"));
        assertTrue(
                store.load(
                                Assessment.key(
                                        first.finished.catalog.contentId(),
                                        START,
                                        Duration.ofHours(2)))
                        .isEmpty());
    }

    @Test
    void assessmentsSavedBeforeTheAppWasRenamedStillLoad() throws Exception {
        var r = runner();
        var rec = new Recorder();
        r.start(START, Duration.ofHours(1), rec);
        rec.await();
        Path dir = temp.resolve("assessments");
        Path file = dir.resolve(rec.finished.key + ".tsv.gz");
        String text;
        try (var in = new GZIPInputStream(Files.newInputStream(file))) {
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertTrue(text.startsWith("#near-miss-assessment 1\n"));
        try (var out = new GZIPOutputStream(Files.newOutputStream(file))) {
            out.write(
                    text.replaceFirst("near-miss", "orbital-ops").getBytes(StandardCharsets.UTF_8));
        }
        assertTrue(new AssessmentStore(dir).load(rec.finished.key).isPresent());
    }

    @Test
    void corruptOrIncompleteCacheFilesAreIgnored() throws Exception {
        var r = runner();
        var rec = new Recorder();
        r.start(START, Duration.ofHours(1), rec);
        rec.await();
        Path dir = temp.resolve("assessments");
        Path file = dir.resolve(rec.finished.key + ".tsv.gz");
        assertTrue(Files.isRegularFile(file));
        byte[] bytes = Files.readAllBytes(file);
        Files.write(file, Arrays.copyOf(bytes, bytes.length / 2));
        var store = new AssessmentStore(dir);
        assertTrue(store.load(rec.finished.key).isEmpty(), "truncated file rejected");
        assertTrue(
                store.latest().isEmpty(),
                "latest pointer to a damaged file yields nothing, not partial data");
    }

    @Test
    void cancellingKeepsPartialResultsWithHonestCoverageAndCachesNothing() throws Exception {
        var r = runner();
        var rec = new Recorder(r::cancel);
        r.start(START, Duration.ofHours(12), rec);
        rec.await();
        assertEquals(Assessment.Status.CANCELLED, rec.finished.status);
        assertTrue(
                rec.finished.checkedSec < 12 * 3600,
                "cancelled run does not claim the whole window");
        assertEquals(ids(rec.finalEvents), new HashSet<>(rec.replay().keySet()));
        Path dir = temp.resolve("assessments");
        if (Files.isDirectory(dir))
            try (Stream<Path> files =
                    Files.list(dir).filter(p -> p.toString().endsWith(".tsv.gz"))) {
                assertEquals(0, files.count());
            }
        assertTrue(new AssessmentStore(temp.resolve("assessments")).latest().isEmpty());
    }

    @Test
    void replacingARunCancelsItAndItsCallbacksCarryItsOwnId() throws Exception {
        var r = runner();
        var current = new Recorder();
        var replacement = new AtomicReference<String>();
        var old = new Recorder(() -> replacement.set(r.start(START, Duration.ofHours(1), current)));
        var a = r.start(START, Duration.ofHours(12), old);
        old.await();
        current.await();
        var b = replacement.get();
        assertNotNull(b);
        assertFalse(r.isCurrent(a));
        assertTrue(r.isCurrent(b));
        assertEquals(Assessment.Status.CANCELLED, old.finished.status);
        assertEquals(Assessment.Status.COMPLETE, current.finished.status);
        assertTrue(old.callbackRunIds.stream().allMatch(a::equals));
        assertTrue(current.callbackRunIds.stream().allMatch(b::equals));
    }

    @Test
    void missingCatalogFailsWithoutRetryingAndWithoutResults() throws Exception {
        var service =
                new CatalogService(
                        new FixtureFeed("not,a,catalog\n".getBytes(), "broken"),
                        null,
                        temp.resolve("snapshots"));
        runner = new AssessmentRunner(service, new AssessmentStore(temp.resolve("assessments")), 1);
        var rec = new Recorder();
        runner.start(START, Duration.ofHours(1), rec);
        rec.await();
        assertEquals(Assessment.Status.FAILED, rec.finished.status);
        assertTrue(rec.finalEvents.isEmpty());
        assertFalse(rec.finished.error.isBlank());
    }

    @Test
    void rankingValuesArePrecomputedAndSlowOrUnboundStatesAreHandled() {
        OrekitSetup.init();
        double r = 6900, v = Math.sqrt(398600.4418 / r);
        double[] a = {r, 0, 0, 0, v, 0}, b = {r, .2, 0, 0, v * Math.cos(1.2), v * Math.sin(1.2)};
        var e =
                event("x", a, b);
        assertEquals(
                Risk.probability(a, b, .5, .8, .01, CovarianceModel.TLE_DEFAULT), e.pc(), 1e-18);
        assertTrue(e.previewable());
        double[] slow = {r, .2, 0, 0, v + .1, 0};
        var s =
                event("y", a, slow);
        assertNull(s.pc());
        assertEquals(ConjunctionEvent.Tier.UNKNOWN, s.tier());
        double[] escaping = {r, .2, 0, 0, v * 2, 0.5};
        var h =
                event("z", a, escaping);
        assertFalse(
                h.previewable(),
                "unbound states are listed but not offered for the two-body preview");
        assertNotNull(h.pc());
    }

    private static ConjunctionEvent event(String id, double[] a, double[] b) {
        return ConjunctionEvent.assess(
                id,
                new ConjunctionEvent.Body("A", 1, a, .5),
                new ConjunctionEvent.Body("B", 2, b, .8),
                START,
                ConjunctionEvent.RiskAssumptions.DEFAULT,
                "test");
    }

    static Set<String> ids(List<ConjunctionEvent> l) {
        Set<String> s = new HashSet<>();
        for (var e : l) s.add(e.id());
        return s;
    }

    private static final class FixtureFeed implements CatalogFeed {
        private final byte[] csv;
        private final String label;

        FixtureFeed(byte[] csv, String label) {
            this.csv = csv.clone();
            this.label = label;
        }

        @Override
        public String id() {
            return "fixture";
        }

        @Override
        public String displayName() {
            return "Fixture catalog";
        }

        @Override
        public Duration checkInterval() {
            return Duration.ofDays(3650);
        }

        @Override
        public Outcome check(
                Optional<SnapshotStore.Snapshot> current,
                SnapshotStore.State state,
                Instant now,
                Consumer<String> progress)
                throws FeedException {
            String sha = Sha256.hex(csv);
            var known = current.map(s -> s.get(SnapshotMetadata.CONTENT_SHA256)).orElse("");
            if (sha.equals(known))
                return new Unchanged("fixture unchanged");
            var objects = OmmValidator.validate(csv, label, 1, now);
            return new Download(
                    Map.of("fixture.csv", csv),
                    SnapshotMetadata.of("fixture-" + sha.substring(0, 12), label, sha, objects));
        }
    }
}
