package satcol.assessment;

import satcol.OrekitSetup;
import satcol.catalog.feed.CatalogService;
import satcol.plan.Approach;
import satcol.plan.Scenario;
import satcol.util.UtcTime;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public record AssessedScenario(Scenario scenario, Map<Approach, ConjunctionEvent> eventOf) {

    /** Reads the catalog of an assessment again; empty if newer data has replaced it. */
    public static Optional<AssessedScenario> load(
            CatalogService catalogs, Assessment assessment, List<ConjunctionEvent> events)
            throws IOException {
        OrekitSetup.init();
        var stored = catalogs.stored(assessment.catalog.contentId(), assessment.windowStart);
        if (stored.isEmpty()) return Optional.empty();
        List<Approach> approaches =
                events.stream()
                        .map(
                                e ->
                                        new Approach(
                                                e.noradA(),
                                                e.noradB(),
                                                assessment.secondsUntil(e),
                                                e.missKm(),
                                                e.speedKmS()))
                        .toList();
        Map<Approach, ConjunctionEvent> eventOf = new HashMap<>();
        for (int i = 0; i < events.size(); i++) eventOf.put(approaches.get(i), events.get(i));
        var scenario =
                new Scenario(
                        stored.get().objects(),
                        stored.get().activeIds(),
                        UtcTime.orekit(assessment.windowStart),
                        assessment.window.toSeconds(),
                        approaches);
        return Optional.of(new AssessedScenario(scenario, eventOf));
    }
}
