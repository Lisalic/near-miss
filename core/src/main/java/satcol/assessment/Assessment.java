package satcol.assessment;

import satcol.catalog.feed.CatalogService;
import satcol.util.Sha256;
import satcol.util.UtcTime;

import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One screening of the catalog over a window. The app reads a {@link #copy} during the run. */
public final class Assessment {
    public enum Status {
        RUNNING,
        COMPLETE,
        CANCELLED,
        FAILED
    }

    /** Part of {@link #key}: change it when the same input would give other results. */
    public static final String MODEL_VERSION =
            "stream-v1|sgp4-orekit-13.1|h10s-H60s|foster-tle-default|hbr-10m|slow<0.5kms-unknown";

    public static final double THRESHOLD_KM = 5, STEP_SEC = 10, SAMPLE_SEC = 60;
    public static final Duration DEFAULT_WINDOW = Duration.ofHours(24);

    public record CatalogSummary(
            String contentId,
            int objects,
            List<CatalogService.Source> sources,
            int supplementAdded,
            int supplementExcludedByAge,
            Map<String, Integer> ageBands,
            double medianAgeDays) {
        public CatalogSummary {
            sources = List.copyOf(sources);
            ageBands = Collections.unmodifiableMap(new LinkedHashMap<>(ageBands));
        }

        static CatalogSummary of(CatalogService.PinnedCatalog catalog) {
            return new CatalogSummary(
                    catalog.contentId(),
                    catalog.objects().size(),
                    catalog.sources(),
                    catalog.supplementIds().size(),
                    catalog.supplementExcludedByAge(),
                    catalog.epochAgeBands(),
                    catalog.medianEpochAgeDays());
        }
    }

    /** @param firstResultSec from the start of the run; -1 if there was no result */
    public record Timings(
            double catalogSec,
            double firstResultSec,
            double screeningSec,
            double riskSec,
            double totalSec,
            long peakHeapMb,
            double propagateSec,
            double filterSec,
            double refineSec,
            int failedObjects) {}

    public final String runId;
    public final Instant windowStart;
    public final Duration window;

    /** Null until the catalog is loaded. */
    public final CatalogSummary catalog;

    /** The same for the same catalog, window and model: results are stored under it. */
    public final String key;

    public final Instant createdAt;

    public volatile Status status;

    public volatile double checkedSec;

    public volatile String error = "";

    /** When a failed download may be tried again; null if unknown. */
    public volatile Instant retryAt;

    /** Null until the run ends. */
    public volatile Timings timings;

    public Assessment(
            String runId,
            Instant windowStart,
            Duration window,
            CatalogSummary catalog,
            Status status,
            Instant createdAt) {
        this.runId = runId;
        this.windowStart = windowStart;
        this.window = window;
        this.catalog = catalog;
        this.status = status;
        this.createdAt = createdAt;
        key = key(catalog == null ? "none" : catalog.contentId(), windowStart, window);
    }

    Assessment copy() {
        return copy(runId);
    }

    Assessment copy(String newRunId) {
        var copy = new Assessment(newRunId, windowStart, window, catalog, status, createdAt);
        copy.checkedSec = checkedSec;
        copy.error = error;
        copy.retryAt = retryAt;
        copy.timings = timings;
        return copy;
    }

    public Instant windowEnd() {
        return windowStart.plus(window);
    }

    public double secondsUntil(ConjunctionEvent event) {
        return UtcTime.secondsBetween(windowStart, event.tca());
    }

    public boolean complete() {
        return status == Status.COMPLETE;
    }

    static String key(String contentId, Instant windowStart, Duration window) {
        String identity =
                String.join(
                        "|",
                        contentId,
                        windowStart.toString(),
                        Long.toString(window.toSeconds()),
                        Double.toString(THRESHOLD_KM),
                        Double.toString(STEP_SEC),
                        Double.toString(SAMPLE_SEC),
                        MODEL_VERSION);
        return Sha256.hex(identity).substring(0, 32);
    }
}
