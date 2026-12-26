package satcol.screen;

import satcol.screen.Screener.KeyedEvent;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The approaches published so far. Each keeps its key when a closer version replaces it. */
final class EventLedger {
    /** Two approaches of a pair this near in time are the same one. */
    private static final double SAME_SEC = 60;

    private final Map<Long, Conjunction> eventByKey = new LinkedHashMap<>();
    private final Map<ObjectPair, List<Long>> keysOf = new HashMap<>();
    private long lastKey;

    List<KeyedEvent> add(List<Conjunction> found) {
        Map<Long, Conjunction> changed = new LinkedHashMap<>();
        for (Conjunction c : found) {
            List<Long> keys = keysOf.computeIfAbsent(c.pair(), p -> new ArrayList<>());
            Long same =
                    keys.stream()
                            .filter(key -> isSame(eventByKey.get(key), c))
                            .findFirst()
                            .orElse(null);
            if (same != null) {
                if (eventByKey.get(same).missKm() <= c.missKm()) continue;
                keys.remove(same);
            }
            long key = same != null ? same : ++lastKey;
            keys.add(key);
            eventByKey.put(key, c);
            changed.put(key, c);
        }
        return changed.entrySet().stream()
                .map(e -> new KeyedEvent(e.getKey(), e.getValue()))
                .toList();
    }

    private static boolean isSame(Conjunction a, Conjunction b) {
        return Math.abs(a.tcaSec() - b.tcaSec()) < SAME_SEC;
    }

    List<Long> withdraw(Set<Integer> noradIds) {
        List<Long> gone = new ArrayList<>();
        if (noradIds.isEmpty()) return gone;
        eventByKey.forEach(
                (key, c) -> {
                    if (noradIds.contains(c.noradA()) || noradIds.contains(c.noradB()))
                        gone.add(key);
                });
        for (Long key : gone) keysOf.get(eventByKey.remove(key).pair()).remove(key);
        return gone;
    }

    Collection<Conjunction> events() {
        return eventByKey.values();
    }
}
