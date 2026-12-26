package satcol.assessment;

import satcol.assessment.ConjunctionEvent.Body;
import satcol.assessment.ConjunctionEvent.RiskAssumptions;
import satcol.plan.Approach;
import satcol.screen.Conjunction;
import satcol.screen.ObjectPair;
import satcol.util.UtcTime;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntFunction;
import java.util.stream.Collectors;

/** Approaches that a plan {@code replaced}, the {@code events} there now, and their links. */
public record PlannedChanges(
        Set<ConjunctionEvent> replaced,
        List<ConjunctionEvent> events,
        Map<ConjunctionEvent, ConjunctionEvent> now,
        Map<ConjunctionEvent, ConjunctionEvent> before) {
    public static final PlannedChanges NONE =
            new PlannedChanges(Set.of(), List.of(), Map.of(), Map.of());

    private static final String NEW_ID_PREFIX = "changed-";

    private record Match(ConjunctionEvent old, Conjunction found, double apartSec) {}

    /** Compares the {@code old} approaches of the moved satellites with those {@code found} now. */
    public static PlannedChanges of(
            Instant windowStart,
            List<ConjunctionEvent> old,
            List<Conjunction> found,
            IntFunction<String> nameOf) {
        Map<Conjunction, ConjunctionEvent> origins = match(windowStart, old, found);
        List<ConjunctionEvent> events = new ArrayList<>();
        Map<ConjunctionEvent, ConjunctionEvent> now = new HashMap<>(), before = new HashMap<>();
        for (Conjunction c : found) {
            ConjunctionEvent origin = origins.get(c);
            ConjunctionEvent event = event(windowStart, origin, c, nameOf);
            events.add(event);
            if (origin != null) {
                now.put(origin, event);
                before.put(event, origin);
            }
        }
        return new PlannedChanges(Set.copyOf(old), List.copyOf(events), now, before);
    }

    /** The nearest in time belong together, each to only one other. */
    private static Map<Conjunction, ConjunctionEvent> match(
            Instant windowStart, List<ConjunctionEvent> old, List<Conjunction> found) {
        Map<ObjectPair, List<ConjunctionEvent>> oldOf =
                old.stream()
                        .collect(
                                Collectors.groupingBy(
                                        e -> ObjectPair.of(e.noradA(), e.noradB())));
        List<Match> matches = new ArrayList<>();
        for (Conjunction c : found)
            for (ConjunctionEvent e : oldOf.getOrDefault(c.pair(), List.of())) {
                double apart =
                        Math.abs(UtcTime.secondsBetween(windowStart, e.tca()) - c.tcaSec());
                if (apart < Approach.SAME_SEC) matches.add(new Match(e, c, apart));
            }
        matches.sort(Comparator.comparingDouble(Match::apartSec));
        Map<Conjunction, ConjunctionEvent> origins = new IdentityHashMap<>();
        Set<ConjunctionEvent> taken = new HashSet<>();
        for (Match m : matches)
            if (!origins.containsKey(m.found) && taken.add(m.old)) origins.put(m.found, m.old);
        return origins;
    }

    /** @param old the event whose identity and object order it keeps; null if it is new */
    public static ConjunctionEvent event(
            Instant windowStart, ConjunctionEvent old, Conjunction c, IntFunction<String> nameOf) {
        Body a = body(c.noradA(), c.stateA(), c.elementAgeDaysA(), nameOf),
                b = body(c.noradB(), c.stateB(), c.elementAgeDaysB(), nameOf);
        Instant tca = UtcTime.plusSeconds(windowStart, c.tcaSec());
        String provenance = "Calculated again with the planned speed changes.";
        if (old == null)
            return ConjunctionEvent.assess(
                    NEW_ID_PREFIX + c.noradA() + "-" + c.noradB() + "-" + Math.round(c.tcaSec()),
                    a,
                    b,
                    tca,
                    RiskAssumptions.DEFAULT,
                    provenance);
        boolean swap = old.noradA() != c.noradA();
        return ConjunctionEvent.assess(
                old.id(),
                renamed(swap ? b : a, old.primary()),
                renamed(swap ? a : b, old.secondary()),
                tca,
                old.assumptions(),
                provenance);
    }

    public static boolean isNew(ConjunctionEvent e) {
        return e.id().startsWith(NEW_ID_PREFIX);
    }

    private static Body body(
            int noradId, double[] state, double ageDays, IntFunction<String> nameOf) {
        String name = nameOf.apply(noradId);
        return new Body(name.isEmpty() ? "OBJECT " + noradId : name, noradId, state, ageDays);
    }

    private static Body renamed(Body body, String name) {
        return new Body(name, body.noradId(), body.state(), body.elementAgeDays());
    }
}
