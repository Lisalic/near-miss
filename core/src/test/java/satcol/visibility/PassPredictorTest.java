package satcol.visibility;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.hipparchus.geometry.euclidean.threed.Vector3D;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.orekit.time.AbsoluteDate;
import org.orekit.time.TimeScalesFactory;

import satcol.OrekitSetup;
import satcol.catalog.GpElements;
import satcol.catalog.OmmCsv;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

class PassPredictorTest {
    static GpElements iss;
    static List<String[]> reference;

    @BeforeAll
    static void load() throws IOException {
        OrekitSetup.init();
        iss = OmmCsv.parse(new StringReader(resource("/iss_omm_2026-12-11.csv"))).get(0);
        reference = new ArrayList<>();
        for (String line : resource("/heavens_above_iss_washington_2026-12-11.csv").split("\n")) {
            if (line.startsWith("#") || line.startsWith("date") || line.isBlank()) continue;
            reference.add(line.trim().split(","));
        }
    }

    static String resource(String name) throws IOException {
        try (var in = PassPredictorTest.class.getResourceAsStream(name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void visiblePassesMatchHeavensAbove() {
        PassPredictor pp = new PassPredictor(38.8895, -77.0353, 0);
        AbsoluteDate start = new AbsoluteDate(2026, 12, 11, 0, 0, 0.0, TimeScalesFactory.getUTC());
        List<PassPredictor.Pass> all = pp.passes(iss, start, 9 * 86400);
        double worstSec = 0, worstAlt = 0;
        int matched = 0, twilight = 0;
        Set<PassPredictor.Pass> used = new HashSet<>();
        for (String[] r : reference) {
            Instant hs = Instant.parse(r[0] + "T" + r[2] + "Z");
            Instant hm = Instant.parse(r[0] + "T" + r[5] + "Z");
            Instant he = Instant.parse(r[0] + "T" + r[8] + "Z");
            PassPredictor.Pass p =
                    all.stream()
                            .filter(
                                    x ->
                                            !x.rise().time().isAfter(hs.plusSeconds(5))
                                                    && !x.set().time().isBefore(he.minusSeconds(5)))
                            .findFirst()
                            .orElse(null);
            assertNotNull(p, "no pass at all around " + r[0] + " " + r[2]);
            if (!p.visible()) {

                double sunEl = p.culmination().sunElevationDeg();
                assertTrue(
                        sunEl > -7 && sunEl < -4,
                        "pass " + r[0] + " " + r[2] + " invisible with the Sun at " + sunEl);
                twilight++;
                continue;
            }
            used.add(p);
            matched++;
            double ds = secs(p.visibleStart().time(), hs);
            double dm = secs(p.visibleMax().time(), hm);
            double de = secs(p.visibleEnd().time(), he);
            double da = Math.abs(p.visibleMax().elevationDeg() - Double.parseDouble(r[6]));
            worstSec = Math.max(worstSec, Math.max(ds, Math.max(dm, de)));
            worstAlt = Math.max(worstAlt, da);

            assertTrue(
                    ds < 6 && dm < 6 && de < 6,
                    "pass " + r[0] + " " + r[2] + ": Δ " + ds + ", " + dm + ", " + de + " s");
            assertTrue(da < 1.5, "pass " + r[0] + " max alt Δ " + da);
            assertEquals(r[4], p.visibleStart().compass(), "start direction " + r[0] + " " + r[2]);
            assertEquals(r[10], p.visibleEnd().compass(), "end direction " + r[0] + " " + r[2]);
        }
        long extra =
                all.stream()
                        .filter(PassPredictor.Pass::visible)
                        .filter(p -> !used.contains(p))
                        .count();
        assertEquals(0, extra, "visible passes Heavens-Above does not list");
        assertTrue(twilight <= 2, "twilight disagreements: " + twilight);
        System.out.printf(
                "ISS vs Heavens-Above: %d of %d visible passes matched (%d twilight-rule disagreements), "
                        + "worst |Δt| %.1f s, worst |Δalt| %.2f deg%n",
                matched, reference.size(), twilight, worstSec, worstAlt);
    }

    static double secs(Instant a, Instant ref) {

        double d = Duration.between(ref, a).toNanos() * 1e-9;
        return d >= 0 && d < 1 ? 0 : Math.abs(d < 0 ? d : d - 1);
    }

    @Test
    void shadowGeometry() {
        double re = 6378137;
        Vector3D sun = new Vector3D(1.496e11, 0, 0);
        assertTrue(PassPredictor.sunlit(new Vector3D(re + 400e3, 0, 0), sun), "day side");
        assertFalse(
                PassPredictor.sunlit(new Vector3D(-(re + 400e3), 0, 0), sun), "behind the Earth");
        assertTrue(
                PassPredictor.sunlit(new Vector3D(-(re + 400e3), re + 1e3, 0), sun),
                "beside the shadow cylinder");
    }

    @Test
    void compassPoints() {
        assertEquals("N", PassPredictor.compass(359));
        assertEquals("NNE", PassPredictor.compass(22.5));
        assertEquals("SE", PassPredictor.compass(129.2));
        assertEquals("W", PassPredictor.compass(270));
    }

    @Test
    void passHasRiseCulminationSetInOrder() {
        PassPredictor pp = new PassPredictor(51.4779, -0.0015, 46);
        AbsoluteDate start = new AbsoluteDate(2026, 12, 12, 0, 0, 0.0, TimeScalesFactory.getUTC());
        var passes = pp.passes(iss, start, 86400);
        assertFalse(passes.isEmpty());
        for (var p : passes) {
            assertTrue(p.rise().time().isBefore(p.culmination().time()));
            assertTrue(p.culmination().time().isBefore(p.set().time()));
            assertEquals(10.0, p.rise().elevationDeg(), 0.01);
            assertEquals(10.0, p.set().elevationDeg(), 0.01);
            assertTrue(p.culmination().elevationDeg() >= 10.0);
            if (p.visible()) assertNotNull(p.visibleEnd());
        }
    }

    @Test
    void rejectsInvalidObserverAndDurationParameters() {
        assertThrows(
                IllegalArgumentException.class, () -> new PassPredictor(91, 0, 0));
        assertThrows(
                IllegalArgumentException.class, () -> new PassPredictor(0, 181, 0));
        assertThrows(
                IllegalArgumentException.class, () -> new PassPredictor(0, 0, 0, 90, -6));
        PassPredictor pp = new PassPredictor(0, 0, 0);
        AbsoluteDate start = new AbsoluteDate(2026, 12, 12, 0, 0, 0.0, TimeScalesFactory.getUTC());
        assertThrows(
                IllegalArgumentException.class, () -> pp.passes(iss, start, 0));
    }
}
