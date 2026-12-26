package satcol.assessment;

import satcol.OrekitSetup;
import satcol.catalog.GpElements;
import satcol.catalog.feed.CatalogService;
import satcol.screen.Conjunction;
import satcol.screen.Screener;
import satcol.screen.ScreeningConfig;
import satcol.util.UtcTime;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

final class AssessmentRun implements Runnable {
    /** Results are published after each part of the window of this length. */
    private static final double BLOCK_SEC = 1800;

    private final String id;
    private final Instant windowStart;
    private final Duration window;
    private final AssessmentRunner.Listener listener;
    private final CatalogService catalogs;
    private final AssessmentStore store;
    private final AssessmentRunner runner;

    private volatile boolean cancelled;
    private final long startedAt = System.nanoTime();

    /** Has no catalog until that is loaded. */
    private Assessment assessment;

    private final Map<String, ConjunctionEvent> events = new LinkedHashMap<>();
    private final Map<Long, String> eventIdByKey = new HashMap<>();
    private final Map<Integer, GpElements> elementsOf = new HashMap<>();
    private String provenance;

    private double catalogSec, screeningSec, firstResultSec = -1, riskSec;
    private long peakHeapBytes;

    AssessmentRun(
            String id,
            Instant windowStart,
            Duration window,
            AssessmentRunner.Listener listener,
            CatalogService catalogs,
            AssessmentStore store,
            AssessmentRunner runner) {
        this.id = id;
        this.windowStart = windowStart;
        this.window = window;
        this.listener = listener;
        this.catalogs = catalogs;
        this.store = store;
        this.runner = runner;
        assessment = assessmentOf(null);
    }

    String id() {
        return id;
    }

    void cancel() {
        cancelled = true;
    }

    private Assessment assessmentOf(Assessment.CatalogSummary catalog) {
        return new Assessment(
                id, windowStart, window, catalog, Assessment.Status.RUNNING, Instant.now());
    }

    @Override
    public void run() {
        try {
            execute();
        } catch (CancellationException ex) {
            if (assessment.catalog != null) assessment.timings = timings(null);
            finish(Assessment.Status.CANCELLED);
        } catch (Throwable ex) {
            boolean wasLoading = assessment.catalog == null;
            if (!cancelled || !wasLoading) assessment.error = message(ex);
            if (ex instanceof CatalogService.NoCatalogException missing)
                assessment.retryAt = missing.retryAt();
            finish(cancelled ? Assessment.Status.CANCELLED : Assessment.Status.FAILED);
        }
    }

    private void execute() throws Exception {
        listener.stage(id, "Checking catalog");
        OrekitSetup.init();
        var catalog =
                catalogs.acquire(
                        Instant.now(),
                        windowStart,
                        stage -> {
                            if (!cancelled) listener.stage(id, stage);
                        });
        if (cancelled) throw new CancellationException();
        catalogSec = secondsSince(startedAt);
        assessment = assessmentOf(Assessment.CatalogSummary.of(catalog));
        var stored = store.load(assessment.key);
        if (stored.isPresent()) publish(stored.get());
        else screen(catalog);
    }

    private void publish(AssessmentStore.Loaded stored) {
        Assessment found = stored.assessment();
        listener.started(found.copy(id));
        listener.delta(
                new AssessmentRunner.Delta(
                        id,
                        stored.events(),
                        List.of(),
                        found.window.toSeconds(),
                        found.timings == null ? 0 : found.timings.failedObjects()));
        listener.finished(found.copy(id), stored.events());
    }

    private void screen(CatalogService.PinnedCatalog catalog) throws Exception {
        listener.started(assessment.copy());
        listener.stage(id, "Screening");
        for (GpElements e : catalog.objects()) elementsOf.put(e.noradId(), e);
        provenance = provenance(catalog);
        var config =
                new ScreeningConfig(
                        window.toSeconds(),
                        Assessment.THRESHOLD_KM,
                        Assessment.STEP_SEC,
                        Assessment.SAMPLE_SEC,
                        BLOCK_SEC,
                        2,
                        true);
        long began = System.nanoTime();
        Screener.Result result =
                await(
                        runner.compute(
                                () ->
                                        Screener.stream(
                                                catalog.objects(),
                                                UtcTime.orekit(windowStart),
                                                config,
                                                () -> cancelled,
                                                this::publish)));
        screeningSec = secondsSince(began);
        assessment.timings = timings(result.stats());
        assessment.checkedSec = window.toSeconds();
        assessment.status = Assessment.Status.COMPLETE;
        try {
            store.save(assessment, List.copyOf(events.values()));
        } catch (Exception ex) {
            assessment.error = "Could not cache the assessment: " + ex.getMessage();
        }
        finish(Assessment.Status.COMPLETE);
    }

    private static <T> T await(Future<T> work) throws Exception {
        try {
            return work.get();
        } catch (InterruptedException ex) {
            work.cancel(true);
            throw new CancellationException();
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof CancellationException cancellation) throw cancellation;
            throw ex;
        }
    }

    private void publish(Screener.Update update) {
        long began = System.nanoTime();
        List<ConjunctionEvent> upserts = new ArrayList<>(update.upserts().size());
        for (var keyed : update.upserts()) {
            Conjunction found = keyed.event();
            // An event keeps the id of its first version, even if a closer one replaces it.
            String eventId = eventIdByKey.computeIfAbsent(keyed.key(), k -> eventId(found));
            try {
                ConjunctionEvent event = event(eventId, found);
                upserts.add(event);
                events.put(eventId, event);
            } catch (IllegalArgumentException ex) {
                // Damaged elements can give states that aren't numbers; there is nothing to show.
            }
        }
        List<String> removed = new ArrayList<>();
        for (long key : update.removed()) {
            String eventId = eventIdByKey.get(key);
            if (eventId != null && events.remove(eventId) != null) removed.add(eventId);
        }
        riskSec += secondsSince(began);
        var memory = Runtime.getRuntime();
        peakHeapBytes = Math.max(peakHeapBytes, memory.totalMemory() - memory.freeMemory());
        if (firstResultSec < 0 && !upserts.isEmpty()) firstResultSec = secondsSince(startedAt);
        assessment.checkedSec = update.checkedSec();
        if (!cancelled)
            listener.delta(
                    new AssessmentRunner.Delta(
                            id,
                            upserts,
                            removed,
                            update.checkedSec(),
                            update.stats().failed()));
    }

    private String eventId(Conjunction c) {
        return String.join(
                "-",
                assessment.catalog.contentId().substring(0, 8),
                Integer.toString(c.noradA()),
                Integer.toString(c.noradB()),
                Long.toString(Math.round(c.tcaSec())));
    }

    private ConjunctionEvent event(String eventId, Conjunction c) {
        return ConjunctionEvent.assess(
                eventId,
                new ConjunctionEvent.Body(
                        name(c.noradA()), c.noradA(), c.stateA(), c.elementAgeDaysA()),
                new ConjunctionEvent.Body(
                        name(c.noradB()), c.noradB(), c.stateB(), c.elementAgeDaysB()),
                UtcTime.plusSeconds(windowStart, c.tcaSec()),
                ConjunctionEvent.RiskAssumptions.DEFAULT,
                provenance);
    }

    private String name(int noradId) {
        String name = elementsOf.get(noradId).displayName();
        return name.isEmpty() ? "OBJECT " + noradId : name;
    }

    private String provenance(CatalogService.PinnedCatalog catalog) {
        var source = catalog.sources().getFirst();
        return String.format(
                Locale.ROOT,
                "%s snapshot %s (content %s), %,d objects; window %s + %d h; SGP4 states in TEME; assumed age-scaled TLE RTN sigma; combined HBR 10 m.",
                source.name(),
                source.version(),
                catalog.contentId().substring(0, 12),
                catalog.objects().size(),
                windowStart,
                window.toHours());
    }

    private void finish(Assessment.Status status) {
        assessment.status = status;
        listener.finished(assessment.copy(), List.copyOf(events.values()));
    }

    /** @param stats null if the run was cancelled: then only what is known is filled in */
    private Assessment.Timings timings(Screener.Stats stats) {
        double totalSec = secondsSince(startedAt);
        long peakHeapMb = peakHeapBytes >> 20;
        if (stats == null)
            return new Assessment.Timings(
                    0, firstResultSec, 0, riskSec, totalSec, peakHeapMb, 0, 0, 0, 0);
        return new Assessment.Timings(
                catalogSec,
                firstResultSec,
                screeningSec,
                riskSec,
                totalSec,
                peakHeapMb,
                stats.propagateSec(),
                stats.filterSec(),
                stats.refineSec(),
                stats.failed());
    }

    private static String message(Throwable ex) {
        Throwable cause =
                ex instanceof ExecutionException && ex.getCause() != null ? ex.getCause() : ex;
        String message = cause.getMessage();
        return message == null || message.isBlank() ? cause.getClass().getSimpleName() : message;
    }

    private static double secondsSince(long nanoTime) {
        return (System.nanoTime() - nanoTime) / 1e9;
    }
}
