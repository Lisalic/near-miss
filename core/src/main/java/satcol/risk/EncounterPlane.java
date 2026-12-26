package satcol.risk;

import satcol.util.StateVectors;

/** The plane across the relative velocity, with x along the miss. Covariances are 3×3 in km². */
public final class EncounterPlane {
    private final double[] x, y;
    private final double missKm, speedKmS;

    public EncounterPlane(double[] stateA, double[] stateB) {
        double[] offset = new double[3], velocity = new double[3];
        for (int i = 0; i < 3; i++) {
            offset[i] = stateA[i] - stateB[i];
            velocity[i] = stateA[i + 3] - stateB[i + 3];
        }
        speedKmS = norm(velocity);
        if (speedKmS < 1e-9)
            throw new IllegalArgumentException("no relative motion: encounter plane undefined");
        double[] z = unit(velocity);
        double[] miss = across(offset, z);
        missKm = norm(miss);
        // Without a miss any direction in the plane will do.
        double[] any = Math.abs(z[0]) < .9 ? new double[] {1, 0, 0} : new double[] {0, 1, 0};
        double[] along = missKm > 1e-12 ? miss : across(any, z);
        x = unit(along);
        y = cross(z, x);
    }

    public double missKm() {
        return missKm;
    }

    public double speedKmS() {
        return speedKmS;
    }

    /** The relative position if the two covariances are independent. */
    public PlaneGaussian gaussian(double[] covarianceA, double[] covarianceB) {
        double[] sum = new double[9];
        for (int i = 0; i < 9; i++) sum[i] = covarianceA[i] + covarianceB[i];
        return new PlaneGaussian(
                missKm, 0, product(x, sum, x), product(x, sum, y), product(y, sum, y));
    }

    static double[] covariance(double[] state, double[] sigmas) {
        double[] position = {state[0], state[1], state[2]};
        double[] velocity = {state[3], state[4], state[5]};
        double[] radial = unit(position);
        double[] normal = unit(cross(position, velocity));
        double[] transverse = cross(normal, radial);
        double r2 = sigmas[0] * sigmas[0], t2 = sigmas[1] * sigmas[1], n2 = sigmas[2] * sigmas[2];
        double[] c = new double[9];
        for (int i = 0; i < 3; i++)
            for (int j = 0; j < 3; j++)
                c[3 * i + j] =
                        r2 * radial[i] * radial[j]
                                + t2 * transverse[i] * transverse[j]
                                + n2 * normal[i] * normal[j];
        return c;
    }

    static double crossingAngleDeg(double[] stateA, double[] stateB) {
        double[] a = {stateA[3], stateA[4], stateA[5]}, b = {stateB[3], stateB[4], stateB[5]};
        return Math.toDegrees(Math.acos(Math.clamp(dot(a, b) / (norm(a) * norm(b)), -1, 1)));
    }

    private static double product(double[] u, double[] matrix, double[] w) {
        double sum = 0;
        for (int i = 0; i < 3; i++)
            for (int j = 0; j < 3; j++) sum += u[i] * matrix[3 * i + j] * w[j];
        return sum;
    }

    private static double[] across(double[] v, double[] unit) {
        double along = dot(v, unit);
        return new double[] {
            v[0] - along * unit[0], v[1] - along * unit[1], v[2] - along * unit[2]
        };
    }

    private static double dot(double[] p, double[] q) {
        return p[0] * q[0] + p[1] * q[1] + p[2] * q[2];
    }

    private static double norm(double[] v) {
        return StateVectors.norm(v[0], v[1], v[2]);
    }

    private static double[] unit(double[] v) {
        double norm = norm(v);
        return new double[] {v[0] / norm, v[1] / norm, v[2] / norm};
    }

    private static double[] cross(double[] p, double[] q) {
        return new double[] {
            p[1] * q[2] - p[2] * q[1], p[2] * q[0] - p[0] * q[2], p[0] * q[1] - p[1] * q[0]
        };
    }
}
