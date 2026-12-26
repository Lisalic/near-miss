package satcol.assessment;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.Locale;

public final class RunMetricsLog {
    private static final String COLUMNS =
            "finished_utc,window_start,window_h,objects,encounters,catalog_s,first_result_s,first_shown_s,screening_s,risk_s,total_s,peak_heap_mb,screening_threads\n";

    private final Path file;

    public RunMetricsLog(Path file) {
        this.file = file;
    }

    /** @param firstShownSec when the first result was on screen, from the start of the run */
    public void append(Assessment a, int events, double firstShownSec, int threads)
            throws IOException {
        var t = a.timings;
        if (t == null) return;
        if (!Files.exists(file)) Files.writeString(file, COLUMNS);
        Files.writeString(
                file,
                String.format(
                        Locale.ROOT,
                        "%s,%s,%d,%d,%d,%.1f,%.1f,%.1f,%.1f,%.1f,%.1f,%d,%d%n",
                        Instant.now(),
                        a.windowStart,
                        a.window.toHours(),
                        a.catalog.objects(),
                        events,
                        t.catalogSec(),
                        t.firstResultSec(),
                        firstShownSec,
                        t.screeningSec(),
                        t.riskSec(),
                        t.totalSec(),
                        t.peakHeapMb(),
                        threads),
                StandardOpenOption.APPEND);
    }
}
