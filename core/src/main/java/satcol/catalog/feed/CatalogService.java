package satcol.catalog.feed;

import satcol.catalog.GpElements;
import satcol.catalog.feed.SnapshotStore.Snapshot;
import satcol.util.Sha256;
import satcol.util.UtcTime;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** The catalog to screen: a primary feed, filled up with recent objects from a supplement. */
public final class CatalogService {
    /** Elements from the supplement that are older than this aren't used. */
    public static final Duration SUPPLEMENT_MAX_AGE = Duration.ofDays(3);

    /** Element ages in days, by the label under which they are counted and stored. */
    private enum AgeBand {
        DAY("≤1 d", 1),
        THREE_DAYS("1–3 d", 3),
        WEEK("3–7 d", 7),
        OLDER(">7 d", Double.POSITIVE_INFINITY);

        final String label;
        final double maxDays;

        AgeBand(String label, double maxDays) {
            this.label = label;
            this.maxDays = maxDays;
        }
    }

    public static final List<String> AGE_BANDS =
            Arrays.stream(AgeBand.values()).map(b -> b.label).toList();

    public record Source(
            String feedId,
            String name,
            String version,
            Instant publishedAt,
            Instant upstreamRetrievedAt,
            Instant downloadedAt,
            Instant lastCheckAt,
            String sha256,
            int objectCount,
            int used,
            String status,
            String message,
            Instant retryAt) {}

    /** A catalog that stays the same for a whole run. */
    public record PinnedCatalog(
            List<GpElements> objects,
            String contentId,
            Instant pinnedAt,
            List<Source> sources,
            Set<Integer> supplementIds,
            int supplementExcludedByAge,
            Map<String, Integer> epochAgeBands,
            double medianEpochAgeDays,
            Set<Integer> activeIds) {
        public PinnedCatalog {
            objects = List.copyOf(objects);
            sources = List.copyOf(sources);
            supplementIds = Set.copyOf(supplementIds);
            epochAgeBands = Map.copyOf(epochAgeBands);
            activeIds = Set.copyOf(activeIds);
        }
    }

    public static final class NoCatalogException extends Exception {
        private final Instant retryAt;

        public NoCatalogException(String message, Instant retryAt) {
            super(message);
            this.retryAt = retryAt;
        }

        /** When the provider may be contacted again; null if unknown. */
        public Instant retryAt() {
            return retryAt;
        }
    }

    private record StoredFeed(CatalogFeed feed, SnapshotStore store) {
        static StoredFeed in(Path root, CatalogFeed feed) {
            return new StoredFeed(feed, new SnapshotStore(root.resolve(feed.id())));
        }

        FeedUpdater.Refresh refresh(Instant now, Consumer<String> progress)
                throws InterruptedException {
            return FeedUpdater.refresh(feed, store, now, progress);
        }

        FeedUpdater.Refresh stored() {
            return new FeedUpdater.Refresh(
                    store.active(), FeedUpdater.Status.REUSED, "", store.state());
        }

        Source source(FeedUpdater.Refresh r, int used) {
            Optional<Snapshot> s = r.snapshot();
            return new Source(
                    feed.id(),
                    feed.displayName(),
                    s.map(Snapshot::version).orElse(null),
                    s.flatMap(x -> x.instant(SnapshotMetadata.PUBLISHED_AT)).orElse(null),
                    s.flatMap(x -> x.instant(SnapshotMetadata.UPSTREAM_RETRIEVED_AT)).orElse(null),
                    s.flatMap(x -> x.instant(SnapshotMetadata.DOWNLOADED_AT)).orElse(null),
                    r.state().lastCheckAt,
                    s.map(x -> x.get(SnapshotMetadata.CONTENT_SHA256)).orElse(null),
                    s.map(x -> Integer.parseInt(x.get(SnapshotMetadata.OBJECT_COUNT))).orElse(0),
                    used,
                    r.status().name(),
                    r.message(),
                    r.state().notBefore);
        }
    }

    private final StoredFeed primary;

    /** Null if there is none. */
    private final StoredFeed supplement;

    public CatalogService(Path root, HttpTransport http) {
        this(new CelestrakFeed(http), new AboveUsFeed(http, SUPPLEMENT_MAX_AGE), root);
    }

    /** @param supplement may be null */
    public CatalogService(CatalogFeed primary, CatalogFeed supplement, Path root) {
        this.primary = StoredFeed.in(root, primary);
        this.supplement = supplement == null ? null : StoredFeed.in(root, supplement);
    }

    /** The newest catalog, contacting the providers only when a check is due. */
    public PinnedCatalog acquire(Instant now, Instant windowStart, Consumer<String> progress)
            throws NoCatalogException, InterruptedException, IOException {
        var main = primary.refresh(now, progress);
        if (main.snapshot().isEmpty())
            throw new NoCatalogException(
                    "No orbital catalog is available yet: " + main.message(),
                    main.state().notBefore);
        var extra = supplement == null ? null : supplement.refresh(now, progress);
        progress.accept("Reading catalog");
        return assemble(main, extra, now, windowStart);
    }

    /** The orbit data behind earlier results; empty if other data has replaced it. */
    public Optional<PinnedCatalog> stored(String contentId, Instant windowStart)
            throws IOException {
        var main = primary.stored();
        if (main.snapshot().isEmpty()) return Optional.empty();
        var extra = supplement == null ? null : supplement.stored();
        return Optional.of(assemble(main, extra, Instant.now(), windowStart))
                .filter(c -> c.contentId().equals(contentId));
    }

    private PinnedCatalog assemble(
            FeedUpdater.Refresh main, FeedUpdater.Refresh extra, Instant now, Instant windowStart)
            throws IOException {
        Snapshot base = main.snapshot().orElseThrow();
        List<GpElements> objects = new ArrayList<>(base.elements());
        int fromPrimary = objects.size();
        Set<Integer> added = new HashSet<>();
        int tooOld = 0;
        String supplementContent = "none";
        if (extra != null && extra.snapshot().isPresent()) {
            Snapshot more = extra.snapshot().get();
            supplementContent = more.get(SnapshotMetadata.CONTENT_SHA256);
            Set<Integer> known = ids(objects);
            Instant oldest = windowStart.minus(SUPPLEMENT_MAX_AGE);
            for (GpElements e : more.elements()) {
                if (known.contains(e.noradId())) continue;
                if (e.epochInstant().isBefore(oldest)) tooOld++;
                else {
                    objects.add(e);
                    added.add(e.noradId());
                }
            }
        }
        objects.sort(Comparator.comparingInt(GpElements::noradId));

        List<Source> sources = new ArrayList<>();
        sources.add(primary.source(main, fromPrimary));
        if (extra != null) sources.add(supplement.source(extra, added.size()));
        double[] ages = sortedAgesInDays(objects, windowStart);
        return new PinnedCatalog(
                objects,
                contentId(base, supplementContent, objects.size()),
                now,
                sources,
                added,
                tooOld,
                countByBand(ages),
                ages.length == 0 ? Double.NaN : ages[ages.length / 2],
                CelestrakFeed.activeIds(base));
    }

    /** Stored assessments refer to this; the text must not change. */
    private static String contentId(Snapshot base, String supplementContent, int objects) {
        return Sha256.hex(
                "primary="
                        + base.get(SnapshotMetadata.CONTENT_SHA256)
                        + ";supplement="
                        + supplementContent
                        + ";maxAgeDays="
                        + SUPPLEMENT_MAX_AGE.toDays()
                        + ";objects="
                        + objects);
    }

    private static double[] sortedAgesInDays(List<GpElements> objects, Instant windowStart) {
        return objects.stream()
                .mapToDouble(
                        e ->
                                Duration.between(e.epochInstant(), windowStart).toSeconds()
                                        / UtcTime.DAY_SEC)
                .sorted()
                .toArray();
    }

    private static Map<String, Integer> countByBand(double[] ages) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String label : AGE_BANDS) counts.put(label, 0);
        for (double age : ages)
            for (AgeBand band : AgeBand.values())
                if (age <= band.maxDays) {
                    counts.merge(band.label, 1, Integer::sum);
                    break;
                }
        return counts;
    }

    private static Set<Integer> ids(Collection<GpElements> objects) {
        return objects.stream().map(GpElements::noradId).collect(Collectors.toSet());
    }
}
