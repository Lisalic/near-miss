package satcol.assessment;

import satcol.catalog.feed.CatalogService;
import satcol.util.PropertiesFiles;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** The file of a stored assessment. Files of earlier app versions must stay readable. */
final class AssessmentFormat {
    private static final String FIRST_LINE = "#near-miss-assessment 1",
            OLD_FIRST_LINE = "#orbital-ops-assessment 1", // before the app was renamed
            BEFORE_EVENTS = "---",
            LAST_LINE = "--- end",
            UNKNOWN_PC = "U";

    /** Id, two names with NORAD ids, time, two states, two ages, radius and probability. */
    private static final int FIELDS = 22;

    private AssessmentFormat() {}

    static byte[] write(Assessment assessment, List<ConjunctionEvent> events) throws IOException {
        StringBuilder text = new StringBuilder(FIRST_LINE).append('\n');
        // Java starts property files with a comment that holds the time.
        PropertiesFiles.format(properties(assessment, events), null)
                .lines()
                .filter(line -> !line.startsWith("#"))
                .forEach(line -> text.append(line).append('\n'));
        text.append(BEFORE_EVENTS).append('\n');
        for (ConjunctionEvent e : events) text.append(line(e)).append('\n');
        text.append(LAST_LINE).append('\n');
        var bytes = new ByteArrayOutputStream();
        try (var zip = new GZIPOutputStream(bytes)) {
            zip.write(text.toString().getBytes(StandardCharsets.UTF_8));
        }
        return bytes.toByteArray();
    }

    private static Properties properties(Assessment a, List<ConjunctionEvent> events) {
        Properties p = new Properties();
        p.setProperty("key", a.key);
        p.setProperty("runId", a.runId);
        p.setProperty("model", Assessment.MODEL_VERSION);
        p.setProperty("windowStart", a.windowStart.toString());
        p.setProperty("windowSec", String.valueOf(a.window.toSeconds()));
        p.setProperty("createdAt", a.createdAt.toString());
        p.setProperty("events", String.valueOf(events.size()));
        if (!events.isEmpty()) p.setProperty("provenance", events.getFirst().provenance());
        if (a.timings != null) p.setProperty("timings", format(a.timings));
        var c = a.catalog;
        p.setProperty("catalog.contentId", c.contentId());
        p.setProperty("catalog.objects", String.valueOf(c.objects()));
        p.setProperty("catalog.supplementAdded", String.valueOf(c.supplementAdded()));
        p.setProperty("catalog.supplementExcluded", String.valueOf(c.supplementExcludedByAge()));
        p.setProperty("catalog.medianAgeDays", String.valueOf(c.medianAgeDays()));
        c.ageBands().forEach((band, count) -> p.setProperty("band." + band, count.toString()));
        for (int i = 0; i < c.sources().size(); i++)
            put(p, "source." + i + ".", c.sources().get(i));
        return p;
    }

    private static void put(Properties p, String prefix, CatalogService.Source s) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("feedId", s.feedId());
        values.put("name", s.name());
        values.put("version", s.version());
        values.put("publishedAt", s.publishedAt());
        values.put("upstreamRetrievedAt", s.upstreamRetrievedAt());
        values.put("downloadedAt", s.downloadedAt());
        values.put("lastCheckAt", s.lastCheckAt());
        values.put("sha256", s.sha256());
        values.put("objectCount", s.objectCount());
        values.put("used", s.used());
        values.put("status", s.status());
        values.put("message", s.message());
        values.forEach((name, value) -> PropertiesFiles.putIfPresent(p, prefix + name, value));
    }

    private static String line(ConjunctionEvent e) {
        List<Object> fields = new ArrayList<>(FIELDS);
        fields.add(oneField(e.id()));
        fields.add(oneField(e.primary()));
        fields.add(e.noradA());
        fields.add(oneField(e.secondary()));
        fields.add(e.noradB());
        fields.add(e.tca());
        for (double v : e.stateA()) fields.add(v);
        for (double v : e.stateB()) fields.add(v);
        fields.add(e.elementAgeDaysA());
        fields.add(e.elementAgeDaysB());
        fields.add(e.radiusKm());
        fields.add(e.pc() == null ? UNKNOWN_PC : e.pc());
        return String.join("\t", fields.stream().map(Object::toString).toList());
    }

    private static String oneField(String text) {
        return text.replaceAll("[\t\n\r]", " ");
    }

    /** @throws IOException if the file is damaged or belongs to another key or model version */
    static AssessmentStore.Loaded read(byte[] zipped, String key) throws IOException {
        try (var in =
                new BufferedReader(
                        new InputStreamReader(
                                new GZIPInputStream(new ByteArrayInputStream(zipped)),
                                StandardCharsets.UTF_8))) {
            String first = in.readLine();
            require(
                    FIRST_LINE.equals(first) || OLD_FIRST_LINE.equals(first),
                    "not an assessment file");
            Properties p = PropertiesFiles.parse(linesUntil(BEFORE_EVENTS, in));
            require(
                    Assessment.MODEL_VERSION.equals(p.getProperty("model")),
                    "assessment from a different model version");
            Assessment assessment = assessment(p);
            require(
                    key.equals(p.getProperty("key")) && key.equals(assessment.key),
                    "assessment identity does not match its contents");
            String provenance = p.getProperty("provenance", "");
            List<ConjunctionEvent> events =
                    linesUntil(LAST_LINE, in).lines().map(line -> event(line, provenance)).toList();
            require(
                    events.size() == Integer.parseInt(p.getProperty("events")),
                    "assessment file is incomplete");
            return new AssessmentStore.Loaded(assessment, events);
        }
    }

    private static void require(boolean valid, String problem) throws IOException {
        if (!valid) throw new IOException(problem);
    }

    private static String linesUntil(String end, BufferedReader in) throws IOException {
        StringBuilder lines = new StringBuilder();
        for (String line; (line = in.readLine()) != null; lines.append(line).append('\n'))
            if (line.equals(end)) return lines.toString();
        throw new IOException("assessment file is incomplete");
    }

    private static Assessment assessment(Properties p) {
        var assessment =
                new Assessment(
                        p.getProperty("runId"),
                        Instant.parse(p.getProperty("windowStart")),
                        Duration.ofSeconds(Long.parseLong(p.getProperty("windowSec"))),
                        catalog(p),
                        Assessment.Status.COMPLETE,
                        Instant.parse(p.getProperty("createdAt")));
        assessment.checkedSec = assessment.window.toSeconds();
        String timings = p.getProperty("timings");
        if (timings != null) assessment.timings = timings(timings.split(","));
        return assessment;
    }

    private static Assessment.CatalogSummary catalog(Properties p) {
        List<CatalogService.Source> sources = new ArrayList<>();
        for (int i = 0; p.containsKey("source." + i + ".feedId"); i++)
            sources.add(source(p, "source." + i + "."));
        Map<String, Integer> ageBands = new LinkedHashMap<>();
        for (String band : CatalogService.AGE_BANDS)
            if (p.containsKey("band." + band)) ageBands.put(band, integer(p, "band." + band));
        return new Assessment.CatalogSummary(
                p.getProperty("catalog.contentId"),
                integer(p, "catalog.objects"),
                sources,
                integer(p, "catalog.supplementAdded"),
                integer(p, "catalog.supplementExcluded"),
                ageBands,
                Double.parseDouble(p.getProperty("catalog.medianAgeDays", "NaN")));
    }

    private static CatalogService.Source source(Properties p, String prefix) {
        return new CatalogService.Source(
                p.getProperty(prefix + "feedId"),
                p.getProperty(prefix + "name"),
                p.getProperty(prefix + "version"),
                PropertiesFiles.instant(p, prefix + "publishedAt"),
                PropertiesFiles.instant(p, prefix + "upstreamRetrievedAt"),
                PropertiesFiles.instant(p, prefix + "downloadedAt"),
                PropertiesFiles.instant(p, prefix + "lastCheckAt"),
                p.getProperty(prefix + "sha256"),
                integer(p, prefix + "objectCount"),
                integer(p, prefix + "used"),
                p.getProperty(prefix + "status", ""),
                p.getProperty(prefix + "message", ""),
                null);
    }

    private static int integer(Properties p, String key) {
        return Integer.parseInt(p.getProperty(key, "0"));
    }

    private static String format(Assessment.Timings t) {
        return String.join(
                ",",
                Double.toString(t.catalogSec()),
                Double.toString(t.firstResultSec()),
                Double.toString(t.screeningSec()),
                Double.toString(t.riskSec()),
                Double.toString(t.totalSec()),
                Long.toString(t.peakHeapMb()),
                Double.toString(t.propagateSec()),
                Double.toString(t.filterSec()),
                Double.toString(t.refineSec()),
                Integer.toString(t.failedObjects()));
    }

    private static Assessment.Timings timings(String[] v) {
        return new Assessment.Timings(
                Double.parseDouble(v[0]),
                Double.parseDouble(v[1]),
                Double.parseDouble(v[2]),
                Double.parseDouble(v[3]),
                Double.parseDouble(v[4]),
                Long.parseLong(v[5]),
                Double.parseDouble(v[6]),
                Double.parseDouble(v[7]),
                Double.parseDouble(v[8]),
                Integer.parseInt(v[9]));
    }

    private static ConjunctionEvent event(String line, String provenance) {
        String[] f = line.split("\t", -1);
        if (f.length != FIELDS) throw new IllegalArgumentException("damaged assessment row");
        return ConjunctionEvent.restore(
                f[0],
                body(f[1], f[2], numbers(f, 6), f[18]),
                body(f[3], f[4], numbers(f, 12), f[19]),
                Instant.parse(f[5]),
                f[21].equals(UNKNOWN_PC) ? null : Double.valueOf(f[21]),
                provenance);
    }

    private static ConjunctionEvent.Body body(
            String name, String noradId, double[] state, String ageDays) {
        return new ConjunctionEvent.Body(
                name, Integer.parseInt(noradId), state, Double.parseDouble(ageDays));
    }

    private static double[] numbers(String[] fields, int from) {
        double[] state = new double[6];
        for (int i = 0; i < 6; i++) state[i] = Double.parseDouble(fields[from + i]);
        return state;
    }
}
