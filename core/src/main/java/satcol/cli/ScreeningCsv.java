package satcol.cli;

import satcol.risk.CovarianceModel;
import satcol.risk.HardBodyRadius;
import satcol.risk.Risk;
import satcol.screen.Conjunction;
import satcol.util.Csv;
import satcol.util.UtcTime;

import java.io.PrintWriter;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class ScreeningCsv {
    private static final DateTimeFormatter UTC =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");
    private static final String COLUMNS =
            "NORAD_CAT_ID_1,OBJECT_NAME_1,DSE_1,NORAD_CAT_ID_2,OBJECT_NAME_2,DSE_2,TCA,TCA_RANGE,TCA_RELATIVE_SPEED";
    private static final String RISK_COLUMNS =
            ",PC_STATUS,PC_MODEL,HBR_KM,PC_ASSUMED_FOSTER,PC_MAX_SOCRATES_SHAPE,SIGMA_MAJOR_KM,SIGMA_MINOR_KM";

    /** @param radiusKm of both objects together; null to guess it from their names */
    record RiskModel(String name, CovarianceModel covariance, Double radiusKm) {
        double radiusKm(Conjunction c, Map<Integer, String> nameOf) {
            if (radiusKm != null) return radiusKm;
            return HardBodyRadius.km(c.noradA(), nameOf.get(c.noradA()))
                    + HardBodyRadius.km(c.noradB(), nameOf.get(c.noradB()));
        }
    }

    private ScreeningCsv() {}

    static String utc(LocalDateTime start, double sec) {
        return UtcTime.plusSeconds(start, sec).format(UTC);
    }

    /** @param risk null to leave the probabilities out */
    static void write(
            PrintWriter out,
            List<Conjunction> events,
            Map<Integer, String> nameOf,
            LocalDateTime start,
            RiskModel risk) {
        out.println(risk == null ? COLUMNS : COLUMNS + RISK_COLUMNS);
        events.parallelStream()
                .map(c -> geometry(c, nameOf, start) + (risk == null ? "" : risk(c, nameOf, risk)))
                .forEachOrdered(out::println);
    }

    private static String geometry(
            Conjunction c, Map<Integer, String> nameOf, LocalDateTime start) {
        return String.format(
                Locale.ROOT,
                "%d,%s,%.3f,%d,%s,%.3f,%s,%.6f,%.6f",
                c.noradA(),
                Csv.quote(nameOf.get(c.noradA())),
                c.elementAgeDaysA(),
                c.noradB(),
                Csv.quote(nameOf.get(c.noradB())),
                c.elementAgeDaysB(),
                utc(start, c.tcaSec()),
                c.missKm(),
                c.speedKmS());
    }

    private static String risk(Conjunction c, Map<Integer, String> nameOf, RiskModel model) {
        double radius = model.radiusKm(c, nameOf);
        if (c.speedKmS() < Risk.SLOW_KMS)
            return String.format(Locale.ROOT, ",SLOW_ENCOUNTER,%s,%.6f,,,,", model.name, radius);
        Risk risk =
                Risk.assess(
                        c.stateA(),
                        c.stateB(),
                        c.elementAgeDaysA(),
                        c.elementAgeDaysB(),
                        radius,
                        model.covariance);
        return String.format(
                Locale.ROOT,
                ",ASSUMED_COVARIANCE,%s,%.6f,%.9e,%.9e,%.6f,%.6f",
                model.name,
                radius,
                risk.probability(),
                risk.maxProbability(),
                risk.sigmaMajorKm(),
                risk.sigmaMinorKm());
    }
}
