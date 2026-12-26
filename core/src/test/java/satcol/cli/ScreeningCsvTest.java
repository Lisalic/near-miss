package satcol.cli;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import satcol.risk.CovarianceModel;
import satcol.screen.Conjunction;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;

class ScreeningCsvTest {
    private static final LocalDateTime START = LocalDateTime.of(2026, 12, 11, 0, 0);

    private static Conjunction event(boolean slow) {
        double[] a = {7000.2, 0, 0, 0, 7.5, 0.1};
        double[] b = {7000, 0, 0, 0, slow ? 7.5 : -7.5, 0.1};
        return new Conjunction(1, 2, 12.345, 0.2, slow ? 0 : 15, 1, 2, a, b);
    }

    private static String csv(List<Conjunction> events, ScreeningCsv.RiskModel risk) {
        StringWriter out = new StringWriter();
        ScreeningCsv.write(
                new PrintWriter(out),
                events,
                Map.of(1, "A", 2, "B"),
                START,
                risk);
        return out.toString();
    }

    private static ScreeningCsv.RiskModel tle(Double radiusKm) {
        return new ScreeningCsv.RiskModel("tle", CovarianceModel.TLE_DEFAULT, radiusKm);
    }

    @Test
    void defaultSchemaStaysCompatibleAndOptionalRiskIsFinite() {
        String plain = csv(List.of(event(false)), null);
        assertEquals(9, plain.lines().findFirst().orElseThrow().split(",").length);
        assertFalse(plain.contains("PC_STATUS"));
        String[] columns =
                csv(List.of(event(false)), tle(0.01))
                        .lines()
                        .skip(1)
                        .findFirst()
                        .orElseThrow()
                        .split(",", -1);
        assertEquals(16, columns.length);
        assertEquals("ASSUMED_COVARIANCE", columns[9]);
        assertEquals("tle", columns[10]);
        assertEquals(0.01, Double.parseDouble(columns[11]));
        for (int i = 12; i < 16; i++) assertTrue(Double.isFinite(Double.parseDouble(columns[i])));
        assertTrue(Double.parseDouble(columns[12]) > 0);
        assertTrue(Double.parseDouble(columns[12]) <= 1);
    }

    @Test
    void coMovingObjectHasBlankProbabilitiesInsteadOfUndefinedEncounterPlane() {
        String[] columns =
                csv(List.of(event(true)), tle(null))
                        .lines()
                        .skip(1)
                        .findFirst()
                        .orElseThrow()
                        .split(",", -1);
        assertEquals(16, columns.length);
        assertEquals("SLOW_ENCOUNTER", columns[9]);
        assertEquals(0.004, Double.parseDouble(columns[11]));
        for (int i = 12; i < 16; i++) assertEquals("", columns[i]);
    }

    @Test
    void objectNamesAreEscapedAndDecimalFormatIgnoresHostLocale() {
        Locale before = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY);
            StringWriter out = new StringWriter();
            ScreeningCsv.write(
                    new PrintWriter(out),
                    List.of(event(false)),
                    Map.of(1, "A, \"quoted\""),
                    START,
                    null);
            assertTrue(out.toString().contains("\"A, \"\"quoted\"\"\""));
            assertTrue(out.toString().contains("0.200000,15.000000"));
            assertTrue(out.toString().contains("2026-12-11 00:00:12.345"));
        } finally {
            Locale.setDefault(before);
        }
    }

    @Test
    void badRiskOptionsFailBeforeLoadingCatalogOrScreening() {
        for (String radius : List.of("0", "-1", "NaN", "Infinity")) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> screen(Map.of("risk", "true", "radius-m", radius)));
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> screen(Map.of("covariance", "other")));
        assertThrows(
                IllegalArgumentException.class,
                () -> screen(Map.of("covariance", "tle")));
        assertThrows(
                IllegalArgumentException.class,
                () -> screen(Map.of("radius-m", "10")));
    }

    private static void screen(Map<String, String> options) throws Exception {
        ScreeningCli.screen(new CliOptions(options));
    }
}
