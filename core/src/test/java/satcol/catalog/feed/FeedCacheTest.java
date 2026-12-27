package satcol.catalog.feed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import satcol.util.Sha256;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.channels.UnresolvedAddressException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

class FeedCacheTest {
    @TempDir Path temp;

    static final Instant T0 = Instant.parse("2026-12-16T10:00:00Z");

    static final class FakeHttp implements HttpTransport {
        final Map<String, Deque<Object>> script = new HashMap<>();
        final List<String> calls = new ArrayList<>();
        final List<Map<String, String>> sentHeaders = new ArrayList<>();

        FakeHttp on(String urlPart, Object... responses) {
            Deque<Object> q = script.computeIfAbsent(urlPart, k -> new ArrayDeque<>());
            for (Object r : responses) q.add(r);
            return this;
        }

        @Override
        public Response get(URI uri, Map<String, String> headers, Duration timeout)
                throws IOException {
            calls.add(uri.toString());
            sentHeaders.add(headers);
            String best = null;
            for (String k : script.keySet())
                if (uri.toString().contains(k) && (best == null || k.length() > best.length()))
                    best = k;
            if (best == null) throw new IOException("no route to " + uri);
            Deque<Object> q = script.get(best);
            Object r = q.size() > 1 ? q.poll() : q.peek();
            if (r instanceof IOException ex) throw ex;
            return (Response) r;
        }

        long count(String part) {
            return calls.stream().filter(c -> c.contains(part)).count();
        }
    }

    static HttpTransport.Response ok(String body) {
        return new HttpTransport.Response(200, Map.of(), body.getBytes(StandardCharsets.UTF_8));
    }

    static HttpTransport.Response ok(byte[] body, String... headers) {
        Map<String, List<String>> h = new HashMap<>();
        for (int i = 0; i < headers.length; i += 2) h.put(headers[i], List.of(headers[i + 1]));
        return new HttpTransport.Response(200, h, body);
    }

    static HttpTransport.Response status(int code, String... headers) {
        Map<String, List<String>> h = new HashMap<>();
        for (int i = 0; i < headers.length; i += 2) h.put(headers[i], List.of(headers[i + 1]));
        return new HttpTransport.Response(code, h, new byte[0]);
    }

    static String index(String stamp) {
        return "<html><body>Current Data Current as of " + stamp + " UTC (Day 350)</body></html>";
    }

    static final String HEADER =
            "OBJECT_NAME,OBJECT_ID,EPOCH,MEAN_MOTION,ECCENTRICITY,INCLINATION,RA_OF_ASC_NODE,ARG_OF_PERICENTER,MEAN_ANOMALY,EPHEMERIS_TYPE,CLASSIFICATION_TYPE,NORAD_CAT_ID,ELEMENT_SET_NO,REV_AT_EPOCH,BSTAR,MEAN_MOTION_DOT,MEAN_MOTION_DDOT\n";

    static String csv(int firstId, int count, String epoch) {
        StringBuilder b = new StringBuilder(HEADER);
        for (int i = 0; i < count; i++) {
            int id = firstId + i;
            b.append(
                    String.format(
                            Locale.ROOT,
                            "OBJ-%d,2020-001A,%s,15.1%04d,.0001,53.0,%d.0,90.0,%d.0,0,U,%d,999,100,.0001,0,0%n",
                            id,
                            epoch,
                            i,
                            i % 360,
                            (i * 7) % 360,
                            id));
        }
        return b.toString();
    }

    static FakeHttp celestrak(FakeHttp http, String stamp, String epoch) {
        http.on("NORAD/elements/", ok(index(stamp)));
        int base = 1000;
        for (String q : CelestrakFeed.QUERIES) {
            http.on("gp.php?" + q, ok(csv(base, 3, epoch)));
            base += 100;
        }
        return http;
    }

    /** Where the service keeps the primary feed. */
    SnapshotStore store() {
        return new SnapshotStore(temp.resolve(CelestrakFeed.ID));
    }

    CatalogService service(FakeHttp http) {
        return new CatalogService(
                new CelestrakFeed(http, 3),
                new AboveUsFeed(http, CatalogService.SUPPLEMENT_MAX_AGE),
                temp);
    }

    @Test
    void freshDownloadIsValidatedPersistedWithProvenanceAndPinned() throws Exception {
        FakeHttp http =
                celestrak(new FakeHttp(), "2026 Dec 16 08:13:17", "2026-12-16T06:00:00.000000");
        http.on("manifest.json", status(503, "Retry-After", "120"));
        var pinned = service(http).acquire(T0, T0, s -> {});
        assertEquals(3 * CelestrakFeed.QUERIES.size(), pinned.objects().size());
        var src = pinned.sources().getFirst();
        assertEquals("UPDATED", src.status());
        assertEquals(Instant.parse("2026-12-16T08:13:17Z"), src.publishedAt());
        assertEquals(T0, src.downloadedAt());
        assertEquals(T0, src.lastCheckAt());
        assertEquals("celestrak-2026-12-16T08:13:17Z", src.version());
        assertEquals(64, src.sha256().length());
        var snap = new SnapshotStore(temp.resolve(CelestrakFeed.ID)).active().orElseThrow();
        assertEquals("1", snap.get("schema"));
        assertEquals("24", snap.get("objectCount"));
        assertEquals("2026-12-16T06:00:00Z", snap.get("epochMedian"));
        assertThrows(
                UnsupportedOperationException.class,
                () -> pinned.objects().add(pinned.objects().getFirst()));

        assertEquals("FAILED", pinned.sources().get(1).status());
        assertEquals(
                T0.plusSeconds(3600),
                new SnapshotStore(temp.resolve(AboveUsFeed.ID)).state().notBefore);
    }

    @Test
    void recentlyCheckedSnapshotIsReusedWithoutContactingTheProvider() throws Exception {
        FakeHttp http =
                celestrak(new FakeHttp(), "2026 Dec 16 08:13:17", "2026-12-16T06:00:00.000000");
        http.on("manifest.json", status(503));
        CatalogService s = service(http);
        var first = s.acquire(T0, T0, x -> {});
        long celestrakCalls = http.count("celestrak.org"),
                manifestCalls = http.count("manifest.json");
        var inBackoff =
                s.acquire(
                        T0.plus(Duration.ofMinutes(59)), T0.plus(Duration.ofMinutes(59)), x -> {});
        assertEquals(
                manifestCalls,
                http.count("manifest.json"),
                "the supplement's 503 backoff is honoured");
        var second =
                s.acquire(
                        T0.plus(Duration.ofMinutes(119)),
                        T0.plus(Duration.ofMinutes(119)),
                        x -> {});
        assertEquals(
                celestrakCalls,
                http.count("celestrak.org"),
                "no CelesTrak request inside its two-hour interval");
        assertEquals(
                manifestCalls + 1,
                http.count("manifest.json"),
                "the small manifest may be checked again after an hour");
        assertEquals("REUSED", inBackoff.sources().getFirst().status());
        assertEquals("REUSED", second.sources().getFirst().status());
        assertEquals(
                first.contentId(),
                second.contentId(),
                "same orbital inputs, same content identity");
    }

    @Test
    void unchangedProviderVersionSkipsTheFullDownload() throws Exception {
        FakeHttp http =
                celestrak(new FakeHttp(), "2026 Dec 16 08:13:17", "2026-12-16T06:00:00.000000");
        http.on("manifest.json", status(503));
        CatalogService s = service(http);
        s.acquire(T0, T0, x -> {});
        long groupCalls = http.count("gp.php");
        Instant later = T0.plus(Duration.ofHours(3));
        var again = s.acquire(later, later, x -> {});
        assertEquals("UNCHANGED", again.sources().getFirst().status());
        assertEquals(
                groupCalls,
                http.count("gp.php"),
                "unchanged index stamp must not trigger group downloads");
        assertEquals(later, again.sources().getFirst().lastCheckAt());
        assertEquals(T0, again.sources().getFirst().downloadedAt(), "a check is not a download");
    }

    @Test
    void changedVersionDownloadsAndAtomicallyReplacesTheSnapshot() throws Exception {
        FakeHttp http =
                celestrak(new FakeHttp(), "2026 Dec 16 08:13:17", "2026-12-16T06:00:00.000000");
        http.on("manifest.json", status(503));
        CatalogService s = service(http);
        var before = s.acquire(T0, T0, x -> {});
        FakeHttp next =
                celestrak(new FakeHttp(), "2026 Dec 16 10:13:17", "2026-12-16T09:00:00.000000");
        next.on("manifest.json", status(503));
        CatalogService s2 = service(next);
        Instant later = T0.plus(Duration.ofHours(3));
        var after = s2.acquire(later, later, x -> {});
        assertEquals("UPDATED", after.sources().getFirst().status());
        assertNotEquals(before.contentId(), after.contentId());
        assertEquals(
                "2026-12-16T09:00:00Z",
                store().active().orElseThrow().get("epochMedian"));
        try (var dirs = Files.list(temp.resolve(CelestrakFeed.ID))) {
            assertEquals(
                    2,
                    dirs.filter(d -> d.getFileName().toString().startsWith("snap-")).count(),
                    "previous snapshot retained");
        }
    }

    @Test
    void corruptOrInterruptedDownloadsNeverReplaceTheLastValidSnapshot() throws Exception {
        FakeHttp http =
                celestrak(new FakeHttp(), "2026 Dec 16 08:13:17", "2026-12-16T06:00:00.000000");
        http.on("manifest.json", status(503));
        CatalogService s = service(http);
        var good = s.acquire(T0, T0, x -> {});
        String truncated = csv(5000, 3, "2026-12-16T09:00:00.000000");
        truncated = truncated.substring(0, truncated.length() - 40);
        Map<String, Object> bad =
                Map.of(
                        "html error page", ok("<html>Service temporarily unavailable</html>"),
                        "truncated CSV", ok(truncated),
                        "network drop", new IOException("connection reset"),
                        "HTTP 403", status(403));
        int round = 0;
        for (var e : bad.entrySet()) {
            round++;
            Instant when = T0.plus(Duration.ofHours(3L * round + 20));
            FakeHttp broken =
                    celestrak(
                            new FakeHttp(),
                            "2026 Dec 17 0" + round + ":00:00",
                            "2026-12-16T09:00:00.000000");
            broken.script.put(
                    "gp.php?GROUP=fengyun-1c-debris", new ArrayDeque<>(List.of(e.getValue())));
            broken.on("manifest.json", status(503));
            CatalogService b = service(broken);
            var pinned = b.acquire(when, when, x -> {});
            assertEquals("FAILED", pinned.sources().getFirst().status(), e.getKey());
            assertEquals(
                    good.contentId(),
                    pinned.contentId(),
                    e.getKey() + " must keep the previous snapshot");
            assertTrue(
                    store().state().notBefore.isAfter(when),
                    e.getKey() + " must back off");
            int calls = broken.calls.size();
            b.acquire(when.plusSeconds(60), when.plusSeconds(60), x -> {});
            assertEquals(calls, broken.calls.size(), e.getKey() + ": no immediate retry loop");
            assertFalse(
                    Files.list(temp.resolve(CelestrakFeed.ID))
                            .anyMatch(p -> p.getFileName().toString().startsWith(".incoming")));
        }
    }

    @Test
    void activeListThatCollapsesIsRejected() throws Exception {
        FakeHttp http =
                celestrak(new FakeHttp(), "2026 Dec 16 08:13:17", "2026-12-16T06:00:00.000000");
        http.script.put(
                "gp.php?GROUP=active",
                new ArrayDeque<>(List.of(ok(csv(1000, 40, "2026-12-16T06:00:00.000000")))));
        http.on("manifest.json", status(503));
        service(http).acquire(T0, T0, x -> {});
        FakeHttp shrunk =
                celestrak(new FakeHttp(), "2026 Dec 16 12:13:17", "2026-12-16T06:00:00.000000");
        shrunk.on("manifest.json", status(503));
        Instant later = T0.plus(Duration.ofHours(3));
        var pinned = service(shrunk).acquire(later, later, x -> {});
        assertEquals("FAILED", pinned.sources().getFirst().status());
        assertTrue(pinned.sources().getFirst().message().contains("shrank"));
        assertEquals(40 + 3 * (CelestrakFeed.QUERIES.size() - 1), pinned.objects().size());
    }

    @Test
    void corruptedCacheOnDiskFallsBackToThePreviousValidSnapshot() throws Exception {
        FakeHttp http =
                celestrak(new FakeHttp(), "2026 Dec 16 08:13:17", "2026-12-16T06:00:00.000000");
        http.on("manifest.json", status(503));
        service(http).acquire(T0, T0, x -> {});
        FakeHttp next =
                celestrak(new FakeHttp(), "2026 Dec 16 10:13:17", "2026-12-16T09:00:00.000000");
        next.on("manifest.json", status(503));
        Instant later = T0.plus(Duration.ofHours(3));
        service(next).acquire(later, later, x -> {});
        SnapshotStore store = store();
        var current = store.active().orElseThrow();
        Files.writeString(current.file("group-active.csv"), "damaged");
        var fallback = store.active().orElseThrow();
        assertNotEquals(current.folder(), fallback.folder());
        assertEquals("2026-12-16T06:00:00Z", fallback.get("epochMedian"));
        Files.writeString(fallback.file("group-active.csv"), "damaged too");
        assertTrue(store.active().isEmpty(), "no unverifiable snapshot is ever used");
    }

    @Test
    void noSnapshotAndNoNetworkIsReportedWithoutRetrying() throws Exception {
        FakeHttp http =
                new FakeHttp()
                        .on("celestrak.org", new IOException("offline"))
                        .on("manifest.json", new IOException("offline"));
        CatalogService s = service(http);
        var ex =
                assertThrows(
                        CatalogService.NoCatalogException.class, () -> s.acquire(T0, T0, x -> {}));
        assertTrue(ex.getMessage().contains("could not be reached"));
        int calls = http.calls.size();
        assertThrows(
                CatalogService.NoCatalogException.class,
                () -> s.acquire(T0.plusSeconds(30), T0.plusSeconds(30), x -> {}));
        assertEquals(calls, http.calls.size());
    }

    @Test
    void withoutANetworkTheNextTryCanFollowAtOnce() throws Exception {
        IOException noAddress = new ConnectException();
        noAddress.initCause(new UnresolvedAddressException());
        FakeHttp http = new FakeHttp().on("celestrak.org", noAddress);
        CatalogService s = service(http);
        var ex =
                assertThrows(
                        CatalogService.NoCatalogException.class, () -> s.acquire(T0, T0, x -> {}));
        assertTrue(ex.getMessage().contains("could not be reached"));
        assertEquals(T0, ex.retryAt());
        int calls = http.calls.size();
        assertThrows(
                CatalogService.NoCatalogException.class,
                () -> s.acquire(T0.plusSeconds(1), T0.plusSeconds(1), x -> {}));
        assertTrue(http.calls.size() > calls);
    }

    static byte[] gzip(String s) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream g = new GZIPOutputStream(out)) {
            g.write(s.getBytes(StandardCharsets.UTF_8));
        }
        return out.toByteArray();
    }

    static String manifest(String version, String fetchedAt, byte[] gz, int count) {
        return "{\"schemaVersion\":\"1\",\"version\":\""
                + version
                + "\",\"generatedAt\":\""
                + fetchedAt
                + "\",\"objectCount\":"
                + count
                + ",\"sources\":{\"spaceTrack\":{\"fetchedAt\":\""
                + fetchedAt
                + "\",\"objectCount\":"
                + count
                + "}},"
                + "\"files\":[{\"name\":\"spacetrack.json.gz\",\"url\":\"/x\",\"bytes\":1,\"sha256\":\"0\",\"objectCount\":1},"
                + "{\"name\":\"spacetrack.csv.gz\",\"objectCount\":"
                + count
                + ",\"url\":\"/api/v1/catalog/snapshots/"
                + version
                + "/spacetrack.csv.gz\",\"bytes\":"
                + gz.length
                + ",\"sha256\":\""
                + Sha256.hex(gz)
                + "\"}]}";
    }

    static final String V1 = "a3e7da47-72d4-4a74-8449-bd50e51d9543";
    static final String V2 = "b3e7da47-72d4-4a74-8449-bd50e51d9544";

    @Test
    void staleMirrorIsNotDownloadedAndAddsNothing() throws Exception {
        FakeHttp http =
                celestrak(new FakeHttp(), "2026 Dec 16 08:13:17", "2026-12-16T06:00:00.000000");
        byte[] gz = gzip(csv(70000, 5, "2026-11-30T00:00:00.000000"));
        http.on(
                "manifest.json",
                ok(
                        manifest(V1, "2026-12-01T15:27:24.740Z", gz, 5)
                                .getBytes(StandardCharsets.UTF_8),
                        "ETag",
                        "\"e1\""));
        var pinned = service(http).acquire(T0, T0, x -> {});
        assertEquals(
                0,
                http.count("spacetrack.csv.gz"),
                "a mirror retrieved 15 days ago cannot contribute; no file request");
        assertEquals("SKIPPED", pinned.sources().get(1).status());
        assertTrue(pinned.sources().get(1).message().contains("2026-12-01T15:27:24.740Z"));
        assertTrue(pinned.supplementIds().isEmpty());

        http.script.put("manifest.json", new ArrayDeque<>(List.of(status(304))));
        Instant later = T0.plus(Duration.ofMinutes(61));
        var again = service(http).acquire(later, later, x -> {});
        assertEquals(
                "\"e1\"", http.sentHeaders.get(http.sentHeaders.size() - 1).get("If-None-Match"));
        assertEquals("SKIPPED", again.sources().get(1).status());
    }

    @Test
    void freshMirrorIsChecksummedMergedAndAgeGated() throws Exception {
        FakeHttp http =
                celestrak(new FakeHttp(), "2026 Dec 16 08:13:17", "2026-12-16T06:00:00.000000");
        String body =
                csv(1000, 2, "2026-12-15T00:00:00.000000")
                        + csv(70000, 4, "2026-12-15T12:00:00.000000").substring(HEADER.length())
                        + csv(80000, 3, "2026-12-01T00:00:00.000000").substring(HEADER.length());
        byte[] gz = gzip(body);
        http.on(
                "manifest.json",
                ok(manifest(V1, "2026-12-16T08:00:00Z", gz, 9).getBytes(StandardCharsets.UTF_8)));
        http.on("/snapshots/" + V1 + "/spacetrack.csv.gz", ok(gz));
        var pinned = service(http).acquire(T0, T0, x -> {});
        assertEquals("UPDATED", pinned.sources().get(1).status());
        assertEquals(4, pinned.supplementIds().size());
        assertEquals(3, pinned.supplementExcludedByAge());
        assertEquals(3 * CelestrakFeed.QUERIES.size() + 4, pinned.objects().size());
        assertEquals(
                Instant.parse("2026-12-16T08:00:00Z"),
                pinned.sources().get(1).upstreamRetrievedAt());
    }

    @Test
    void mirrorChecksumMismatchAndRateLimitsKeepThePreviousState() throws Exception {
        FakeHttp http =
                celestrak(new FakeHttp(), "2026 Dec 16 08:13:17", "2026-12-16T06:00:00.000000");
        byte[] gz = gzip(csv(70000, 4, "2026-12-15T12:00:00.000000"));
        byte[] tampered = gz.clone();
        tampered[tampered.length - 5] ^= 1;
        http.on(
                "manifest.json",
                ok(manifest(V2, "2026-12-16T08:00:00Z", gz, 4).getBytes(StandardCharsets.UTF_8)));
        http.on("spacetrack.csv.gz", ok(tampered));
        var pinned = service(http).acquire(T0, T0, x -> {});
        assertEquals("FAILED", pinned.sources().get(1).status());
        assertTrue(pinned.sources().get(1).message().contains("checksum"));
        assertTrue(pinned.supplementIds().isEmpty());
        assertTrue(new SnapshotStore(temp.resolve(AboveUsFeed.ID)).active().isEmpty());

        FakeHttp limited =
                celestrak(new FakeHttp(), "2026 Dec 16 08:13:17", "2026-12-16T06:00:00.000000");
        limited.on("manifest.json", status(429, "Retry-After", "7200"));
        Instant later = T0.plus(Duration.ofHours(2));
        service(limited).acquire(later, later, x -> {});
        assertEquals(
                later.plusSeconds(7200),
                new SnapshotStore(temp.resolve(AboveUsFeed.ID)).state().notBefore);
    }

    @Test
    void manifestParserRejectsDamage() {
        assertThrows(
                IllegalArgumentException.class,
                () -> AboveUsFeed.Manifest.parse("{\"schemaVersion\":\"1\",\"version\":\"x\""));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        AboveUsFeed.Manifest.parse(
                                "{\"schemaVersion\":\"2\",\"version\":\"x\",\"generatedAt\":\"2026-12-01T00:00:00Z\",\"files\":[]}"));
        var m =
                AboveUsFeed.Manifest.parse(
                        manifest(V1, "2026-12-01T15:27:24.740Z", new byte[] {1, 2, 3}, 7));
        assertEquals(7, m.objectCount());
        assertEquals(3, m.bytes());
    }

    @Test
    void celestrakIndexStampIsParsed() {
        assertEquals(
                Instant.parse("2026-12-16T08:13:17Z"),
                CelestrakFeed.currentAsOf(index("2026 Dec 16 08:13:17")).orElseThrow());
        assertTrue(CelestrakFeed.currentAsOf("<html>no stamp</html>").isEmpty());
    }
}
