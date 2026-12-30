package satcol.desktop;

import static org.junit.jupiter.api.Assertions.*;

import javafx.geometry.Point3D;
import javafx.scene.transform.Rotate;
import javax.imageio.ImageIO;
import org.hipparchus.geometry.euclidean.threed.Vector3D;
import org.junit.jupiter.api.Test;
import org.orekit.frames.FramesFactory;
import org.orekit.time.AbsoluteDate;
import org.orekit.time.TimeScalesFactory;
import org.orekit.utils.IERSConventions;

import satcol.OrekitSetup;

import java.awt.image.BufferedImage;
import java.time.Instant;
import java.util.Arrays;
import java.util.Date;

class GlobeTest {
    static final String[] DATES = {
        "2021-06-21T03:32:00Z",
        "2024-02-29T18:00:00Z",
        "2026-03-20T14:46:00Z",
        "2026-12-11T12:58:00Z",
        "2026-12-16T11:40:00Z",
        "2029-09-05T07:13:21Z"
    };

    static AbsoluteDate date(Instant t) {
        return new AbsoluteDate(Date.from(t), TimeScalesFactory.getUTC());
    }

    static double angleDeg(Vector3D a, Vector3D b) {
        return Math.toDegrees(Vector3D.angle(a, b));
    }

    /** Toward the Sun at DATES in TEME, from JPL's DE440 ephemeris through Orekit. */
    private static final double[][] DE440_SUN = {
        {-0.000162, 0.917495, 0.397747},
        {0.943485, -0.304064, -0.131834},
        {1.000000, 0.000064, 0.000041},
        {-0.182312, -0.902115, -0.391088},
        {-0.095394, -0.913309, -0.395937},
        {-0.956414, 0.267939, 0.116110}
    };

    @Test
    void sunDirectionMatchesDe440InTeme() {
        for (int i = 0; i < DATES.length; i++) {
            double[] d = SolarGeometry.sunDirection(Instant.parse(DATES[i]));
            double err = angleDeg(new Vector3D(DE440_SUN[i]), new Vector3D(d));
            assertTrue(err < 0.02, DATES[i] + ": " + err + "°");
        }
    }

    @Test
    void earthFixedPointsLandWhereOrekitPutsThem() {
        OrekitSetup.init();
        var itrf = FramesFactory.getITRF(IERSConventions.IERS_2010, true);
        var teme = FramesFactory.getTEME();
        double[][] places = {
            {27.98, 86.92}, {-33.87, 151.21}, {51.48, 0}, {0, -90}, {64.1, -21.9}, {-77.8, 166.7}
        };
        for (String s : DATES) {
            Instant t = Instant.parse(s);
            var toTeme = itrf.getStaticTransformTo(teme, date(t));
            Rotate turn = new Rotate(OrbitalView.earthTurnDeg(t), Rotate.Y_AXIS);
            for (double[] p : places) {
                double la = Math.toRadians(p[0]), lo = Math.toRadians(p[1]);
                Vector3D ref =
                        toTeme.transformVector(
                                new Vector3D(
                                        Math.cos(la) * Math.cos(lo),
                                        Math.cos(la) * Math.sin(lo),
                                        Math.sin(la)));
                Point3D scene = turn.transform(OrbitalView.earthFixedPoint(p[0], p[1], 1));

                Vector3D mine = new Vector3D(scene.getX(), scene.getZ(), -scene.getY());
                double err = angleDeg(ref, mine);
                assertTrue(err < 0.01, s + " " + p[0] + "," + p[1] + ": " + err + "°");
            }
        }
    }

    @Test
    void subsolarPointAndSeasonsAreRight() {

        assertEquals(
                -23.436,
                SolarGeometry.subsolarPoint(Instant.parse("2026-12-21T20:50:00Z"))[0],
                0.01);
        assertEquals(
                0, SolarGeometry.subsolarPoint(Instant.parse("2026-03-20T14:46:00Z"))[0], 0.02);

        for (String s : DATES) {
            double lon =
                    SolarGeometry.subsolarPoint(Instant.parse(s.substring(0, 11) + "12:00:00Z"))[1];
            assertTrue(Math.abs(lon) < 4.3, s + " " + lon);
        }
        double[] ss = {10, 20};
        assertEquals(90, SolarGeometry.sunElevation(10, 20, ss), 1e-5);
        assertEquals(-90, SolarGeometry.sunElevation(-10, -160, ss), 1e-5);
    }

    @Test
    void theGlobeFollowsTheClockOnceAMinute() {
        Instant shown = Instant.parse("2026-12-28T20:26:07Z");
        assertFalse(OrbitalView.behind(shown, shown.plusSeconds(59)));
        assertTrue(OrbitalView.behind(shown, shown.plusSeconds(60)));
        // After the computer slept, or its clock was set back.
        assertTrue(OrbitalView.behind(shown, shown.plusSeconds(8 * 3600)));
        assertTrue(OrbitalView.behind(shown, shown.minusSeconds(3600)));
        double turn = OrbitalView.earthTurnDeg(shown) - OrbitalView.earthTurnDeg(shown.plusSeconds(60));
        assertEquals(.25, (turn + 360) % 360, .001);
    }

    @Test
    void blendShowsDayUnderTheSunNightOppositeAndSmoothTwilight() {
        int n = EarthTextures.W * EarthTextures.H;
        int[] src = new int[n];
        for (int i = 0; i < n; i++) src[i] = 0xFF000000 | 200 << 16 | 180 << 8 | 140;
        var e = EarthTextures.fromSource(src, null);
        double[] ss = {-23.4, 3.9};
        int[] out = e.blend(ss, null);
        int y = (int) ((90 - ss[0]) / 180 * EarthTextures.H),
                x = (int) ((ss[1] + 180) / 360 * EarthTextures.W);
        assertEquals(e.day[y * EarthTextures.W + x], out[y * EarthTextures.W + x]);
        int ay = EarthTextures.H - 1 - y, ax = (x + EarthTextures.W / 2) % EarthTextures.W;
        assertEquals(e.night[ay * EarthTextures.W + ax], out[ay * EarthTextures.W + ax]);

        int row = EarthTextures.H / 2, prev = 256;
        for (int k = 0; k <= EarthTextures.W / 2; k++) {
            int px = out[row * EarthTextures.W + (x + k) % EarthTextures.W] & 255;
            assertTrue(px <= prev);
            prev = px;
        }
        for (int i = 0; i < n; i++) assertTrue((e.day[i] & 255) >= (e.night[i] & 255));
    }

    @Test
    void cityLightsAppearOnlyOnTheNightSide() {
        int n = EarthTextures.W * EarthTextures.H;
        int[] gray = new int[n];
        Arrays.fill(gray, 0xFF646464);
        var plain = EarthTextures.fromSource(new int[n], null);
        var lit = EarthTextures.fromSource(new int[n], gray);
        assertArrayEquals(plain.day, lit.day);
        double[] ss = {0, 0};
        int[] without = plain.blend(ss, null), with = lit.blend(ss, null);
        int row = EarthTextures.H / 2 * EarthTextures.W, noon = row + EarthTextures.W / 2;
        // Up to 87° from the point under the sun it is day.
        for (int i = -87; i <= 87; i++) {
            int at = noon + i * EarthTextures.W / 360;
            assertEquals(without[at], with[at], i + "° from noon");
        }
        assertEquals(plain.night[row], without[row]);
        assertEquals((without[row] >> 16 & 255) + 100, with[row] >> 16 & 255);
        assertEquals((without[row] >> 8 & 255) + 82, with[row] >> 8 & 255);
    }

    @Test
    void bundledCityLightsAreReadAndTheGlobeLoadsWithThem() throws Exception {
        var e = EarthTextures.load();
        assertTrue((e.night[pix(35.7, 139.7)] >> 16 & 255) > 150, "Tokyo is bright");
        assertTrue((e.night[pix(0, -150)] >> 16 & 255) < 40, "the Pacific is dark");
    }

    @Test
    void bundledImageryGivesPlausibleLandAndWater() throws Exception {
        int W = EarthTextures.W, H = EarthTextures.H;
        int[] src = new int[W * H];
        for (int x = 0; x < 8; x++)
            for (int y = 0; y < 4; y++) {
                BufferedImage t = ImageIO.read(
                                getClass().getResource("/earth/ne2/" + x + "_" + y + ".jpg"));
                t.getRGB(0, 0, 256, 256, src, (3 - y) * 256 * W + x * 256, W);
            }
        long wet = 0;
        for (int p : src) if (EarthTextures.water(p)) wet++;
        double frac = wet / (double) src.length;
        assertTrue(frac > .55 && frac < .75, "water fraction " + frac);
        assertFalse(EarthTextures.water(src[pix(23, 13)]), "Sahara is land");
        assertTrue(EarthTextures.water(src[pix(0, -150)]), "central Pacific is water");
        assertFalse(EarthTextures.water(src[pix(-80, 0)]), "Antarctica is land");
        assertFalse(EarthTextures.water(src[pix(75, -40)]), "Greenland ice is land");
    }

    static int pix(double lat, double lon) {
        int y = (int) ((90 - lat) / 180 * EarthTextures.H),
                x = (int) ((lon + 180) / 360 * EarthTextures.W);
        return y * EarthTextures.W + x;
    }

    @Test
    void meshTextureCoordinatesFollowTheEquirectangularLayout() {
        var mesh = OrbitalView.earthMesh(220, 90, 180);
        assertEquals(91 * 181 * 3, mesh.getPoints().size());
        float[] p = mesh.getPoints().toArray(null), uv = mesh.getTexCoords().toArray(null);
        for (int v = 0; v < 91 * 181; v += 137) {
            double u = uv[2 * v], w = uv[2 * v + 1], lat = 90 - 180 * w, lon = -180 + 360 * u;
            Point3D q = OrbitalView.earthFixedPoint(lat, lon, 220);
            assertEquals(q.getX(), p[3 * v], 1e-3);
            assertEquals(q.getY(), p[3 * v + 1], 1e-3);
            assertEquals(q.getZ(), p[3 * v + 2], 1e-3);
        }
    }
}
