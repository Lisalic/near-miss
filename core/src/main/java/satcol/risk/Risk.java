package satcol.risk;

/** Collision probability by Foster's method, with Chan's as a check. */
public record Risk(
        double missKm,
        double speedKmS,
        double crossingDeg,
        double radiusKm,
        double sigmaMajorKm,
        double sigmaMinorKm,
        double probability,
        double chanProbability,
        double maxProbability,
        double dilutionKm) {

    /** Below this relative speed the encounter plane, and so the probability, means little. */
    public static final double SLOW_KMS = .5;

    public static double probability(
            double[] stateA,
            double[] stateB,
            double ageA,
            double ageB,
            double radiusKm,
            CovarianceModel model) {
        var plane = new EncounterPlane(stateA, stateB);
        return CollisionProbability.foster(
                model.project(plane, stateA, stateB, ageA, ageB), radiusKm);
    }

    /** @param radiusKm of both objects together */
    public static Risk assess(
            double[] stateA,
            double[] stateB,
            double ageA,
            double ageB,
            double radiusKm,
            CovarianceModel model) {
        var plane = new EncounterPlane(stateA, stateB);
        var gaussian = model.project(plane, stateA, stateB, ageA, ageB);
        var principal = gaussian.principal();
        double socratesRatio =
                CovarianceModel.SOCRATES
                        .project(plane, stateA, stateB, 0, 0)
                        .principal()
                        .aspectRatio();
        var max =
                CollisionProbability.maxOverScaleAndOrientation(
                        plane.missKm(), socratesRatio, radiusKm);
        return new Risk(
                plane.missKm(),
                plane.speedKmS(),
                EncounterPlane.crossingAngleDeg(stateA, stateB),
                radiusKm,
                principal.sigmaMajor(),
                principal.sigmaMinor(),
                CollisionProbability.foster(gaussian, radiusKm),
                CollisionProbability.chan(gaussian, radiusKm),
                max.probability(),
                max.scale());
    }
}
