package satcol.assessment;

import satcol.plan.Maneuverability;
import satcol.risk.CovarianceModel;
import satcol.risk.ManeuverPreview;
import satcol.risk.Risk;
import satcol.risk.TwoBody;
import satcol.util.Sha256;
import satcol.util.StateVectors;

import java.time.Instant;
import java.util.Arrays;

/** A close approach with its risk, as the app lists it. Two events are only equal if identical. */
public final class ConjunctionEvent {
    public enum Tier {
        NOMINAL,
        WATCH,
        CRITICAL,
        UNKNOWN;

        /** @param pc null if unknown */
        public static Tier of(Double pc) {
            if (pc == null) return UNKNOWN;
            if (!(pc >= 0 && pc <= 1)) throw new IllegalArgumentException("Invalid probability");
            if (pc >= 1e-4) return CRITICAL;
            return pc >= 1e-5 ? WATCH : NOMINAL;
        }
    }

    /** @param state in TEME, km and km/s */
    public record Body(String name, int noradId, double[] state, double elementAgeDays) {}

    /** The size of both objects together, and how accurate their positions are taken to be. */
    public record RiskAssumptions(double radiusKm, CovarianceModel covariance) {
        public static final RiskAssumptions DEFAULT =
                new RiskAssumptions(.01, CovarianceModel.TLE_DEFAULT);
    }

    private final String id, provenance;
    private final Body first, second;
    private final Instant tca;
    private final RiskAssumptions assumptions;
    private final double missKm, speedKmS;
    private final boolean previewable;
    private final Double pc;
    private final Tier tier;

    private String planKey;

    private ConjunctionEvent(
            String id,
            Body first,
            Body second,
            Instant tca,
            RiskAssumptions assumptions,
            String provenance,
            Double knownPc,
            boolean isPcKnown) {
        if (id == null
                || id.isBlank()
                || first.name == null
                || second.name == null
                || tca == null
                || first.noradId <= 0
                || second.noradId <= 0
                || first.noradId == second.noradId)
            throw new IllegalArgumentException("Invalid event identity");
        StateVectors.requireFinite(first.state);
        StateVectors.requireFinite(second.state);
        if (!(assumptions.radiusKm > 0 && Double.isFinite(assumptions.radiusKm))
                || assumptions.covariance == null
                || !Double.isFinite(first.elementAgeDays)
                || !Double.isFinite(second.elementAgeDays))
            throw new IllegalArgumentException("Invalid event risk assumptions");
        this.id = id;
        this.first = first;
        this.second = second;
        this.tca = tca;
        this.assumptions = assumptions;
        this.provenance = provenance;
        missKm = StateVectors.distance(first.state, second.state);
        speedKmS = StateVectors.relativeSpeed(first.state, second.state);
        previewable = isOrbit(first.state) && isOrbit(second.state);
        // Checks a known probability even if it isn't used.
        Tier.of(knownPc);
        if (speedKmS < Risk.SLOW_KMS) pc = null;
        else pc = isPcKnown ? knownPc : probability();
        tier = Tier.of(pc);
    }

    /** An event whose probability is calculated here. */
    public static ConjunctionEvent assess(
            String id,
            Body first,
            Body second,
            Instant tca,
            RiskAssumptions assumptions,
            String provenance) {
        return new ConjunctionEvent(
                id, first, second, tca, assumptions, provenance, null, false);
    }

    /** An event from a file, with the probability that was calculated then; null if unknown. */
    public static ConjunctionEvent restore(
            String id, Body first, Body second, Instant tca, Double pc, String provenance) {
        return new ConjunctionEvent(
                id, first, second, tca, RiskAssumptions.DEFAULT, provenance, pc, true);
    }

    private Double probability() {
        try {
            double p =
                    Risk.probability(
                            first.state,
                            second.state,
                            first.elementAgeDays,
                            second.elementAgeDays,
                            assumptions.radiusKm,
                            assumptions.covariance);
            return Double.isFinite(p) ? p : null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static boolean isOrbit(double[] state) {
        try {
            TwoBody.requireOrbit(state);
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    public String id() {
        return id;
    }

    public Body body(boolean ofSecond) {
        return ofSecond ? second : first;
    }

    public String primary() {
        return first.name;
    }

    public String secondary() {
        return second.name;
    }

    public int noradA() {
        return first.noradId;
    }

    public int noradB() {
        return second.noradId;
    }

    public double[] stateA() {
        return first.state.clone();
    }

    public double[] stateB() {
        return second.state.clone();
    }

    public double elementAgeDaysA() {
        return first.elementAgeDays;
    }

    public double elementAgeDaysB() {
        return second.elementAgeDays;
    }

    public Instant tca() {
        return tca;
    }

    public RiskAssumptions assumptions() {
        return assumptions;
    }

    public double radiusKm() {
        return assumptions.radiusKm;
    }

    public CovarianceModel covariance() {
        return assumptions.covariance;
    }

    public String frame() {
        return "TEME";
    }

    public String provenance() {
        return provenance;
    }

    public double missKm() {
        return missKm;
    }

    public double speedKmS() {
        return speedKmS;
    }

    /** The probability of a collision; null for a slow approach, where it means little. */
    public Double pc() {
        return pc;
    }

    public Tier tier() {
        return tier;
    }

    /** Whether {@link #preview} can work: both objects must be in orbits around the Earth. */
    public boolean previewable() {
        return previewable;
    }

    /** The second object as seen from the first, along its R, T and N axes, in km. */
    public double[] rtnKm() {
        return TwoBody.rtnOffset(first.state, second.state);
    }

    /** What a burn {@code leadOrbits} orbits before the close approach would change. */
    public ManeuverPreview preview(double dvMps, double leadOrbits, boolean secondMoves) {
        var encounter =
                new ManeuverPreview.Encounter(
                        first.state,
                        second.state,
                        first.elementAgeDays,
                        second.elementAgeDays,
                        assumptions.radiusKm,
                        assumptions.covariance);
        return secondMoves
                ? ManeuverPreview.ofSecond(encounter, dvMps, leadOrbits)
                : ManeuverPreview.ofFirst(encounter, dvMps, leadOrbits);
    }

    /** Goes by the name alone; {@link satcol.plan.Scenario} knows more. */
    public boolean canMove(boolean ofSecond) {
        return Maneuverability.cannotMove(body(ofSecond).name) == null;
    }

    /** The key of saved plans: a change to its format would lose them. */
    public String planKey() {
        if (planKey == null) planKey = id + "-" + Sha256.hex(identity()).substring(0, 16);
        return planKey;
    }

    private String identity() {
        return String.join(
                "|",
                "two-body-v1",
                id,
                tca.toString(),
                Arrays.toString(first.state),
                Arrays.toString(second.state),
                Double.toString(assumptions.radiusKm),
                Double.toString(first.elementAgeDays),
                Double.toString(second.elementAgeDays),
                Arrays.toString(assumptions.covariance.sigmas(first.elementAgeDays)),
                Arrays.toString(assumptions.covariance.sigmas(second.elementAgeDays)));
    }

    @Override
    public String toString() {
        return id + " " + primary() + " vs " + secondary();
    }
}
