package satcol.risk;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import java.util.Locale;

/**
 * Numeric Omitron circular-body reference from NASA CARA's pinned Pc2D_Foster unit test.
 * Source/commit/hash and units: src/test/resources/nasa-pc-reference-provenance.json. No NASA
 * implementation is copied; this exercises our own encounter projection and integral.
 */
class NasaPcReferenceTest {
    @Test
    void matchesIndependentNasaCaraCircularReference() {
        double[] a = {378.39559, 4305.721887, 5752.767554, 2.360800244, 5.580331936, -4.322349039};
        double[] b = {
            374.5180598, 4307.560983, 5751.130418, -5.388125081, -3.946827739, 3.322820358
        };
        double[] covarianceA = {
            44.5757544811362, 81.6751751052616, -67.8687662707124,
            81.6751751052616, 158.453402956163, -128.616921644857,
            -67.8687662707124, -128.616921644858, 105.490542562701
        };
        double[] covarianceB = {
            2.31067077720423, 1.69905293875632, -1.4170164577661,
            1.69905293875632, 1.24957388457206, -1.04174164279599,
            -1.4170164577661, -1.04174164279599, 0.869260558223714
        };
        PlaneGaussian projected = new EncounterPlane(a, b).gaussian(covarianceA, covarianceB);
        double expected = 2.70601573490125e-5;
        double actual = CollisionProbability.foster(projected, 0.020);
        double relativeError = Math.abs(actual - expected) / expected;
        System.out.printf(
                Locale.ROOT,
                "NASA CARA Omitron circular Pc: %.15g expected %.15g relative error %.6g%n",
                actual,
                expected,
                relativeError);
        assertEquals(expected, actual, expected * 0.001);
    }
}
