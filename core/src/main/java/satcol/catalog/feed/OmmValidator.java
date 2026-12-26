package satcol.catalog.feed;

import satcol.catalog.GpElements;
import satcol.catalog.OmmCsv;
import satcol.catalog.feed.CatalogFeed.FeedException;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** Decides whether a download is a plausible set of orbital elements. */
public final class OmmValidator {
    private static final Duration BACKOFF = Duration.ofHours(2);
    private static final Duration MAX_FUTURE_EPOCH = Duration.ofDays(30);
    private static final Instant FIRST_SATELLITE = Instant.parse("1957-10-04T00:00:00Z");

    private OmmValidator() {}

    public static List<GpElements> validate(byte[] csv, String label, int minObjects, Instant now)
            throws FeedException {
        String text = new String(csv, StandardCharsets.UTF_8);
        if (!text.contains("NORAD_CAT_ID")) {
            String start =
                    text.substring(0, Math.min(160, text.length())).replaceAll("\\s+", " ").trim();
            throw rejected(label + " did not return OMM CSV (" + start + ")", null);
        }
        List<GpElements> objects;
        try {
            objects = OmmCsv.parse(new StringReader(text), true);
        } catch (IOException | RuntimeException ex) {
            throw rejected(label + " is malformed: " + ex.getMessage(), ex);
        }
        if (objects.size() < minObjects)
            throw rejected(
                    "%s has only %d records (expected at least %d); keeping the previous snapshot"
                            .formatted(label, objects.size(), minObjects),
                    null);
        Instant latestEpoch = now.plus(MAX_FUTURE_EPOCH);
        for (GpElements e : objects)
            if (!isPlausible(e, latestEpoch))
                throw rejected(label + " has an implausible record for NORAD " + e.noradId(), null);
        return objects;
    }

    private static boolean isPlausible(GpElements e, Instant latestEpoch) {
        Instant epoch = e.epochInstant();
        return e.noradId() > 0
                && !epoch.isAfter(latestEpoch)
                && !epoch.isBefore(FIRST_SATELLITE)
                && e.meanMotion() > 0
                && e.eccentricity() >= 0
                && e.eccentricity() < 1;
    }

    private static FeedException rejected(String why, Throwable cause) {
        return new FeedException(why, BACKOFF, cause);
    }
}
