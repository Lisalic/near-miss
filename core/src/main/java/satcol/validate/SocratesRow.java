package satcol.validate;

import satcol.OrekitSetup;
import satcol.catalog.CatalogFetcher;
import satcol.catalog.GpElements;
import satcol.util.Csv;
import satcol.util.UtcTime;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/** @param maxProbability NaN if missing, like {@code dilutionKm} */
record SocratesRow(
        Listed first,
        Listed second,
        LocalDateTime tca,
        double missKm,
        double speedKmS,
        double maxProbability,
        double dilutionKm) {

    /** @param ageDays the age of its elements at the closest approach */
    record Listed(int noradId, String name, double ageDays) {}

    private static final String URL = "https://celestrak.org/SOCRATES/sort-minRange.csv";
    private static final String FILE = "socrates-sort-minRange.csv";
    private static final Duration MAX_AGE = Duration.ofHours(14);

    /** About 50 s, more than the rounding of the ages. */
    private static final double SAME_EPOCH_DAYS = .0006;

    /** The stored table, however old it is, or a download if there is none. */
    static List<SocratesRow> stored() throws IOException, InterruptedException {
        Path file = OrekitSetup.dataDir().resolve("catalog").resolve(FILE);
        return Files.exists(file) ? read(file) : recent();
    }

    static List<SocratesRow> recent() throws IOException, InterruptedException {
        var fetcher = new CatalogFetcher(OrekitSetup.dataDir().resolve("catalog"));
        return read(fetcher.cached(URL, FILE, MAX_AGE));
    }

    static List<SocratesRow> read(Path csv) throws IOException {
        List<String> lines = Files.readAllLines(csv);
        var header = new Csv.Header(lines.getFirst());
        return lines.stream()
                .skip(1)
                .filter(line -> !line.isBlank())
                .map(line -> parse(header.row(line)))
                .toList();
    }

    private static SocratesRow parse(Csv.Row row) {
        return new SocratesRow(
                listed(row, "1"),
                listed(row, "2"),
                LocalDateTime.parse(row.text("TCA").replace(' ', 'T')),
                row.number("TCA_RANGE"),
                row.number("TCA_RELATIVE_SPEED"),
                numberOrNan(row.text("MAX_PROB")),
                numberOrNan(row.text("DILUTION")));
    }

    private static Listed listed(Csv.Row row, String which) {
        return new Listed(
                row.integer("NORAD_CAT_ID_" + which),
                row.text("OBJECT_NAME_" + which),
                row.number("DSE_" + which));
    }

    private static double numberOrNan(String text) {
        try {
            return Double.parseDouble(text);
        } catch (NumberFormatException ex) {
            return Double.NaN;
        }
    }

    List<Listed> objects() {
        return List.of(first, second);
    }

    /** Whether the age listed for an object fits these elements, so that both used the same. */
    boolean isFrom(GpElements elements, Listed object) {
        double epoch = days(tca) - object.ageDays;
        return Math.abs(days(elements.epoch()) - epoch) <= SAME_EPOCH_DAYS;
    }

    private static double days(LocalDateTime utc) {
        return utc.toEpochSecond(ZoneOffset.UTC) / UtcTime.DAY_SEC
                + utc.getNano() * 1e-9 / UtcTime.DAY_SEC;
    }
}
