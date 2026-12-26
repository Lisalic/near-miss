package satcol.cli;

import satcol.OrekitSetup;
import satcol.catalog.GpElements;
import satcol.risk.CovarianceModel;
import satcol.screen.Conjunction;
import satcol.screen.Screener;
import satcol.screen.ScreeningConfig;
import satcol.util.UtcTime;
import satcol.validate.SocratesComparison;
import satcol.validate.SocratesProbabilityComparison;
import satcol.visibility.PassPredictor;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The command line: fetch, screen, passes, socrates and socrates-pc. */
public final class ScreeningCli {
    private static final int PRINTED_EVENTS = 10;

    private ScreeningCli() {}

    public static void main(String[] arguments) throws Exception {
        if (arguments.length == 0)
            exit("usage: fetch|screen|passes|socrates|socrates-pc [options]");
        CliOptions options = CliOptions.parse(arguments);
        OrekitSetup.init();
        switch (arguments[0]) {
            case "fetch" -> fetch(options);
            case "screen" -> screen(options);
            case "passes" -> passes(options);
            case "socrates" ->
                    SocratesComparison.run(
                            options.catalog(),
                            Path.of(options.text("out", "results/s3_socrates.json")));
            case "socrates-pc" ->
                    SocratesProbabilityComparison.run(
                            options.catalog(),
                            Path.of(options.text("out", "results/s4_socrates_pc.json")),
                            options.integer("sample", 3000));
            default -> exit("unknown command " + arguments[0]);
        }
    }

    private static void exit(String message) {
        System.err.println(message);
        System.exit(2);
    }

    private static void fetch(CliOptions options) throws IOException, InterruptedException {
        List<GpElements> catalog = options.catalog();
        System.out.printf(
                "%d objects (%d deep-space)%n",
                catalog.size(), catalog.stream().filter(GpElements::isDeepSpace).count());
    }

    static void screen(CliOptions options) throws IOException, InterruptedException {
        // Checked first, so that a mistake shows before the long part.
        ScreeningCsv.RiskModel risk = riskModel(options);
        List<GpElements> all = options.catalog();
        List<GpElements> catalog =
                all.subList(0, Math.min(all.size(), options.integer("limit", all.size())));
        double days = options.number("days", 7);
        ScreeningConfig config =
                ScreeningConfig.defaults(days)
                        .withThreshold(options.number("threshold", 5))
                        .withStep(options.number("step", 10))
                        .withCellFactor(options.number("cell", 2))
                        .withGrid(!options.has("brute"));
        LocalDateTime start = options.start();
        System.out.printf(
                Locale.ROOT,
                "screening %d objects over %.1f days from %s UTC, d=%.1f km, h=%.0f s, %s%n",
                catalog.size(),
                days,
                start,
                config.thresholdKm(),
                config.stepSec(),
                config.useGrid() ? "grid" : "brute force");
        long began = System.nanoTime();
        var result = Screener.screen(catalog, CliOptions.wholeSecond(start), config);
        print(result, (System.nanoTime() - began) / 1e9);

        Map<Integer, String> nameOf = new HashMap<>();
        for (GpElements e : catalog) nameOf.put(e.noradId(), e.name());
        Path out = Path.of(options.text("out", "results/conjunctions.csv"));
        Files.createDirectories(out.toAbsolutePath().getParent());
        try (var writer = new PrintWriter(Files.newBufferedWriter(out))) {
            ScreeningCsv.write(writer, result.events(), nameOf, start, risk);
        }
        if (risk != null)
            System.out.println(
                    "Pc uses assumed covariance and guessed sizes; slow encounters (<0.5 km/s) have blank Pc."
                            + " Maximum Pc is conditional on the SOCRATES covariance shape.");
        System.out.println("wrote " + out);
        for (Conjunction c : result.events().stream().limit(PRINTED_EVENTS).toList())
            System.out.printf(
                    Locale.ROOT,
                    "  %7.3f km  %6.2f km/s  %s  %s x %s%n",
                    c.missKm(),
                    c.speedKmS(),
                    ScreeningCsv.utc(start, c.tcaSec()),
                    nameOf.get(c.noradA()),
                    nameOf.get(c.noradB()));
    }

    private static void print(Screener.Result result, double wallSec) {
        var stats = result.stats();
        System.out.printf(
                Locale.ROOT,
                "done in %.1f s: propagate %.1f s, filter %.1f s, refine %.1f s%n",
                wallSec,
                stats.propagateSec(),
                stats.filterSec(),
                stats.refineSec());
        System.out.printf(
                Locale.ROOT,
                "%d fine steps, %d candidate samples, %d refinements, %d conjunctions, %d objects failed SGP4%n",
                stats.steps(),
                stats.candidates(),
                stats.refinements(),
                result.events().size(),
                stats.failed());
    }

    /** Null without {@code --risk}. */
    private static ScreeningCsv.RiskModel riskModel(CliOptions options) {
        String name = options.text("covariance", "tle");
        CovarianceModel covariance =
                switch (name) {
                    case "tle" -> CovarianceModel.TLE_DEFAULT;
                    case "socrates" -> CovarianceModel.SOCRATES;
                    default ->
                            throw new IllegalArgumentException(
                                    "--covariance must be tle or socrates");
                };
        Double radiusKm = options.has("radius-m") ? options.number("radius-m", 0) / 1000 : null;
        if (radiusKm != null && !(radiusKm > 0 && Double.isFinite(radiusKm)))
            throw new IllegalArgumentException(
                    "--radius-m must be finite and positive (combined radius)");
        if (options.has("risk")) return new ScreeningCsv.RiskModel(name, covariance, radiusKm);
        if (options.has("covariance") || radiusKm != null)
            throw new IllegalArgumentException("--covariance and --radius-m require --risk");
        return null;
    }

    private static void passes(CliOptions options) throws IOException, InterruptedException {
        double latitude = options.number("lat", 38.8895),
                longitude = options.number("lon", -77.0353),
                altitudeM = options.number("alt", 0);
        int noradId = options.integer("norad", 25544);
        LocalDateTime start = options.start();
        GpElements elements =
                options.catalog().stream()
                        .filter(e -> e.noradId() == noradId)
                        .findFirst()
                        .orElseThrow(
                                () ->
                                        new IllegalArgumentException(
                                                "NORAD " + noradId + " not in catalog"));
        var predictor =
                new PassPredictor(
                        latitude,
                        longitude,
                        altitudeM,
                        options.number("min-el", 10),
                        options.number("sun-el", -6));
        System.out.printf(
                Locale.ROOT,
                "%s (%d), elements epoch %s; observer %.4f, %.4f, %.0f m; from %s UTC%n",
                elements.name(),
                noradId,
                elements.epoch(),
                latitude,
                longitude,
                altitudeM,
                start);
        double durationSec = options.number("days", 3) * UtcTime.DAY_SEC;
        predictor.passes(elements, CliOptions.wholeSecond(start), durationSec).stream()
                .filter(pass -> pass.visible() || options.has("all"))
                .forEach(pass -> System.out.println(describe(pass)));
    }

    private static String describe(PassPredictor.Pass pass) {
        var rise = pass.rise();
        var top = pass.culmination();
        var set = pass.set();
        String line =
                String.format(
                        Locale.ROOT,
                        "rise %s %3s %5.1f°  max %s el %4.1f° az %5.1f° %-3s  set %s %3s",
                        rise.time(),
                        rise.compass(),
                        rise.azimuthDeg(),
                        top.time(),
                        top.elevationDeg(),
                        top.azimuthDeg(),
                        top.compass(),
                        set.time(),
                        set.compass());
        if (!pass.visible()) return line;
        return line
                + String.format(
                        Locale.ROOT,
                        "  | visible %s to %s mag %.1f",
                        describe(pass.visibleStart()),
                        describe(pass.visibleEnd()),
                        pass.magnitude());
    }

    private static String describe(PassPredictor.Look look) {
        return String.format(
                Locale.ROOT,
                "%s (%s, el %.0f°)",
                look.time(),
                look.compass(),
                look.elevationDeg());
    }
}
