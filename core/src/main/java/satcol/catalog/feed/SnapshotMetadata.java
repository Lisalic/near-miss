package satcol.catalog.feed;

import satcol.catalog.GpElements;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The names of the facts stored with every snapshot. Renaming a value breaks stored snapshots. */
public final class SnapshotMetadata {
    public static final String VERSION = "version",
            SOURCE = "source",
            PUBLISHED_AT = "publishedAt",
            UPSTREAM_RETRIEVED_AT = "upstreamRetrievedAt",
            DOWNLOADED_AT = "downloadedAt",
            CONTENT_SHA256 = "contentSha256",
            OBJECT_COUNT = "objectCount";

    private SnapshotMetadata() {}

    public static Map<String, String> of(
            String version, String source, String contentSha256, List<GpElements> objects) {
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put(VERSION, version);
        facts.put(SOURCE, source);
        facts.put(CONTENT_SHA256, contentSha256);
        facts.put(OBJECT_COUNT, String.valueOf(objects.size()));
        List<Instant> epochs = objects.stream().map(GpElements::epochInstant).sorted().toList();
        if (!epochs.isEmpty()) {
            facts.put("epochMin", epochs.getFirst().toString());
            facts.put("epochMedian", epochs.get(epochs.size() / 2).toString());
            facts.put("epochMax", epochs.getLast().toString());
        }
        return facts;
    }
}
