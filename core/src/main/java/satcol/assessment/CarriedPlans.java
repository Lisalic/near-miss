package satcol.assessment;

import satcol.assessment.PlanStore.Plan;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;

/**
 * Finds the plans of earlier results in newer ones. Plan keys contain the start of the assessment, so
 * the same close approach has another key in every run.
 *
 * @param moved the new key of every plan that still applies, by its old one
 * @param lost how many plans of the earlier results don't apply to the new ones
 */
public record CarriedPlans(Map<String, String> moved, int lost) {
    /** Times of the same approach differ by far less between runs on the same orbit data. */
    private static final Duration SAME = Duration.ofSeconds(1);

    private static final int HASH_LENGTH = 17;

    /** @param possible whether a plan can still be carried out for the approach in the new results */
    public static CarriedPlans find(
            Map<String, Plan> plans,
            Collection<ConjunctionEvent> earlier,
            Collection<ConjunctionEvent> latest,
            BiPredicate<ConjunctionEvent, Plan> possible) {
        // Keys take long to work out, and only few approaches have a plan.
        Set<String> planned = new HashSet<>();
        for (String key : plans.keySet())
            if (key.length() > HASH_LENGTH)
                planned.add(key.substring(0, key.length() - HASH_LENGTH));
        Map<String, ConjunctionEvent> old = new HashMap<>();
        for (ConjunctionEvent e : earlier)
            if (planned.contains(e.id()) && plans.containsKey(e.planKey())) old.put(e.planKey(), e);
        if (old.isEmpty()) return new CarriedPlans(Map.of(), 0);

        Set<String> pairs = new HashSet<>();
        for (ConjunctionEvent e : old.values()) pairs.add(dataAndPair(e));
        Map<String, List<ConjunctionEvent>> candidates = new HashMap<>();
        for (ConjunctionEvent e : latest)
            if (pairs.contains(dataAndPair(e)))
                candidates.computeIfAbsent(dataAndPair(e), k -> new ArrayList<>()).add(e);

        Map<String, String> moved = new HashMap<>();
        int lost = 0;
        for (var entry : old.entrySet()) {
            ConjunctionEvent was = entry.getValue();
            ConjunctionEvent now =
                    candidates.getOrDefault(dataAndPair(was), List.of()).stream()
                            .filter(e -> isSame(was, e))
                            .findFirst()
                            .orElse(null);
            if (now == null || !possible.test(now, plans.get(entry.getKey()))) lost++;
            else if (!now.planKey().equals(entry.getKey()))
                moved.put(entry.getKey(), now.planKey());
        }
        return new CarriedPlans(moved, lost);
    }

    private static boolean isSame(ConjunctionEvent a, ConjunctionEvent b) {
        return Duration.between(a.tca(), b.tca()).abs().compareTo(SAME) < 0;
    }

    /** An event's ID without the time: the orbit data and both objects. */
    private static String dataAndPair(ConjunctionEvent e) {
        return e.id().substring(0, Math.max(0, e.id().lastIndexOf('-')));
    }
}
