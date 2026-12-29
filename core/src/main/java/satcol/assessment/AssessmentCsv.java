package satcol.assessment;

import satcol.util.Csv;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The table that "Export" writes. */
public final class AssessmentCsv {
    private static final String COLUMNS =
            "source,event,primary,norad_a,secondary,norad_b,tca_utc,miss_m,relative_km_s,pc,tier,element_age_a_d,element_age_b_d,delta_v_m_s,lead_orbits,projected_pc,new_miss_m,plan_norad\n";

    /** With the plan, the objects no longer pass within the distance that is searched. */
    private static final String NOT_CLOSE = "NO LONGER CLOSE";

    private AssessmentCsv() {}

    /** @param changes what the whole plan does, for the columns with the new results */
    public static String format(
            List<String> notes,
            List<ConjunctionEvent> events,
            Map<String, PlanStore.Plan> plans,
            PlannedChanges changes) {
        StringBuilder csv = new StringBuilder();
        String.join("\n", notes)
                .lines()
                .filter(line -> !line.isBlank())
                .forEach(line -> csv.append("# ").append(line).append('\n'));
        csv.append(COLUMNS);
        for (ConjunctionEvent e : events) {
            List<Object> values = values(e);
            values.addAll(values(e, plans.get(e.planKey()), changes));
            csv.append(String.join(",", values.stream().map(v -> Csv.quote(v.toString())).toList()))
                    .append('\n');
        }
        return csv.toString();
    }

    private static List<Object> values(ConjunctionEvent e) {
        return new ArrayList<>(
                List.of(
                        "GP SCREENING",
                        e.id(),
                        e.primary(),
                        e.noradA(),
                        e.secondary(),
                        e.noradB(),
                        e.tca(),
                        e.missKm() * 1000,
                        e.speedKmS(),
                        e.pc() == null ? "UNKNOWN" : e.pc(),
                        e.tier(),
                        Math.abs(e.elementAgeDaysA()),
                        Math.abs(e.elementAgeDaysB())));
    }

    private static List<Object> values(
            ConjunctionEvent e, PlanStore.Plan plan, PlannedChanges changes) {
        if (plan == null) return List.of("", "", "", "", "");
        Object pc = projectedPc(e, plan), miss = plan.missKm() * 1000;
        if (changes.replaced().contains(e)) {
            // The numbers on screen, which include the rest of the plan.
            ConjunctionEvent now = changes.now().get(e);
            pc = now == null ? NOT_CLOSE : now.pc() == null ? "UNKNOWN" : now.pc();
            miss = now == null ? NOT_CLOSE : now.missKm() * 1000;
        }
        return List.of(
                plan.dv(), plan.lead(), pc, miss, plan.second() ? e.noradB() : e.noradA());
    }

    /** The saved probability, or an estimate for a plan without one, as from the optimizer. */
    private static Object projectedPc(ConjunctionEvent e, PlanStore.Plan plan) {
        Double pc = plan.projectedPc();
        if (pc == null)
            try {
                pc = e.preview(plan.dv(), plan.lead(), plan.second()).pc();
            } catch (RuntimeException ex) {
                return "UNKNOWN";
            }
        return pc == null ? "UNKNOWN" : pc;
    }
}
