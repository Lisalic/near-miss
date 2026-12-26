package satcol.catalog.feed;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.zip.GZIPInputStream;

/** HTTP GET, replaceable in tests. */
public interface HttpTransport {
    record Response(int status, Map<String, List<String>> headers, byte[] body) {
        public Optional<String> header(String name) {
            return headers.entrySet().stream()
                    .filter(h -> name.equalsIgnoreCase(h.getKey()) && !h.getValue().isEmpty())
                    .map(h -> h.getValue().getFirst())
                    .findFirst();
        }

        public String text() {
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    Response get(URI uri, Map<String, String> headers, Duration timeout)
            throws IOException, InterruptedException;

    static byte[] readUpTo(long maxBytes, InputStream in) throws IOException {
        byte[] content = in.readNBytes((int) Math.min(Integer.MAX_VALUE - 8, maxBytes + 1));
        if (content.length > maxBytes)
            throw new IOException("response larger than " + maxBytes + " bytes; refusing it");
        return content;
    }

    /** The real network. Refuses redirects, incomplete responses and very large ones. */
    final class Jdk implements HttpTransport {
        private static final String USER_AGENT =
                "NearMiss-satcol/1.0 (research desktop; no account)";

        private final HttpClient client =
                HttpClient.newBuilder()
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .connectTimeout(Duration.ofSeconds(20))
                        .build();
        private final long maxBytes;

        public Jdk(long maxBytes) {
            this.maxBytes = maxBytes;
        }

        @Override
        public Response get(URI uri, Map<String, String> headers, Duration timeout)
                throws IOException, InterruptedException {
            HttpRequest.Builder request =
                    HttpRequest.newBuilder(uri)
                            .timeout(timeout)
                            .header("User-Agent", USER_AGENT)
                            .header("Accept-Encoding", "gzip");
            headers.forEach(request::header);
            HttpResponse<InputStream> r =
                    client.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
            byte[] body;
            try (InputStream in = r.body()) {
                body = readUpTo(maxBytes, in);
            }
            long declared = r.headers().firstValueAsLong("Content-Length").orElse(body.length);
            if (declared != body.length)
                throw new IOException(
                        "incomplete response from %s: %d of %d bytes"
                                .formatted(uri.getHost(), body.length, declared));
            return new Response(r.statusCode(), r.headers().map(), decoded(r, body));
        }

        private byte[] decoded(HttpResponse<?> r, byte[] body) throws IOException {
            String encoding = r.headers().firstValue("Content-Encoding").orElse("");
            if (!encoding.toLowerCase(Locale.ROOT).contains("gzip")) return body;
            try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(body))) {
                return readUpTo(maxBytes, in);
            }
        }
    }
}
