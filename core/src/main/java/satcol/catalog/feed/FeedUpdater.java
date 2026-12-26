package satcol.catalog.feed;

import satcol.catalog.feed.CatalogFeed.Download;
import satcol.catalog.feed.CatalogFeed.FeedException;
import satcol.catalog.feed.CatalogFeed.Outcome;
import satcol.catalog.feed.CatalogFeed.Skipped;
import satcol.catalog.feed.CatalogFeed.Unchanged;
import satcol.catalog.feed.SnapshotStore.Snapshot;
import satcol.catalog.feed.SnapshotStore.State;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/** Checks a feed when that is due and keeps the last good snapshot if anything goes wrong. */
final class FeedUpdater {
    private static final Duration ERROR_BACKOFF = Duration.ofMinutes(10);

    private FeedUpdater() {}

    enum Status {
        REUSED,
        UNCHANGED,
        UPDATED,
        SKIPPED,
        FAILED
    }

    /** @param snapshot the one to use now, new or not; empty if there has never been one */
    record Refresh(Optional<Snapshot> snapshot, Status status, String message, State state) {}

    static Refresh refresh(
            CatalogFeed feed, SnapshotStore store, Instant now, Consumer<String> progress)
            throws InterruptedException {
        Optional<Snapshot> current = store.active();
        State state = store.state();
        if (current.isPresent() && checkedRecently(feed, state, now))
            return new Refresh(current, Status.REUSED, "checked " + state.lastCheckAt, state);
        if (state.notBefore != null && now.isBefore(state.notBefore)) {
            String why = state.lastError.isBlank() ? "" : " (" + state.lastError + ")";
            return new Refresh(
                    current,
                    current.isPresent() ? Status.REUSED : Status.FAILED,
                    "waiting until "
                            + state.notBefore
                            + " before contacting "
                            + feed.displayName()
                            + why,
                    state);
        }
        try {
            Outcome outcome = feed.check(current, state, now, progress);
            state.lastError = "";
            state.notBefore = null;
            state.lastCheckAt = now;
            Refresh result =
                    switch (outcome) {
                        case Unchanged u ->
                                new Refresh(current, Status.UNCHANGED, u.detail(), state);
                        case Skipped s -> new Refresh(current, Status.SKIPPED, s.reason(), state);
                        case Download d -> {
                            Snapshot s = activate(feed, store, d, now);
                            yield new Refresh(
                                    Optional.of(s),
                                    Status.UPDATED,
                                    "new snapshot " + s.version(),
                                    state);
                        }
                    };
            state.lastOutcome =
                    result.status().name().toLowerCase(Locale.ROOT)
                            + (outcome instanceof Skipped s ? ": " + s.reason() : "");
            store.saveState(state);
            return result;
        } catch (FeedException ex) {
            return failed(current, store, state, ex.getMessage(), now.plus(ex.backoff()));
        } catch (IOException ex) {
            String why = "could not store snapshot: " + ex.getMessage();
            return failed(current, store, state, why, now.plus(ERROR_BACKOFF));
        } catch (RuntimeException ex) {
            String why = "check failed: " + ex.getMessage();
            return failed(current, store, state, why, now.plus(ERROR_BACKOFF));
        }
    }

    /** A last check in the future means that the clock was changed; it doesn't count. */
    private static boolean checkedRecently(CatalogFeed feed, State state, Instant now) {
        return state.lastCheckAt != null
                && state.lastCheckAt.isBefore(now.plusSeconds(1))
                && now.isBefore(state.lastCheckAt.plus(feed.checkInterval()));
    }

    private static Snapshot activate(
            CatalogFeed feed, SnapshotStore store, Download download, Instant now)
            throws IOException {
        Map<String, String> metadata = new LinkedHashMap<>(download.metadata());
        metadata.put("feed", feed.id());
        metadata.put(SnapshotMetadata.DOWNLOADED_AT, now.toString());
        return store.activate(download.files(), metadata, now);
    }

    private static Refresh failed(
            Optional<Snapshot> current,
            SnapshotStore store,
            State state,
            String why,
            Instant notBefore) {
        state.lastError = why;
        state.lastOutcome = "failed";
        state.notBefore = notBefore;
        try {
            store.saveState(state);
        } catch (IOException ignored) {
            // The failure itself is reported; at worst the provider is asked again too soon.
        }
        return new Refresh(current, Status.FAILED, why, state);
    }
}
