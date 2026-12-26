package satcol.plan;

import satcol.catalog.GpElements;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Which objects could change their speed, as far as public data shows. */
public final class Maneuverability {
    /** Docked objects, and those that keep formation, stay this close and this slow. */
    private static final double TOGETHER_KM = 1, TOGETHER_KMS = .01;

    private static final Pattern DEBRIS =
            Pattern.compile("\\bDEB(RIS)?\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern ROCKET_BODY =
            Pattern.compile("\\bR/B\\b", Pattern.CASE_INSENSITIVE);

    private final Map<Integer, String> nameOf = new HashMap<>();
    private final Set<Integer> active, together = new HashSet<>();

    /** @param active empty if it isn't known which satellites are active */
    Maneuverability(
            Collection<GpElements> catalog, Set<Integer> active, List<Approach> approaches) {
        for (GpElements e : catalog) nameOf.put(e.noradId(), e.name() == null ? "" : e.name());
        this.active = Set.copyOf(active);
        for (Approach a : approaches)
            if (a.speedKmS() < TOGETHER_KMS && a.missKm() < TOGETHER_KM) {
                together.add(a.noradA());
                together.add(a.noradB());
            }
    }

    /** Why an object with this catalog name can't maneuver; null if the name doesn't say. */
    public static String cannotMove(String name) {
        if (DEBRIS.matcher(name).find()) return "Debris can't maneuver";
        if (ROCKET_BODY.matcher(name).find()) return "Rocket bodies can't maneuver";
        return null;
    }

    /** Why an object can't maneuver; null if it can. */
    String cannotMove(int noradId) {
        String name = nameOf.get(noradId);
        if (name == null) return "There is no orbit data for this object";
        String byName = cannotMove(name);
        if (byName != null) return byName;
        if (!active.isEmpty() && !active.contains(noradId))
            return "Not on CelesTrak's list of active satellites";
        if (together.contains(noradId)) return "Docked or flying in formation with another object";
        return null;
    }
}
