package satcol.catalog.feed;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

public interface CatalogFeed {
    String id();

    String displayName();

    Duration checkInterval();

    /** @param state what earlier checks left behind; a feed may add to its notes */
    Outcome check(
            Optional<SnapshotStore.Snapshot> current,
            SnapshotStore.State state,
            Instant now,
            Consumer<String> progress)
            throws FeedException, InterruptedException;

    sealed interface Outcome {}

    record Unchanged(String detail) implements Outcome {}

    record Skipped(String reason) implements Outcome {}

    record Download(Map<String, byte[]> files, Map<String, String> metadata) implements Outcome {}

    /** A failed check, with how long to leave the provider alone. */
    final class FeedException extends Exception {
        private final Duration backoff;

        public FeedException(String message, Duration backoff) {
            this(message, backoff, null);
        }

        public FeedException(String message, Duration backoff, Throwable cause) {
            super(message, cause);
            this.backoff = backoff;
        }

        public Duration backoff() {
            return backoff;
        }
    }
}
