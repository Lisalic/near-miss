package satcol.assessment;

import satcol.util.Csv;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The table that "Export" writes. */
public final class AssessmentCsv {
    private static final String COLUMNS =
            "source,event,primary,norad_a,secondary,norad_b,tca_utc,miss_m,relative_km_s,pc,tier,element_age_a_d,element_age_b_d,delta_v_m_s,lead_orbits,projected_pc,new_miss_m,plan_norad\n";

    private AssessmentCsv() {}

    public static String format(
            List<String> notes, List<ConjunctionEvent> events, Map<String, PlanStore.Plan> plans) {
        StringBuilder csv = new StringBuilder();
        String.join("\n", notes)
                .lines()
                .filter(line -> !line.isBlank())
                .forEach(line -> csv.append("# ").append(line).append('\n'));
        csv.append(COLUMNS);
        for (ConjunctionEvent e : events) {
            List<Object> values = values(e);
            values.addAll(values(e, plans.get(e.planKey())));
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

    private static List<Object> values(ConjunctionEvent e, PlanStore.Plan plan) {
        if (plan == null) return List.of("", "", "", "", "");
        return List.of(
                plan.dv(),
                plan.lead(),
                plan.projectedPc() == null ? "" : plan.projectedPc(),
                plan.missKm() * 1000,
                plan.second() ? e.noradB() : e.noradA());
    }
}
