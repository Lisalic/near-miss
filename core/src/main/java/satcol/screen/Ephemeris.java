package satcol.screen;

import satcol.propagate.Sgp4;
import satcol.util.Cancellation;
import satcol.util.StateVectors;

import java.util.concurrent.CancellationException;
import java.util.stream.IntStream;

/** Evenly spaced SGP4 states of all objects, with cubic Hermite interpolation between them. */
final class Ephemeris {
    private final int samples;
    private final double startSec;
    private final double sampleSec;
    private final double[] states;
    private final double maxSpeed;

    /** Leaves out {@code failed} objects and adds those that turn out to have decayed. */
    Ephemeris(
            Sgp4[] orbits,
            boolean[] failed,
            double startSec,
            double endSec,
            double sampleSec,
            Cancellation cancellation) {
        this.startSec = startSec;
        this.sampleSec = sampleSec;
        samples = (int) Math.ceil((endSec - startSec) / sampleSec) + 1;
        states = new double[orbits.length * samples * 6];
        maxSpeed =
                IntStream.range(0, orbits.length)
                        .parallel()
                        .filter(i -> !failed[i])
                        .mapToDouble(
                                i -> {
                                    try {
                                        return sample(i, orbits[i], cancellation);
                                    } catch (CancellationException ex) {
                                        throw ex;
                                    } catch (RuntimeException ex) {
                                        failed[i] = true;
                                        return 0;
                                    }
                                })
                        .max()
                        .orElse(0);
    }

    private double sample(int object, Sgp4 orbit, Cancellation cancellation) {
        double[] state = new double[6];
        double fastest = 0;
        for (int m = 0; m < samples; m++) {
            if ((m & 15) == 0) cancellation.check();
            orbit.stateAt(startSec + m * sampleSec, state);
            if (!Sgp4.isPhysical(state)) throw new IllegalStateException("decayed");
            System.arraycopy(state, 0, states, (object * samples + m) * 6, 6);
            fastest = Math.max(fastest, StateVectors.speed(state));
        }
        return fastest;
    }

    double maxSpeed() {
        return maxSpeed;
    }

    void interpolate(int object, double sec, double[] out, int offset) {
        double u = (sec - startSec) / sampleSec;
        int m = Math.clamp((int) Math.floor(u), 0, samples - 2);
        u -= m;
        double u2 = u * u, u3 = u2 * u;
        double p0 = 2 * u3 - 3 * u2 + 1,
                v0 = (u3 - 2 * u2 + u) * sampleSec,
                p1 = -2 * u3 + 3 * u2,
                v1 = (u3 - u2) * sampleSec;
        double dp0 = (6 * u2 - 6 * u) / sampleSec,
                dv0 = 3 * u2 - 4 * u + 1,
                dp1 = (-6 * u2 + 6 * u) / sampleSec,
                dv1 = 3 * u2 - 2 * u;
        int from = (object * samples + m) * 6, to = from + 6;
        for (int axis = 0; axis < 3; axis++) {
            double positionFrom = states[from + axis],
                    velocityFrom = states[from + 3 + axis],
                    positionTo = states[to + axis],
                    velocityTo = states[to + 3 + axis];
            out[offset + axis] =
                    p0 * positionFrom + v0 * velocityFrom + p1 * positionTo + v1 * velocityTo;
            out[offset + 3 + axis] =
                    dp0 * positionFrom + dv0 * velocityFrom + dp1 * positionTo + dv1 * velocityTo;
        }
    }
}
