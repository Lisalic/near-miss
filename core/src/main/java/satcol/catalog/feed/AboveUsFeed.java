package satcol.catalog.feed;

import satcol.catalog.GpElements;
import satcol.util.Json;
import satcol.util.Sha256;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.zip.GZIPInputStream;

/** aboveus.space, a public copy of the Space-Track catalog. It asks for at most hourly checks. */
public final class AboveUsFeed implements CatalogFeed {
    public static final String ID = "aboveus-spacetrack";

    private static final URI SITE = URI.create("https://aboveus.space");
    private static final URI MANIFEST = SITE.resolve("/api/v1/catalog/manifest.json");
    private static final String ARCHIVE = "spacetrack.csv.gz", CSV = "spacetrack.csv";
    private static final String ARCHIVE_PATH =
            "/api/v1/catalog/snapshots/[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}/spacetrack\\.csv\\.gz";
    private static final long MAX_ARCHIVE_BYTES = 64L << 20, MAX_CSV_BYTES = 256L << 20;

    private static final Duration INTERVAL = Duration.ofHours(1);
    private static final Duration FAULT_BACKOFF = Duration.ofHours(6);
    private static final Set<Integer> BUSY = Set.of(429, 503);

    private static final String ETAG = "etag", LAST_DECISION = "lastDecision", STALE = "stale";

    private final ProviderClient client;
    private final Duration maxElementAge;

    public AboveUsFeed(HttpTransport http, Duration maxElementAge) {
        this.client = new ProviderClient("Above Us", http);
        this.maxElementAge = maxElementAge;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "Above Us Space-Track mirror";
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
        progress.accept("Checking Space-Track mirror");
        Optional<Manifest> changed = changedManifest(state);
        if (changed.isEmpty()) {
            String earlier = state.notes.getOrDefault(LAST_DECISION, "");
            return earlier.startsWith(STALE)
                    ? new Skipped(earlier)
                    : new Unchanged("manifest unchanged (HTTP 304)");
        }
        Manifest manifest = changed.get();
        if (current.filter(s -> s.version().equals(manifest.version())).isPresent()) {
            state.notes.put(LAST_DECISION, "current");
            return new Unchanged("Above Us snapshot " + manifest.version() + " already active");
        }
        if (manifest.retrievedAt() == null
                || manifest.retrievedAt().isBefore(now.minus(maxElementAge))) {
            String why =
                    STALE
                            + ": mirror's Space-Track retrieval "
                            + (manifest.retrievedAt() == null ? "unknown" : manifest.retrievedAt())
                            + " is older than the "
                            + maxElementAge.toDays()
                            + "-day element-age limit; not downloaded";
            state.notes.put(LAST_DECISION, why);
            return new Skipped(why);
        }
        requireExpectedFile(manifest);
        progress.accept("Downloading Space-Track mirror (" + (manifest.bytes() >> 10) + " KiB)");
        byte[] csv = unpacked(archive(manifest));
        List<GpElements> objects = validated(csv, manifest, now);
        state.notes.put(LAST_DECISION, "downloaded");
        return new Download(Map.of(CSV, csv), metadata(manifest, csv, objects));
    }

    /** Empty if the manifest is the same as at the last check. */
    private Optional<Manifest> changedManifest(SnapshotStore.State state)
            throws FeedException, InterruptedException {
        String etag = state.notes.getOrDefault(ETAG, "");
        var response =
                client.get(
                        MANIFEST,
                        etag.isBlank() ? Map.of() : Map.of("If-None-Match", etag),
                        Duration.ofSeconds(30));
        int status = response.status();
        if (status == 304) return Optional.empty();
        if (BUSY.contains(status))
            throw ProviderClient.refused(
                    response,
                    "Above Us returned HTTP " + status + "; keeping the previous snapshot",
                    INTERVAL);
        if (status != 200)
            throw new FeedException(
                    "Above Us manifest returned HTTP " + status + "; not retrying", FAULT_BACKOFF);
        Manifest manifest;
        try {
            manifest = Manifest.parse(response.text());
        } catch (RuntimeException ex) {
            throw new FeedException(
                    "Above Us manifest is malformed: " + ex.getMessage(), FAULT_BACKOFF, ex);
        }
        response.header("ETag").ifPresent(v -> state.notes.put(ETAG, v));
        state.notes.put("manifestVersion", manifest.version());
        state.notes.put("manifestGeneratedAt", manifest.generatedAt());
        state.notes.put(
                "spaceTrackFetchedAt",
                manifest.retrievedAt() == null ? "" : manifest.retrievedAt().toString());
        state.notes.put("manifestObjectCount", String.valueOf(manifest.objectCount()));
        return Optional.of(manifest);
    }

    private static void requireExpectedFile(Manifest m) throws FeedException {
        if (!m.path().matches(ARCHIVE_PATH)
                || !m.sha256().matches("[0-9a-f]{64}")
                || m.bytes() <= 0
                || m.bytes() > MAX_ARCHIVE_BYTES)
            throw new FeedException("Above Us manifest names an unexpected file", FAULT_BACKOFF);
    }

    private byte[] archive(Manifest manifest) throws FeedException, InterruptedException {
        var response =
                client.get(SITE.resolve(manifest.path()), Map.of(), Duration.ofMinutes(15));
        int status = response.status();
        if (BUSY.contains(status) || status == 404)
            throw ProviderClient.refused(
                    response,
                    "Above Us file returned HTTP " + status + "; keeping the previous snapshot",
                    INTERVAL);
        if (status != 200)
            throw new FeedException("Above Us file returned HTTP " + status, FAULT_BACKOFF);
        byte[] archive = response.body();
        if (archive.length != manifest.bytes() || !Sha256.hex(archive).equals(manifest.sha256()))
            throw new FeedException(
                    "Above Us download failed its checksum (%d of %d bytes); discarded"
                            .formatted(archive.length, manifest.bytes()),
                    INTERVAL);
        return archive;
    }

    private static byte[] unpacked(byte[] archive) throws FeedException {
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(archive))) {
            return HttpTransport.readUpTo(MAX_CSV_BYTES, in);
        } catch (IOException ex) {
            throw new FeedException(
                    "Above Us archive is corrupt: " + ex.getMessage(), FAULT_BACKOFF, ex);
        }
    }

    private static List<GpElements> validated(byte[] csv, Manifest manifest, Instant now)
            throws FeedException {
        int minimum = Math.max(1, manifest.objectCount() * 9 / 10);
        var rows = OmmValidator.validate(csv, "Above Us " + CSV, minimum, now);
        if (rows.size() != manifest.objectCount())
            throw new FeedException(
                    "Above Us file has %d records but its manifest lists %d"
                            .formatted(rows.size(), manifest.objectCount()),
                    FAULT_BACKOFF);
        return GpElements.newestPerObject(rows);
    }

    private static Map<String, String> metadata(
            Manifest manifest, byte[] csv, List<GpElements> objects) {
        var metadata =
                SnapshotMetadata.of(
                        manifest.version(),
                        "Above Us redistribution of Space-Track.org basic GP (USSPACECOM), aboveus.space",
                        Sha256.hex(csv),
                        objects);
        metadata.put(SnapshotMetadata.PUBLISHED_AT, manifest.generatedAt());
        metadata.put(SnapshotMetadata.UPSTREAM_RETRIEVED_AT, manifest.retrievedAt().toString());
        metadata.put("providerSha256", manifest.sha256());
        metadata.put("format", "Above Us normalized CSV (OMM columns)");
        return metadata;
    }

    /** @param retrievedAt when the data left Space-Track; null if not given */
    record Manifest(
            String version,
            String generatedAt,
            Instant retrievedAt,
            int objectCount,
            String path,
            String sha256,
            long bytes) {

        static Manifest parse(String json) {
            Map<String, Object> root = Json.object(Json.parse(json), "manifest");
            if (!"1".equals(Json.string(root, "schemaVersion", true)))
                throw new IllegalArgumentException("unsupported schemaVersion");
            String version = Json.string(root, "version", true);
            String generatedAt = Json.string(root, "generatedAt", true);
            Instant.parse(generatedAt);
            Map<String, Object> file = archiveEntry(root);
            if (!(file.get("objectCount") instanceof Double count)
                    || !(file.get("bytes") instanceof Double bytes))
                throw new IllegalArgumentException("file entry incomplete");
            return new Manifest(
                    version,
                    generatedAt,
                    retrievedAt(root),
                    count.intValue(),
                    Json.string(file, "url", true),
                    Json.string(file, "sha256", true),
                    bytes.longValue());
        }

        private static Map<String, Object> archiveEntry(Map<String, Object> root) {
            if (!(root.get("files") instanceof List<?> files))
                throw new IllegalArgumentException("files missing");
            return files.stream()
                    .map(f -> Json.object(f, "file"))
                    .filter(f -> ARCHIVE.equals(f.get("name")))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(ARCHIVE + " is not listed"));
        }

        private static Instant retrievedAt(Map<String, Object> root) {
            if (!(root.get("sources") instanceof Map<?, ?> sources)
                    || !(sources.get("spaceTrack") instanceof Map<?, ?> spaceTrack)) return null;
            String at = Json.string(Json.object(spaceTrack, "spaceTrack"), "fetchedAt", false);
            return at == null ? null : Instant.parse(at);
        }
    }
}
