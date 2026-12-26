package satcol.desktop;

import static org.junit.jupiter.api.Assertions.*;

import javafx.geometry.Point3D;
import org.junit.jupiter.api.Test;

class FocusViewTest {
    private static final Point3D X = new Point3D(1, 0, 0),
            Y = new Point3D(0, 1, 0),
            Z = new Point3D(0, 0, 1);

    private static Point3D screen(FocusView v, Point3D d) {
        return new Point3D(d.dotProduct(v.right()), d.dotProduct(v.down()), d.dotProduct(v.into()));
    }

    private static Point3D heading(double deg) {
        double a = Math.toRadians(deg);
        return new Point3D(0, Math.cos(a), Math.sin(a));
    }

    @Test
    void crossingTracksOpenUpAndTheFirstObjectMovesAway() {
        for (double r : new double[] {235, 260, 900, 1454, 3400})
            for (double crossing : new double[] {0, 15, 40, 90, 140, 180, 250, 345}) {
                Point3D a = heading(20), b = heading(20 + crossing);
                FocusView v = FocusView.of(X.multiply(r), a, b);
                assertEquals(1, v.right().crossProduct(v.down()).dotProduct(v.into()), 1e-9);
                Point3D sa = screen(v, a), sb = screen(v, b);
                assertTrue(sa.getY() < 0 && sa.getZ() > 0, "first object moves up and away");
                double real = Math.abs(Math.toDegrees(Math.asin(a.crossProduct(b).magnitude()))),
                        seen =
                                Math.toDegrees(
                                        Math.asin(
                                                Math.abs(
                                                        sa.getX() * sb.getY()
                                                                - sa.getY() * sb.getX())
                                                        / Math.hypot(sa.getX(), sa.getY())
                                                        / Math.hypot(sb.getX(), sb.getY())));
                if (crossing % 180 != 0 && real < 80) assertTrue(seen > real, "opened up");
                // The camera is outside the orbit, looking down at the encounter.
                assertTrue(v.into().dotProduct(X) < 0);
                assertTrue(v.distance() >= FocusView.NEAR && v.distance() <= FocusView.FAR);
            }
    }

    @Test
    void motionWithNoDirectionOnTheGroundStillGivesAView() {
        for (Point3D at : new Point3D[] {X, Y, Z}) {
            FocusView v = FocusView.of(at.multiply(300), at, at);
            assertEquals(1, v.right().crossProduct(v.down()).dotProduct(v.into()), 1e-9);
        }
    }

    @Test
    void theGlobeTurnsToTheRequestedDirections() {
        Trackball ball = new Trackball();
        for (int i = 0; i < 360; i += 15)
            for (double r : new double[] {235, 1454}) {
                Point3D at =
                        new Point3D(Math.cos(i), Math.sin(i * 2.3), Math.sin(i)).normalize();
                FocusView v = FocusView.of(at.multiply(r), heading(i), heading(3 * i + 40));
                ball.set(v.right(), v.down(), v.into());
                assertEquals(0, ball.rotate(v.right()).distance(X), 1e-9);
                assertEquals(0, ball.rotate(v.down()).distance(Y), 1e-9);
                assertEquals(0, ball.rotate(v.into()).distance(Z), 1e-9);
                double[] to = ball.get();
                ball.set(33, -21);
                double[] from = ball.get();
                ball.between(from, to, 1);
                assertEquals(0, ball.rotate(v.into()).distance(Z), 1e-9);
            }
    }
}
