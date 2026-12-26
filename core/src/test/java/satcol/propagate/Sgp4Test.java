package satcol.propagate;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.orekit.propagation.analytical.tle.TLE;
import org.orekit.propagation.analytical.tle.TLEPropagator;
import org.orekit.utils.PVCoordinates;

import satcol.OrekitSetup;
import satcol.catalog.GpElements;

import java.time.LocalDateTime;

class Sgp4Test {

    static final String L1 =
            "1 00005U 58002B   00179.78495062  .00000023  00000-0  28098-4 0  4753";
    static final String L2 =
            "2 00005  34.2682 348.7242 1859667 331.7664  19.3264 10.82419157413667";

    static GpElements omm00005() {

        return new GpElements(
                5,
                "",
                "1958-002B",
                LocalDateTime.parse("2000-06-27T18:50:19.733568"),
                10.82419157,
                0.1859667,
                34.2682,
                348.7242,
                331.7664,
                19.3264,
                0.28098e-4,
                0.00000023,
                0.0,
                0,
                'U',
                475,
                41366);
    }

    @BeforeAll
    static void init() {
        OrekitSetup.init();
    }

    @Test
    void ommConversionMatchesParsedTle() {
        TLE parsed = new TLE(L1, L2);
        TLE built = Sgp4.toTle(omm00005());
        assertEquals(parsed.getMeanMotion(), built.getMeanMotion(), 1e-15);
        assertEquals(
                parsed.getMeanMotionFirstDerivative(), built.getMeanMotionFirstDerivative(), 1e-25);
        assertEquals(
                parsed.getMeanMotionSecondDerivative(),
                built.getMeanMotionSecondDerivative(),
                1e-30);

        TLE p2 =
                new TLE(
                        "1 28872U 05037B   05333.02012661  .25992681  00000-0  24476-3 0  1534",
                        "2 28872  96.4736 157.9986 0062419  68.0360 292.7347 15.53500706  9983");
        GpElements e2 =
                new GpElements(
                        28872,
                        "",
                        "2005-037B",
                        LocalDateTime.parse("2005-11-29T00:28:58.939104"),
                        15.53500706,
                        0.0062419,
                        96.4736,
                        157.9986,
                        68.0360,
                        292.7347,
                        0.24476e-3,
                        0.25992681,
                        0.0,
                        0,
                        'U',
                        153,
                        998);
        assertEquals(
                p2.getMeanMotionFirstDerivative(),
                Sgp4.toTle(e2).getMeanMotionFirstDerivative(),
                1e-22);
        assertEquals(parsed.getBStar(), built.getBStar(), 1e-12);
        assertEquals(0.0, parsed.getDate().durationFrom(built.getDate()), 1e-5);
        TLEPropagator a = TLEPropagator.selectExtrapolator(parsed);
        TLEPropagator b = TLEPropagator.selectExtrapolator(built);
        for (double t = 0; t <= 3 * 86400; t += 3600) {
            PVCoordinates pa = a.getPVCoordinates(parsed.getDate().shiftedBy(t));
            PVCoordinates pb = b.getPVCoordinates(parsed.getDate().shiftedBy(t));

            assertEquals(0.0, pa.getPosition().distance(pb.getPosition()), 0.05, "t=" + t);
        }
    }

    @Test
    void matchesValladoReferenceVectors() {
        TLE tle = new TLE(L1, L2);
        Sgp4 p = new Sgp4(omm00005(), tle.getDate());
        double[] s = new double[6];

        double[][] expected = {
            {0, 7022.46529266, -1400.08296755, 0.03995155, 1.893841015, 6.405893759, 4.534807250},
            {
                360,
                -7154.03120202,
                -3783.17682504,
                -3536.19412294,
                4.741887409,
                -4.151817765,
                -2.093935425
            },
        };
        for (double[] row : expected) {
            p.stateAt(row[0] * 60, s);
            for (int c = 0; c < 3; c++) assertEquals(row[1 + c], s[c], 1e-3, "pos t=" + row[0]);
            for (int c = 0; c < 3; c++) assertEquals(row[4 + c], s[3 + c], 1e-6, "vel t=" + row[0]);
        }
    }

    @Test
    void sixDigitCatalogNumbersWork() {
        GpElements e = omm00005();
        GpElements big =
                new GpElements(
                        101643,
                        "NEW OBJECT",
                        "2026-200A",
                        e.epoch(),
                        e.meanMotion(),
                        e.eccentricity(),
                        e.inclination(),
                        e.raan(),
                        e.argPerigee(),
                        e.meanAnomaly(),
                        e.bstar(),
                        e.meanMotionDot(),
                        e.meanMotionDdot(),
                        0,
                        'U',
                        999,
                        1);
        Sgp4 a = new Sgp4(e, new TLE(L1, L2).getDate());
        Sgp4 b = new Sgp4(big, new TLE(L1, L2).getDate());
        double[] sa = new double[6], sb = new double[6];
        a.stateAt(1234.5, sa);
        b.stateAt(1234.5, sb);
        for (int c = 0; c < 6; c++) assertEquals(sa[c], sb[c], 1e-9);
    }
}
