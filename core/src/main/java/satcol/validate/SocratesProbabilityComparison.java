package satcol.validate;

import org.orekit.time.AbsoluteDate;

import satcol.catalog.GpElements;
import satcol.propagate.Sgp4;
import satcol.risk.CollisionProbability;
import satcol.risk.CovarianceModel;
import satcol.risk.EncounterPlane;
import satcol.risk.PlaneGaussian;
import satcol.screen.ClosestApproach;
import satcol.screen.ObjectPair;
import satcol.util.AtomicFiles;
import satcol.util.Quantiles;
import satcol.util.UtcTime;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;
import java.util.stream.Collectors;

/** Tests which dilution threshold and combined radius reproduce the numbers SOCRATES lists. */
public final class SocratesProbabilityComparison {
    private static final double SEARCH_SEC = 120;

    /** Rows nearer, or slower (km/s), than this are too sensitive to compare. */
    private static final double MIN_MISS_KM = .1, MIN_SPEED_KMS = .1;

    /** With so small a body the largest probability grows with the square of its radius. */
    private static final double PROBE_RADIUS_KM = .001;

    private static final int PRINTED_CHARS = 4000;

    private record Estimate(
            SocratesRow row,
            Map<Dilution, Double> dilutionKm,
            double radiusKm,
            double alignedRadiusKm,
            double aspectRatio) {
        double ratio(Dilution definition) {
            return dilutionKm.get(definition) / row.dilutionKm();
        }

        String line() {
            return String.format(
                    Locale.ROOT,
                    "  %6d x %6d  d=%.3f km  MAX_PROB=%.3e  DIL=%.3f  ours: k*s1=%.3f k*s2=%.3f  R=%.2f m%n",
                    row.first().noradId(),
                    row.second().noradId(),
                    row.missKm(),
                    row.maxProbability(),
                    row.dilutionKm(),
                    dilutionKm.get(Dilution.MAJOR),
                    dilutionKm.get(Dilution.MINOR),
                    radiusKm * 1000);
        }
    }

    /** What SOCRATES might mean by the dilution threshold; k is the scale of the covariance. */
    private enum Dilution {
        MAJOR("k*sigma_major"),
        MINOR("k*sigma_minor"),
        ALONG_MISS("k*sigma_missdir"),
        BASE("k*0.1km"),
        MEAN("k*sqrt(s1*s2)"),
        CIRCULAR("d/sqrt2"),
        ALIGNED_MINOR("aligned_minor");

        final String label;

        Dilution(String label) {
            this.label = label;
        }
    }

    private SocratesProbabilityComparison() {}

    public static void run(List<GpElements> objects, Path out, int sample)
            throws IOException, InterruptedException {
        Map<Integer, GpElements> catalog = new HashMap<>();
        for (GpElements e : objects) catalog.put(e.noradId(), e);
        List<SocratesRow> rows = sample(catalog, sample);
        AbsoluteDate start =
                UtcTime.orekit(
                        rows.stream()
                                .map(SocratesRow::tca)
                                .min(Comparable::compareTo)
                                .orElseThrow()
                                .truncatedTo(ChronoUnit.DAYS));
        List<Estimate> estimates =
                rows.stream()
                        .map(row -> estimate(row, catalog, start))
                        .filter(Objects::nonNull)
                        .toList();
        int printed = 0;
        for (Estimate e : estimates) {
            if (printed >= PRINTED_CHARS) break;
            System.out.print(e.line());
            printed += e.line().length();
        }
        int rejected = rows.size() - estimates.size();
        System.out.printf(
                "rows used %d, rejected for geometry mismatch %d%n", estimates.size(), rejected);
        AtomicFiles.replace(
                out, (compare(estimates, rejected) + "\n").getBytes(StandardCharsets.UTF_8));
        Path table =
                out.resolveSibling(out.getFileName().toString().replace(".json", "_rows.csv"));
        AtomicFiles.replace(table, table(estimates).getBytes(StandardCharsets.UTF_8));
        System.out.println("wrote " + out + " and " + table);
    }

    /** A random choice, always the same, of the rows that can be compared. */
    private static List<SocratesRow> sample(Map<Integer, GpElements> catalog, int size)
            throws IOException, InterruptedException {
        List<SocratesRow> inCatalog =
                SocratesRow.stored().stream()
                        .filter(
                                row ->
                                        row.objects().stream()
                                                .allMatch(o -> catalog.containsKey(o.noradId())))
                        .filter(row -> !(row.missKm() < MIN_MISS_KM))
                        .filter(row -> !(row.speedKmS() < MIN_SPEED_KMS))
                        .filter(row -> row.maxProbability() > 0 && row.maxProbability() < 1)
                        .toList();
        List<SocratesRow> matched =
                inCatalog.stream()
                        .filter(
                                row ->
                                        row.objects().stream()
                                                .allMatch(
                                                        o ->
                                                                row.isFrom(
                                                                        catalog.get(o.noradId()),
                                                                        o)))
                        .collect(Collectors.toCollection(ArrayList::new));
        System.out.printf(
                "SOCRATES rows with both objects in our catalog: %d, both epoch-matched: %d%n",
                inCatalog.size(), matched.size());
        Collections.shuffle(matched, new Random(7));
        return matched.subList(0, Math.min(size, matched.size()));
    }

    /** Null if our geometry differs too much from SOCRATES'. */
    private static Estimate estimate(
            SocratesRow row, Map<Integer, GpElements> catalog, AbsoluteDate start) {
        double sec = UtcTime.orekit(row.tca()).durationFrom(start);
        ClosestApproach found;
        try {
            found =
                    ClosestApproach.find(
                            new Sgp4(catalog.get(row.first().noradId()), start),
                            new Sgp4(catalog.get(row.second().noradId()), start),
                            sec - SEARCH_SEC,
                            sec + SEARCH_SEC);
        } catch (RuntimeException ex) {
            return null;
        }
        double miss = row.missKm();
        if (found == null || Math.abs(found.missKm() - miss) > .02 * miss + .002) return null;
        PlaneGaussian ours =
                CovarianceModel.SOCRATES.project(
                        new EncounterPlane(found.stateA(), found.stateB()),
                        found.stateA(),
                        found.stateB(),
                        0,
                        0);
        PlaneGaussian g =
                new PlaneGaussian(miss, 0, ours.varX(), ours.covXY(), ours.varY());
        double major = g.principal().sigmaMajor(), minor = g.principal().sigmaMinor();
        double ratio = major / minor;
        double k = CollisionProbability.maxOverScale(g, PROBE_RADIUS_KM).scale();
        double radius =
                radiusFor(row, r -> CollisionProbability.maxOverScale(g, r).probability());
        double aligned =
                radiusFor(
                        row,
                        r ->
                                CollisionProbability.maxOverScaleAndOrientation(miss, ratio, r)
                                        .probability());
        Map<Dilution, Double> dilution =
                Map.of(
                        Dilution.MAJOR, k * major,
                        Dilution.MINOR, k * minor,
                        Dilution.ALONG_MISS, k * Math.sqrt(g.varX()),
                        Dilution.BASE, k * .1,
                        Dilution.MEAN, k * Math.sqrt(major * minor),
                        Dilution.CIRCULAR, miss / Math.sqrt(2),
                        Dilution.ALIGNED_MINOR,
                                CollisionProbability.maxOverScaleAndOrientation(
                                                miss, ratio, aligned)
                                        .scale());
        return new Estimate(row, dilution, radius, aligned, ratio);
    }

    /** The radius at which the largest probability is the listed one, in two steps. */
    private static double radiusFor(SocratesRow row, Function<Double, Double> maxProbability) {
        double radius = PROBE_RADIUS_KM;
        for (int step = 0; step < 2; step++)
            radius *= Math.sqrt(row.maxProbability() / maxProbability.apply(radius));
        return radius;
    }

    private static String compare(List<Estimate> estimates, int rejected) {
        List<String> ratios = new ArrayList<>();
        for (Dilution definition : Dilution.values()) {
            Quantiles q = quantiles(estimates, e -> e.ratio(definition));
            System.out.printf(
                    Locale.ROOT,
                    "  ours/SOCRATES dilution with %-16s: median %.4f, p5 %.4f, p95 %.4f%n",
                    definition.label,
                    q.median(),
                    q.at(.05),
                    q.at(.95));
            ratios.add(
                    String.format(
                            Locale.ROOT,
                            "\"%s\":{\"median\":%.5f,\"p5\":%.5f,\"p95\":%.5f}",
                            definition.label,
                            q.median(),
                            q.at(.05),
                            q.at(.95)));
        }
        Quantiles radii = quantiles(estimates, e -> e.alignedRadiusKm * 1000);
        System.out.printf(
                Locale.ROOT,
                "  inferred combined radius (m): median %.2f, p5 %.2f, p95 %.2f%n",
                radii.median(),
                radii.at(.05),
                radii.at(.95));
        Quantiles spread = radiusSpread(estimates);
        System.out.printf(
                Locale.ROOT,
                "  same-pair radius spread (max/min-1) over %d pairs: median %.4f, p95 %.4f%n",
                spread.count(),
                spread.median(),
                spread.at(.95));
        return String.format(
                Locale.ROOT,
                "{\"rows_used\":%d,\"rows_rejected_geometry\":%d,\"dilution_ratio\":{%s},"
                        + "\"inferred_radius_m\":{\"median\":%.3f,\"p5\":%.3f,\"p95\":%.3f},"
                        + "\"same_pair_radius_spread\":{\"pairs\":%d,\"median\":%.5f,\"p95\":%.5f}}",
                estimates.size(),
                rejected,
                String.join(",", ratios),
                radii.median(),
                radii.at(.05),
                radii.at(.95),
                spread.count(),
                spread.median(),
                spread.at(.95));
    }

    private static Quantiles quantiles(
            List<Estimate> estimates, ToDoubleFunction<Estimate> value) {
        return new Quantiles(estimates.stream().mapToDouble(value).filter(Double::isFinite));
    }

    /** By how much the radius differs between several approaches of one pair: ideally zero. */
    private static Quantiles radiusSpread(List<Estimate> estimates) {
        return new Quantiles(
                estimates.stream()
                        .collect(
                                Collectors.groupingBy(
                                        e ->
                                                ObjectPair.of(
                                                        e.row.first().noradId(),
                                                        e.row.second().noradId()),
                                        Collectors.summarizingDouble(Estimate::alignedRadiusKm)))
                        .values()
                        .stream()
                        .filter(radii -> radii.getCount() > 1)
                        .mapToDouble(radii -> radii.getMax() / radii.getMin() - 1));
    }

    private static String table(List<Estimate> estimates) {
        StringBuilder csv =
                new StringBuilder(
                        "NORAD_1,NORAD_2,aspect_ratio,dilution_ratio_ours_over_socrates,inferred_combined_radius_m\n");
        for (Estimate e : estimates)
            csv.append(
                    String.format(
                            Locale.ROOT,
                            "%d,%d,%.4f,%.5f,%.3f%n",
                            e.row.first().noradId(),
                            e.row.second().noradId(),
                            e.aspectRatio,
                            e.ratio(Dilution.ALIGNED_MINOR),
                            e.alignedRadiusKm * 1000));
        return csv.toString();
    }
}
