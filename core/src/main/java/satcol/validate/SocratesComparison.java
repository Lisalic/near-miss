package satcol.validate;

import org.orekit.time.AbsoluteDate;

import satcol.OrekitSetup;
import satcol.catalog.GpElements;
import satcol.catalog.OmmCsv;
import satcol.propagate.Sgp4;
import satcol.screen.ClosestApproach;
import satcol.screen.Conjunction;
import satcol.screen.ObjectPair;
import satcol.screen.Screener;
import satcol.screen.ScreeningConfig;
import satcol.util.AtomicFiles;
import satcol.util.Quantiles;
import satcol.util.UtcTime;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;
import java.util.stream.Collectors;

/** Compares our close approaches with SOCRATES, for objects with the same elements in both. */
public final class SocratesComparison {
    /** How far our minimum may be from SOCRATES' time: for a single row, and in the screening. */
    private static final double SEARCH_SEC = 300, SAME_SEC = 1;

    /** The file lists at most this many missed and extra approaches. */
    private static final int MAX_LISTED = 50;

    private record Difference(double tcaSec, double missM, double speedMps) {}

    /** @param withoutMinimum rows near whose time the distance has no minimum for us */
    private record Fidelity(
            int withoutMinimum, Quantiles tcaSec, Quantiles missM, Quantiles speedMps) {
        double shareWithin10m() {
            return missM.shareUpTo(10);
        }
    }

    /** SOCRATES leaves out events without an active satellite and most within one fleet. */
    private record Coverage(
            int events,
            int expected,
            List<SocratesRow> missed,
            int outOfScope,
            int sameFleet,
            List<Conjunction> extra) {
        int found() {
            return expected - missed.size();
        }
    }

    private final Map<Integer, GpElements> catalog = new HashMap<>();
    private final List<SocratesRow> rows;

    /** The objects of the table that are in our catalog, and those of them with equal elements. */
    private final Set<Integer> known = new HashSet<>(), matched;

    private final AbsoluteDate start;

    private SocratesComparison(List<GpElements> objects, List<SocratesRow> rows) {
        this.rows = rows;
        for (GpElements e : objects) catalog.put(e.noradId(), e);
        Set<Integer> mismatched = new HashSet<>();
        for (SocratesRow row : rows)
            for (var object : row.objects()) {
                GpElements e = catalog.get(object.noradId());
                if (e == null) continue;
                known.add(object.noradId());
                if (!row.isFrom(e, object)) mismatched.add(object.noradId());
            }
        matched = new HashSet<>(known);
        matched.removeAll(mismatched);
        start = UtcTime.orekit(tcaOf(Comparator.naturalOrder()).truncatedTo(ChronoUnit.MINUTES));
    }

    /** The first of all times in this order. */
    private LocalDateTime tcaOf(Comparator<LocalDateTime> order) {
        return rows.stream().map(SocratesRow::tca).min(order).orElseThrow();
    }

    public static void run(List<GpElements> catalog, Path out)
            throws IOException, InterruptedException {
        List<SocratesRow> rows = SocratesRow.recent();
        System.out.printf("SOCRATES rows: %d%n", rows.size());
        var comparison = new SocratesComparison(catalog, rows);
        List<SocratesRow> comparable = comparison.comparableRows();
        System.out.printf(
                "objects in SOCRATES and our catalog: %d, epoch-matched: %d; rows with both matched: %d%n",
                comparison.known.size(), comparison.matched.size(), comparable.size());
        if (comparable.isEmpty()) return;
        Fidelity fidelity = comparison.compareEach(comparable);
        print(fidelity, comparable.size());
        Coverage coverage = comparison.screenAll(comparable);
        print(coverage, comparison.matched.size());
        String json = comparison.json(comparable.size(), fidelity, coverage);
        AtomicFiles.replace(out, json.getBytes(StandardCharsets.UTF_8));
        System.out.println("wrote " + out);
    }

    private List<SocratesRow> comparableRows() {
        return rows.stream()
                .filter(row -> row.objects().stream().allMatch(o -> matched.contains(o.noradId())))
                .toList();
    }

    private Fidelity compareEach(List<SocratesRow> comparable) {
        List<Difference> found =
                comparable.stream().map(this::difference).filter(Objects::nonNull).toList();
        Function<ToDoubleFunction<Difference>, Quantiles> of =
                field -> new Quantiles(found.stream().mapToDouble(field));
        return new Fidelity(
                comparable.size() - found.size(),
                of.apply(Difference::tcaSec),
                of.apply(Difference::missM),
                of.apply(Difference::speedMps));
    }

    private Difference difference(SocratesRow row) {
        double sec = secondsUntil(row);
        var ours =
                ClosestApproach.find(
                        new Sgp4(catalog.get(row.first().noradId()), start),
                        new Sgp4(catalog.get(row.second().noradId()), start),
                        sec - SEARCH_SEC,
                        sec + SEARCH_SEC);
        if (ours == null) return null;
        return new Difference(
                Math.abs(ours.sec() - sec),
                Math.abs(ours.missKm() - row.missKm()) * 1000,
                Math.abs(ours.speedKmS() - row.speedKmS()) * 1000);
    }

    private double secondsUntil(SocratesRow row) {
        return UtcTime.orekit(row.tca()).durationFrom(start);
    }

    private Coverage screenAll(List<SocratesRow> comparable) throws IOException {
        double last = UtcTime.orekit(tcaOf(Comparator.reverseOrder())).durationFrom(start);
        double duration = Math.ceil(last / 60) * 60 + 60;
        var result =
                Screener.screen(
                        matched.stream().map(catalog::get).toList(),
                        start,
                        ScreeningConfig.defaults(duration / UtcTime.DAY_SEC));
        Set<Integer> failed = Set.copyOf(result.failedNorad());
        List<SocratesRow> expected =
                comparable.stream()
                        .filter(
                                row ->
                                        row.objects().stream()
                                                .noneMatch(o -> failed.contains(o.noradId())))
                        .toList();
        Map<ObjectPair, List<Conjunction>> eventsOf =
                result.events().stream().collect(Collectors.groupingBy(Conjunction::pair));
        Map<Conjunction, Boolean> listed = new IdentityHashMap<>();
        List<SocratesRow> missed = new ArrayList<>();
        for (SocratesRow row : expected) {
            var pair = ObjectPair.of(row.first().noradId(), row.second().noradId());
            double sec = secondsUntil(row);
            List<Conjunction> same =
                    eventsOf.getOrDefault(pair, List.of()).stream()
                            .filter(c -> Math.abs(c.tcaSec() - sec) < SAME_SEC)
                            .toList();
            same.forEach(c -> listed.put(c, true));
            if (same.isEmpty()) missed.add(row);
        }
        List<Conjunction> unlisted =
                result.events().stream().filter(c -> !listed.containsKey(c)).toList();
        return coverage(result.events().size(), expected.size(), missed, unlisted);
    }

    private Coverage coverage(
            int events, int expected, List<SocratesRow> missed, List<Conjunction> unlisted)
            throws IOException {
        Map<Integer, String> nameOf = new HashMap<>();
        for (SocratesRow row : rows)
            for (var object : row.objects()) nameOf.put(object.noradId(), object.name());
        Set<Integer> active = activeSatellites();
        int outOfScope = 0, sameFleet = 0;
        List<Conjunction> extra = new ArrayList<>();
        for (Conjunction c : unlisted) {
            if (!active.contains(c.noradA()) && !active.contains(c.noradB())) outOfScope++;
            else if (areOfOneFleet(nameOf.get(c.noradA()), nameOf.get(c.noradB()))) sameFleet++;
            else extra.add(c);
        }
        return new Coverage(events, expected, missed, outOfScope, sameFleet, extra);
    }

    private static Set<Integer> activeSatellites() throws IOException {
        Path csv = OrekitSetup.dataDir().resolve("catalog/celestrak-active.csv");
        if (!Files.exists(csv)) return Set.of();
        return OmmCsv.read(csv).stream().map(GpElements::noradId).collect(Collectors.toSet());
    }

    /** A "+" after a name means operational: {@code STARLINK-32190 [+]}. */
    static boolean areOfOneFleet(String a, String b) {
        return a != null
                && b != null
                && a.endsWith("[+]")
                && b.endsWith("[+]")
                && !fleet(a).isEmpty()
                && fleet(a).equals(fleet(b));
    }

    private static String fleet(String name) {
        return name.split("[-\\s(\\d]", 2)[0];
    }

    private static void print(Fidelity f, int rows) {
        System.out.printf(
                Locale.ROOT,
                "fidelity over %d rows (%d had no minimum within ±300 s):%n",
                rows,
                f.withoutMinimum);
        print("|ΔTCA| s     median %.4f  p95 %.4f  max %.4f", f.tcaSec);
        print("|Δrange| m   median %.2f  p95 %.2f  max %.2f", f.missM);
        print("|Δspeed| m/s median %.2f  p95 %.2f  max %.2f", f.speedMps);
        System.out.printf(
                Locale.ROOT, "  range within 10 m: %.1f%%%n", 100 * f.shareWithin10m());
    }

    private static void print(String format, Quantiles q) {
        System.out.printf(Locale.ROOT, "  " + format + "%n", q.median(), q.at(.95), q.max());
    }

    private static void print(Coverage c, int objects) {
        System.out.printf(
                "  %d of our events involve no active satellite (outside SOCRATES scope)%n",
                c.outOfScope);
        System.out.printf(
                "  %d are between operational satellites of one fleet (normally not screened by SOCRATES)%n",
                c.sameFleet);
        System.out.printf(
                Locale.ROOT,
                "screening %d matched objects: %d events; SOCRATES rows %d; found %d (recall %.2f%%); %d extra%n",
                objects,
                c.events,
                c.expected,
                c.found(),
                100.0 * c.found() / c.expected,
                c.extra.size());
    }

    private String json(int compared, Fidelity f, Coverage c) {
        String missed =
                c.missed.stream()
                        .limit(MAX_LISTED)
                        .map(
                                row ->
                                        String.format(
                                                Locale.ROOT,
                                                "{\"id1\":%d,\"id2\":%d,\"tca\":\"%s\",\"range_km\":%.3f}",
                                                row.first().noradId(),
                                                row.second().noradId(),
                                                row.tca(),
                                                row.missKm()))
                        .collect(Collectors.joining(","));
        String extra =
                c.extra.stream()
                        .limit(MAX_LISTED)
                        .map(
                                e ->
                                        String.format(
                                                Locale.ROOT,
                                                "{\"id1\":%d,\"id2\":%d,\"tca_s\":%.3f,\"range_km\":%.4f}",
                                                e.noradA(),
                                                e.noradB(),
                                                e.tcaSec(),
                                                e.missKm()))
                        .collect(Collectors.joining(","));
        return String.format(
                Locale.ROOT,
                "{\"socrates_rows\":%d,\"objects_seen\":%d,\"objects_epoch_matched\":%d,\"rows_compared\":%d,"
                        + "\"no_minimum\":%d,\"dtca_s\":%s,\"drange_m\":%s,\"drelspeed_mps\":%s,"
                        + "\"range_within_10m\":%.4f,\"screen_events\":%d,\"out_of_scope_events\":%d,\"same_fleet_events\":%d,"
                        + "\"recall_rows\":%d,\"recall_found\":%d,\"extra_events\":%d,"
                        + "\"missed\":[%s],\"extra\":[%s]}%n",
                rows.size(),
                known.size(),
                matched.size(),
                compared,
                f.withoutMinimum,
                json(f.tcaSec, 6),
                json(f.missM, 3),
                json(f.speedMps, 3),
                f.shareWithin10m(),
                c.events,
                c.outOfScope,
                c.sameFleet,
                c.expected,
                c.found(),
                c.extra.size(),
                missed,
                extra);
    }

    private static String json(Quantiles q, int decimals) {
        String number = "%." + decimals + "f";
        return String.format(
                Locale.ROOT,
                "{\"median\":" + number + ",\"p95\":" + number + ",\"max\":" + number + "}",
                q.median(),
                q.at(.95),
                q.max());
    }
}
