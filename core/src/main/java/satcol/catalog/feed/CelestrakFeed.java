package satcol.catalog.feed;

import satcol.catalog.GpElements;
import satcol.catalog.OmmCsv;
import satcol.util.Sha256;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** CelesTrak refuses repeated downloads of unchanged data, so its index page is checked first. */
public final class CelestrakFeed implements CatalogFeed {
    public static final String ID = "celestrak-gp";

    private static final String ACTIVE = "GROUP=active";

    /** In download order. */
    static final List<String> QUERIES =
            List.of(
                    ACTIVE,
                    "GROUP=cosmos-2251-debris",
                    "GROUP=fengyun-1c-debris",
                    "GROUP=iridium-33-debris",
                    "GROUP=analyst",
                    "SPECIAL=GPZ-PLUS",
                    "SPECIAL=DECAYING",
                    "GROUP=last-30-days");

    private static final Set<String> MAY_BE_EMPTY =
            Set.of("SPECIAL=DECAYING", "GROUP=last-30-days");
    private static final int MIN_ACTIVE_OBJECTS = 5000;

    private static final URI INDEX = URI.create("https://celestrak.org/NORAD/elements/");
    private static final Duration INTERVAL = Duration.ofHours(2);
    private static final Pattern CURRENT_AS_OF =
            Pattern.compile("Current as of\\s+(\\d{4} \\w{3} \\d{1,2} \\d{2}:\\d{2}:\\d{2}) UTC");
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("yyyy MMM d HH:mm:ss", Locale.ROOT);

    private final ProviderClient client;
    private final int minActiveObjects;

    public CelestrakFeed(HttpTransport http) {
        this(http, MIN_ACTIVE_OBJECTS);
    }

    CelestrakFeed(HttpTransport http, int minActiveObjects) {
        this.client = new ProviderClient("CelesTrak", http);
        this.minActiveObjects = minActiveObjects;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "CelesTrak GP";
    }

    @Override
    public Duration checkInterval() {
        return INTERVAL;
    }

    @Override
    public Outcome check(
            Optional<SnapshotStore.Snapshot> current,
            SnapshotStore.State state,
            Instant now,
            Consumer<String> progress)
            throws FeedException, InterruptedException {
        progress.accept("Checking CelesTrak");
        Optional<Instant> published = publishedAt();
        if (published.isPresent()
                && published.equals(
                        current.flatMap(s -> s.instant(SnapshotMetadata.PUBLISHED_AT))))
            return new Unchanged("CelesTrak GP still current as of " + published.get());

        Map<String, byte[]> files = new LinkedHashMap<>();
        Map<String, String> counts = new LinkedHashMap<>();
        List<GpElements> all = new ArrayList<>();
        for (String query : QUERIES) {
            progress.accept(
                    "Downloading CelesTrak " + (files.size() + 1) + "/" + QUERIES.size());
            byte[] csv = download(query);
            List<GpElements> objects = validated(query, csv, now);
            if (query.equals(ACTIVE)) requireNoCollapse(objects.size(), current);
            files.put(fileName(query), csv);
            counts.put(countKey(query), String.valueOf(objects.size()));
            all.addAll(objects);
        }
        return new Download(files, metadata(files, counts, all, published));
    }

    /** When the data was last updated; empty if the index page doesn't say. */
    private Optional<Instant> publishedAt() throws FeedException, InterruptedException {
        var index = client.get(INDEX, Map.of(), Duration.ofSeconds(30));
        if (index.status() == 403 || index.status() == 429)
            throw ProviderClient.refused(
                    index,
                    "CelesTrak returned HTTP " + index.status() + "; not retrying",
                    INTERVAL);
        return index.status() == 200 ? currentAsOf(index.text()) : Optional.empty();
    }

    static Optional<Instant> currentAsOf(String html) {
        Matcher m = CURRENT_AS_OF.matcher(html);
        if (!m.find()) return Optional.empty();
        try {
            return Optional.of(LocalDateTime.parse(m.group(1), STAMP).toInstant(ZoneOffset.UTC));
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    private byte[] download(String query) throws FeedException, InterruptedException {
        URI uri = INDEX.resolve("gp.php?" + query + "&FORMAT=CSV");
        var response = client.get(uri, Map.of(), Duration.ofMinutes(5));
        if (response.status() != 200)
            throw ProviderClient.refused(
                    response,
                    "CelesTrak returned HTTP "
                            + response.status()
                            + " for "
                            + query
                            + "; stopping without retrying",
                    INTERVAL);
        return response.body();
    }

    private List<GpElements> validated(String query, byte[] csv, Instant now)
            throws FeedException {
        boolean mayBeEmpty = MAY_BE_EMPTY.contains(query);
        if (mayBeEmpty && new String(csv, StandardCharsets.UTF_8).isBlank()) return List.of();
        int minimum = query.equals(ACTIVE) ? minActiveObjects : mayBeEmpty ? 0 : 1;
        return OmmValidator.validate(csv, "CelesTrak " + query, minimum, now);
    }

    /** A list of half the earlier size is more likely an error than a change. */
    private static void requireNoCollapse(int active, Optional<SnapshotStore.Snapshot> current)
            throws FeedException {
        String before = current.map(s -> s.get(countKey(ACTIVE))).orElse(null);
        if (before != null && active < Integer.parseInt(before) / 2)
            throw new FeedException(
                    "CelesTrak active list shrank from %s to %d records; keeping the previous snapshot"
                            .formatted(before, active),
                    INTERVAL);
    }

    private static Map<String, String> metadata(
            Map<String, byte[]> files,
            Map<String, String> counts,
            List<GpElements> all,
            Optional<Instant> published) {
        String content =
                Sha256.hex(
                        files.entrySet().stream()
                                .map(f -> f.getKey() + "=" + Sha256.hex(f.getValue()) + ";")
                                .collect(Collectors.joining()));
        Map<String, String> metadata =
                SnapshotMetadata.of(
                        "celestrak-"
                                + published
                                        .map(Instant::toString)
                                        .orElse("sha-" + content.substring(0, 16)),
                        "CelesTrak GP (celestrak.org), public groups: "
                                + String.join(", ", QUERIES),
                        content,
                        GpElements.newestPerObject(all));
        metadata.putAll(counts);
        published.ifPresent(p -> metadata.put(SnapshotMetadata.PUBLISHED_AT, p.toString()));
        metadata.put("format", "OMM CSV");
        return metadata;
    }

    private static String fileName(String query) {
        return query.toLowerCase(Locale.ROOT).replace('=', '-') + ".csv";
    }

    private static String countKey(String query) {
        return "count." + fileName(query);
    }

    /** The objects listed as active satellites; empty if the snapshot has no such list. */
    static Set<Integer> activeIds(SnapshotStore.Snapshot s) throws IOException {
        String file = fileName(ACTIVE);
        if (!s.files().contains(file)) return Set.of();
        return OmmCsv.read(s.file(file)).stream()
                .map(GpElements::noradId)
                .collect(Collectors.toSet());
    }
}
