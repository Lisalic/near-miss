package satcol.cli;

import org.orekit.time.AbsoluteDate;

import satcol.OrekitSetup;
import satcol.catalog.CatalogFetcher;
import satcol.catalog.GpElements;
import satcol.catalog.OmmCsv;
import satcol.util.UtcTime;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The {@code --name value} pairs after a command; without a value a name is just switched on. */
record CliOptions(Map<String, String> values) {

    static CliOptions parse(String[] arguments) {
        Map<String, String> values = new HashMap<>();
        for (int i = 1; i < arguments.length; i++) {
            if (!arguments[i].startsWith("--")) continue;
            String name = arguments[i].substring(2);
            boolean hasValue = i + 1 < arguments.length && !arguments[i + 1].startsWith("--");
            values.put(name, hasValue ? arguments[++i] : "true");
        }
        return new CliOptions(values);
    }

    boolean has(String name) {
        return values.containsKey(name);
    }

    String text(String name, String fallback) {
        return values.getOrDefault(name, fallback);
    }

    double number(String name, double fallback) {
        return has(name) ? Double.parseDouble(values.get(name)) : fallback;
    }

    int integer(String name, int fallback) {
        return has(name) ? Integer.parseInt(values.get(name)) : fallback;
    }

    /** The start of the window in UTC: {@code --start}, or the current minute. */
    LocalDateTime start() {
        return has("start")
                ? LocalDateTime.parse(values.get("start"))
                : LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MINUTES);
    }

    static AbsoluteDate wholeSecond(LocalDateTime time) {
        return UtcTime.orekit(time.truncatedTo(ChronoUnit.SECONDS));
    }

    /** The objects from {@code --source}: a provider or an OMM CSV file. */
    List<GpElements> catalog() throws IOException, InterruptedException {
        var fetcher = new CatalogFetcher(OrekitSetup.dataDir().resolve("catalog"));
        String source = text("source", "celestrak");
        return switch (source) {
            case "celestrak" -> fetcher.celestrak();
            case "spacetrack" -> fetcher.spaceTrack();
            default -> OmmCsv.read(Path.of(source));
        };
    }
}
