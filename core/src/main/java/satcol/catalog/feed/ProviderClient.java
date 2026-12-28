package satcol.catalog.feed;

import satcol.catalog.feed.CatalogFeed.FeedException;

import java.io.IOException;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.channels.UnresolvedAddressException;
import java.time.Duration;
import java.util.Map;

/** Requests to one provider. Nothing is ever retried; failures say how long to wait instead. */
record ProviderClient(String provider, HttpTransport http) {
    private static final Duration OFFLINE_BACKOFF = Duration.ofMinutes(10);

    HttpTransport.Response get(URI uri, Map<String, String> headers, Duration timeout)
            throws FeedException, InterruptedException {
        try {
            return http.get(uri, headers, timeout);
        } catch (IOException ex) {
            String detail = ex.getMessage() == null ? "" : ": " + ex.getMessage();
            throw new FeedException(
                    provider
                            + " could not be reached ("
                            + ex.getClass().getSimpleName()
                            + detail
                            + ")",
                    neverSent(ex) ? Duration.ZERO : OFFLINE_BACKOFF,
                    ex);
        }
    }

    /** Without a network the provider's address isn't found, and it never heard from this app. */
    private static boolean neverSent(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause())
            if (t instanceof UnresolvedAddressException || t instanceof UnknownHostException)
                return true;
        return false;
    }

    /** Waits for the longer of {@code backoff} and what the provider asks for in Retry-After. */
    static FeedException refused(HttpTransport.Response r, String message, Duration backoff) {
        Duration asked = Duration.ZERO;
        try {
            asked = Duration.ofSeconds(Long.parseLong(r.header("Retry-After").orElse("0").trim()));
        } catch (NumberFormatException | ArithmeticException ignored) {
            // A date instead of seconds: use the default.
        }
        return new FeedException(message, asked.compareTo(backoff) > 0 ? asked : backoff);
    }
}
