package satcol.desktop;

import static org.junit.jupiter.api.Assertions.*;

import javafx.geometry.Point3D;
import org.junit.jupiter.api.Test;

class GlobeCameraTest {
    private static Point3D encounter(double r) {
        return new Point3D(.6, -.48, .64).multiply(r);
    }

    private static GlobeCamera focused(double r, double crossing) {
        Point3D at = encounter(r), up = at.normalize(), a = up.crossProduct(new Point3D(0, 1, 0)),
                b = up.crossProduct(a);
        double c = Math.toRadians(crossing);
        FocusView v =
                FocusView.of(at, a, a.multiply(Math.cos(c)).add(b.multiply(Math.sin(c))));
        GlobeCamera g = new GlobeCamera();
        g.set(GlobeCamera.of(v, at));
        return g;
    }

    @Test
    void theEncounterViewIsOnTheLineOfSight() {
        for (double r : new double[] {233, 247, 271, 500, 1454, 3450})
            for (double crossing : new double[] {5, 30, 90, 170}) {
                Point3D seen = focused(r, crossing).see(encounter(r));
                assertEquals(0, Math.hypot(seen.getX(), seen.getY()), 1e-9);
                assertTrue(seen.getZ() >= FocusView.NEAR - 1e-9);
                assertTrue(focused(r, crossing).ahead() < GlobeCamera.FAR);
            }
    }

    @Test
    void zoomIsSmoothStaysOutsideTheEarthAndRecentersOnTheWayOut() {
        for (double r : new double[] {233, 271, 500, 1454, 3450})
            for (double step : new double[] {2, 40, -2, -40}) {
                GlobeCamera g = focused(r, 40);
                Point3D before = g.earth();
                for (int i = 0; i < 4000 / Math.abs(step); i++) {
                    g.zoom(step);
                    Point3D now = g.earth();
                    assertTrue(g.distance() >= GlobeCamera.CLEAR_R);
                    assertTrue(now.angle(before) < .15 * Math.abs(step), "no jump at " + before);
                    assertTrue(
                            now.distance(before) < .006 * Math.abs(step) * before.magnitude());
                    if (step < 0 && r < 300 && g.ahead() >= 1200) assertEquals(0, now.getY());
                    before = now;
                }
                if (step < 0) assertEquals(0, g.earth().getY());
            }
    }

    @Test
    void draggingTurnsTheGlobeAboutItsCenterAndHoldsThePoint() {
        for (GlobeCamera g : new GlobeCamera[] {new GlobeCamera(), focused(240, 40), focused(1454, 5)}) {
            Point3D earth = g.earth(), down = earth.normalize();
            g.grab(down);
            Point3D held = g.ball().unrotate(g.surface(down));
            for (int i = 1; i <= 30; i++) {
                Point3D to = down.add(new Point3D(.002 * i, .001 * i, 0));
                if (g.surface(to) == null) break;
                g.drag(to);
                assertEquals(0, g.see(held).normalize().distance(to.normalize()), 1e-9);
                assertEquals(earth, g.earth());
            }
        }
    }

    @Test
    void draggingOffTheGlobeIsSteadyAndSlowerUpClose() {
        double[] turned = new double[2];
        for (int k = 0; k < 2; k++) {
            GlobeCamera g = k == 0 ? new GlobeCamera() : focused(240, 40);
            Point3D sky = new Point3D(.1, -.35, 1);
            assertNull(g.surface(sky));
            g.grab(sky);
            Point3D mark = g.ball().unrotate(g.earth().multiply(-1).normalize());
            Point3D last = g.ball().rotate(mark);
            for (int i = 1; i <= 50; i++) {
                g.drag(sky.add(new Point3D(.001 * i, 0, 0)));
                Point3D now = g.ball().rotate(mark);
                assertTrue(now.getX() > last.getX(), "follows the pointer");
                assertTrue(now.angle(last) < .5);
                turned[k] += now.angle(last);
                last = now;
            }
        }
        assertTrue(turned[1] < turned[0] / 2, turned[1] + " vs " + turned[0]);
    }

    @Test
    void everyPointOfAMoveIsAValidView() {
        GlobeCamera low = new GlobeCamera();
        for (int i = 0; i < 100; i++) low.zoom(40);
        for (GlobeCamera from : new GlobeCamera[] {new GlobeCamera(), low, focused(1454, 5)})
            for (double r : new double[] {233, 271, 3450}) {
                GlobeCamera to = focused(r, 20), g = new GlobeCamera();
                Point3D before = from.earth();
                for (int i = 0; i <= 200; i++) {
                    g.between(from.pose(), to.pose(), i / 200.0);
                    assertTrue(g.distance() >= GlobeCamera.CLEAR_R);
                    assertTrue(g.earth().distance(before) < .05 * before.magnitude());
                    before = g.earth();
                }
                assertEquals(0, g.earth().distance(to.earth()), 1e-9);
                GlobeCamera.Pose p = g.pose();
                g.set(p);
                assertEquals(0, g.earth().distance(to.earth()), 1e-9);
            }
    }
}
