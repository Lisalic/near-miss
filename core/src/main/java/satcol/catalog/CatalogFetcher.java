package satcol.catalog;

import satcol.util.AtomicFiles;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;

/** Downloads for the command line, kept as plain files. The app uses {@code catalog.feed}. */
public final class CatalogFetcher {
    private static final List<String> CELESTRAK_GROUPS =
            List.of("active", "cosmos-2251-debris", "fengyun-1c-debris", "iridium-33-debris");
    private static final Duration MIN_REFRESH = Duration.ofHours(2);
    private static final String USER_AGENT = "satcol-conjunction-screening/0.1";
    private static final String SPACE_TRACK = "https://www.space-track.org";
    private static final String SPACE_TRACK_QUERY =
            "/basicspacedata/query/class/gp/decay_date/null-val/epoch/%3Enow-30"
                    + "/orderby/norad_cat_id/format/csv";

    private final Path folder;
    private final HttpClient http =
            HttpClient.newBuilder()
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .connectTimeout(Duration.ofSeconds(30))
                    .cookieHandler(new CookieManager())
                    .build();

    public CatalogFetcher(Path folder) {
        this.folder = folder;
    }

    public List<GpElements> celestrak() throws IOException, InterruptedException {
        List<GpElements> all = new ArrayList<>();
        for (String group : CELESTRAK_GROUPS)
            all.addAll(
                    OmmCsv.read(
                            cached(
                                    "https://celestrak.org/NORAD/elements/gp.php?GROUP="
                                            + group
                                            + "&FORMAT=CSV",
                                    "celestrak-" + group + ".csv",
                                    MIN_REFRESH)));
        return GpElements.newestPerObject(all);
    }

    /** Needs SPACETRACK_USER and SPACETRACK_PASSWORD unless a recent file is there. */
    public List<GpElements> spaceTrack() throws IOException, InterruptedException {
        String name = "spacetrack-gp.csv";
        if (!isFresh(folder.resolve(name), MIN_REFRESH)) logInToSpaceTrack();
        return GpElements.newestPerObject(
                OmmCsv.read(cached(SPACE_TRACK + SPACE_TRACK_QUERY, name, MIN_REFRESH)));
    }

    /** The stored file if it is younger than {@code maxAge}, otherwise a new download. */
    public Path cached(String url, String name, Duration maxAge)
            throws IOException, InterruptedException {
        Path file = folder.resolve(name);
        if (!isFresh(file, maxAge)) download(URI.create(url), file);
        return file;
    }

    private static boolean isFresh(Path file, Duration maxAge) throws IOException {
        return Files.exists(file)
                && Files.getLastModifiedTime(file)
                        .toInstant()
                        .isAfter(Instant.now().minus(maxAge));
    }

    private void logInToSpaceTrack() throws IOException, InterruptedException {
        String user = System.getenv("SPACETRACK_USER");
        String password = System.getenv("SPACETRACK_PASSWORD");
        if (user == null || password == null)
            throw new IOException(
                    "set SPACETRACK_USER and SPACETRACK_PASSWORD (free account at space-track.org)");
        String form = "identity=" + encoded(user) + "&password=" + encoded(password);
        HttpResponse<String> login =
                http.send(
                        HttpRequest.newBuilder(URI.create(SPACE_TRACK + "/ajaxauth/login"))
                                .header("User-Agent", USER_AGENT)
                                .header("Content-Type", "application/x-www-form-urlencoded")
                                .POST(HttpRequest.BodyPublishers.ofString(form))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        if (login.statusCode() != 200 || login.body().contains("Failed"))
            throw new IOException("Space-Track login failed: HTTP " + login.statusCode());
    }

    private static String encoded(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private void download(URI url, Path file) throws IOException, InterruptedException {
        HttpResponse<byte[]> response =
                http.send(
                        HttpRequest.newBuilder(url)
                                .header("User-Agent", USER_AGENT)
                                .header("Accept-Encoding", "gzip")
                                .timeout(Duration.ofMinutes(5))
                                .build(),
                        HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200)
            throw new IOException(
                    "HTTP %d from %s - stopping, not retrying"
                            .formatted(response.statusCode(), url));
        String text = new String(decoded(response), StandardCharsets.UTF_8);
        if (!text.contains("NORAD_CAT_ID"))
            throw new IOException(
                    "unexpected response from "
                            + url
                            + ": "
                            + text.substring(0, Math.min(200, text.length())));
        AtomicFiles.replace(file, text.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] decoded(HttpResponse<byte[]> response) throws IOException {
        String encoding = response.headers().firstValue("Content-Encoding").orElse("");
        if (!encoding.equalsIgnoreCase("gzip")) return response.body();
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(response.body()))) {
            return in.readAllBytes();
        }
    }
}
