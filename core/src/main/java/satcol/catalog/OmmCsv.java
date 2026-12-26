package satcol.catalog;

import satcol.util.Csv;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/** Reads orbital elements from CSV with the column names of the CCSDS OMM standard. */
public final class OmmCsv {
    private static final List<String> REQUIRED =
            List.of(
                    "NORAD_CAT_ID",
                    "EPOCH",
                    "MEAN_MOTION",
                    "ECCENTRICITY",
                    "INCLINATION",
                    "RA_OF_ASC_NODE",
                    "ARG_OF_PERICENTER",
                    "MEAN_ANOMALY",
                    "BSTAR");

    private OmmCsv() {}

    public static List<GpElements> read(Path file) throws IOException {
        try (Reader in = Files.newBufferedReader(file)) {
            return parse(in);
        }
    }

    public static List<GpElements> parse(Reader in) throws IOException {
        return parse(in, false);
    }

    /** @param strict refuse rows that are shorter or longer than the header */
    public static List<GpElements> parse(Reader in, boolean strict) throws IOException {
        BufferedReader lines = new BufferedReader(in);
        String first = lines.readLine();
        if (first == null) return List.of();
        Csv.Header header = new Csv.Header(first);
        for (String column : REQUIRED)
            if (!header.has(column))
                throw new IOException(
                        "OMM CSV is missing column " + column + "; header: " + header);

        List<GpElements> all = new ArrayList<>();
        int lineNumber = 1;
        for (String line; (line = lines.readLine()) != null; ) {
            lineNumber++;
            if (line.isBlank()) continue;
            Csv.Row row = header.row(line);
            if (strict && row.fields().size() != header.size())
                throw new IOException(
                        "row at line %d has %d fields, header has %d"
                                .formatted(lineNumber, row.fields().size(), header.size()));
            try {
                all.add(elements(row));
            } catch (RuntimeException ex) {
                throw new IOException("bad OMM CSV row at line " + lineNumber + ": " + line, ex);
            }
        }
        return all;
    }

    private static GpElements elements(Csv.Row row) {
        String classification = row.text("CLASSIFICATION_TYPE");
        return new GpElements(
                row.integer("NORAD_CAT_ID"),
                row.text("OBJECT_NAME"),
                row.text("OBJECT_ID"),
                epoch(row.text("EPOCH")),
                row.number("MEAN_MOTION", 0),
                row.number("ECCENTRICITY", 0),
                row.number("INCLINATION", 0),
                row.number("RA_OF_ASC_NODE", 0),
                row.number("ARG_OF_PERICENTER", 0),
                row.number("MEAN_ANOMALY", 0),
                row.number("BSTAR", 0),
                row.number("MEAN_MOTION_DOT", 0),
                row.number("MEAN_MOTION_DDOT", 0),
                (int) row.number("EPHEMERIS_TYPE", 0),
                classification.isEmpty() ? 'U' : classification.charAt(0),
                (int) row.number("ELEMENT_SET_NO", 0),
                (int) row.number("REV_AT_EPOCH", 0));
    }

    private static LocalDateTime epoch(String text) {
        return LocalDateTime.parse(
                text.endsWith("Z") ? text.substring(0, text.length() - 1) : text);
    }
}
