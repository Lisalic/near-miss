package satcol.assessment;

import satcol.risk.ManeuverPreview;
import satcol.util.PropertiesFiles;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.function.Consumer;

/** The planned maneuvers, in one properties file. Every change is written at once. */
public final class PlanStore {
    /** @param lead in orbits before the close approach */
    public record Plan(
            String id,
            double dv,
            double lead,
            Instant saved,
            Double projectedPc,
            double missKm,
            boolean second,
            boolean optimized) {
        public Plan(
                String id,
                double dv,
                double lead,
                Instant saved,
                Double projectedPc,
                double missKm,
                boolean second) {
            this(id, dv, lead, saved, projectedPc, missKm, second, false);
        }

        Plan withId(String other) {
            return new Plan(other, dv, lead, saved, projectedPc, missKm, second, optimized);
        }

        public Plan {
            boolean valid =
                    id != null
                            && !id.isBlank()
                            && dv != 0
                            && ManeuverPreview.isAllowed(dv, lead)
                            && saved != null
                            && missKm >= 0
                            && Double.isFinite(missKm)
                            && (projectedPc == null || projectedPc >= 0 && projectedPc <= 1);
            if (!valid) throw new IllegalArgumentException("Invalid saved maneuver plan");
        }
    }

    private static final String SCHEMA_KEY = "schema", SCHEMA = "1";
    private static final String SECOND = "second", OPTIMIZED = "optimized";
    private static final int NUMBERS = 5;

    private final Path file;
    private Map<String, Plan> plans = Map.of();

    /** @throws IOException if the file can't be read; it is left as it is */
    public PlanStore(Path file) throws IOException {
        this.file = file;
        if (!Files.exists(file)) return;
        try {
            plans = read(PropertiesFiles.parse(Files.readString(file)));
        } catch (CharacterCodingException | RuntimeException ex) {
            throw new IOException(
                    "Saved plans are invalid; the original file was preserved: " + file, ex);
        }
    }

    private static Map<String, Plan> read(Properties p) {
        if (!SCHEMA.equals(p.getProperty(SCHEMA_KEY)))
            throw new IllegalArgumentException("Unknown plan file version");
        Map<String, Plan> plans = new LinkedHashMap<>();
        for (String id : p.stringPropertyNames())
            if (!id.equals(SCHEMA_KEY)) plans.put(id, parse(id, p.getProperty(id)));
        return Map.copyOf(plans);
    }

    private static Plan parse(String id, String line) {
        List<String> values = Arrays.asList(line.split("\\|", -1));
        List<String> words = values.subList(Math.min(NUMBERS, values.size()), values.size());
        if (values.size() < NUMBERS || !List.of(SECOND, OPTIMIZED).containsAll(words))
            throw new IllegalArgumentException("Incomplete plan " + id);
        String pc = values.get(3);
        return new Plan(
                id,
                Double.parseDouble(values.get(0)),
                Double.parseDouble(values.get(1)),
                Instant.parse(values.get(2)),
                pc.isBlank() ? null : Double.valueOf(pc),
                Double.parseDouble(values.get(4)),
                words.contains(SECOND),
                words.contains(OPTIMIZED));
    }

    private static String format(Plan plan) {
        String pc = plan.projectedPc == null ? "" : plan.projectedPc.toString();
        return plan.dv
                + "|"
                + plan.lead
                + "|"
                + plan.saved
                + "|"
                + pc
                + "|"
                + plan.missKm
                + (plan.second ? "|" + SECOND : "")
                + (plan.optimized ? "|" + OPTIMIZED : "");
    }

    public Map<String, Plan> plans() {
        return plans;
    }

    public void put(Plan plan) throws IOException {
        change(next -> next.put(plan.id, plan));
    }

    public void remove(String id) throws IOException {
        change(next -> next.remove(id));
    }

    /** Gives plans new keys. A plan that already has the new key stays. */
    public void move(Map<String, String> keys) throws IOException {
        if (keys.isEmpty()) return;
        change(
                next ->
                        keys.forEach(
                                (from, to) -> {
                                    Plan plan = next.remove(from);
                                    if (plan != null) next.putIfAbsent(to, plan.withId(to));
                                }));
    }

    /**
     * Replaces all plans from the optimizer with new ones; none removes them. Plans that the user made
     * always stay.
     */
    public void replaceOptimized(Collection<Plan> optimized) throws IOException {
        change(
                next -> {
                    next.values().removeIf(Plan::optimized);
                    for (Plan plan : optimized) next.putIfAbsent(plan.id, plan);
                });
    }

    /** Changes the file first, so that the plans in memory are never ahead of it. */
    private void change(Consumer<Map<String, Plan>> change) throws IOException {
        Map<String, Plan> next = new LinkedHashMap<>(plans);
        change.accept(next);
        Properties p = new Properties();
        p.setProperty(SCHEMA_KEY, SCHEMA);
        next.forEach((id, plan) -> p.setProperty(id, format(plan)));
        PropertiesFiles.replace(file, p, "Near Miss local review plans; NOT commands");
        plans = Map.copyOf(next);
    }
}
