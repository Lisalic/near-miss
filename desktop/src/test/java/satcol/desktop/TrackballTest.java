package satcol.desktop;

import static org.junit.jupiter.api.Assertions.*;

import javafx.geometry.Point3D;
import javafx.scene.transform.Rotate;
import org.junit.jupiter.api.Test;

class TrackballTest {
    static final Point3D NORTH = new Point3D(0, -1, 0), FRONT = new Point3D(0, 0, -1);

    @Test
    void startingViewMatchesSpinThenTilt() {
        var ball = new Trackball();
        ball.set(40, -21);
        Point3D p = new Point3D(.3, -.5, .8);
        Point3D expected =
                new Rotate(-21, Rotate.X_AXIS)
                        .transform(new Rotate(40, Rotate.Y_AXIS).transform(p));
        assertEquals(0, expected.distance(ball.rotate(p)), 1e-12);
    }

    @Test
    void draggingStraightOverAPoleNeverStopsAndComesFullCircle() {
        var ball = new Trackball();
        ball.set(0, 0);
        double lowest = 1, highest = -1;
        for (int i = 1; i <= 360; i++) {
            Point3D before = ball.rotate(NORTH);
            ball.turn(new Point3D(1, 0, 0), Math.toRadians(1));
            assertEquals(1, before.angle(ball.rotate(NORTH)), 1e-6, "even speed at step " + i);
            lowest = Math.min(lowest, ball.rotate(NORTH).getY());
            highest = Math.max(highest, ball.rotate(NORTH).getY());
        }
        assertEquals(-1, lowest, 1e-9);
        assertEquals(1, highest, 1e-9, "the globe turned upside down on the way");
        assertEquals(0, NORTH.distance(ball.rotate(NORTH)), 1e-9);
    }

    @Test
    void heldPointFollowsThePointerFromAnyOrientationAndReturns() {
        for (double tilt : new double[] {0, 60, 89.9, 90, 135, 180}) {
            var ball = new Trackball();
            ball.set(25, tilt);
            double[] start = ball.matrix();
            Point3D to = new Point3D(.4, .6, -.7).normalize();
            Point3D globePoint = ball.unrotate(FRONT);
            ball.hold(FRONT);
            ball.moveTo(new Point3D(-.5, .1, -.8));
            ball.moveTo(to);
            assertEquals(0, to.distance(ball.rotate(globePoint)), 1e-9);
            ball.moveTo(FRONT);
            assertArrayEquals(start, ball.matrix(), 1e-9);
        }
    }
}
