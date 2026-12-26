package satcol.risk;

/** Assumed position errors along R, T and N: km at the epoch, and km more per day. */
public record CovarianceModel(
        double baseR, double baseT, double baseN, double rateR, double rateT, double rateN) {

    /** What SOCRATES assumes, whatever the age. */
    public static final CovarianceModel SOCRATES = new CovarianceModel(0.1, 0.3, 0.1, 0, 0, 0);

    /** Typical low-orbit TLE errors (Flohrer et al. 2008; Vallado & Cefola 2012). */
    public static final CovarianceModel TLE_DEFAULT =
            new CovarianceModel(0.1, 0.3, 0.1, 0.1, 1.0, 0.1);

    public double[] sigmas(double elementAgeDays) {
        double days = Math.abs(elementAgeDays);
        return new double[] {baseR + rateR * days, baseT + rateT * days, baseN + rateN * days};
    }

    /** The combined error of two objects, each with elements of its own age, seen in the plane. */
    public PlaneGaussian project(
            EncounterPlane plane, double[] stateA, double[] stateB, double ageA, double ageB) {
        return plane.gaussian(
                EncounterPlane.covariance(stateA, sigmas(ageA)),
                EncounterPlane.covariance(stateB, sigmas(ageB)));
    }
}
