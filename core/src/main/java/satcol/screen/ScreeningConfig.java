package satcol.screen;

/** Only the first two values change what is found; the others trade time for memory. */
public record ScreeningConfig(
        double durationSec,
        double thresholdKm,
        double stepSec,
        double sampleSec,
        double blockSec,
        double cellFactor,
        boolean useGrid) {

    public ScreeningConfig {
        requirePositive(durationSec, "durationSec");
        requirePositive(thresholdKm, "thresholdKm");
        requirePositive(stepSec, "stepSec");
        requirePositive(sampleSec, "sampleSec");
        requirePositive(blockSec, "blockSec");
        if (!Double.isFinite(cellFactor) || cellFactor < 1)
            throw new IllegalArgumentException("cellFactor must be finite and >= 1");
        if (durationSec / stepSec >= SampleKey.LIMIT - 1)
            throw new IllegalArgumentException("too many steps; raise the step");
    }

    private static void requirePositive(double value, String name) {
        if (!Double.isFinite(value) || value <= 0)
            throw new IllegalArgumentException(name + " must be finite and > 0");
    }

    public static ScreeningConfig defaults(double days) {
        return new ScreeningConfig(days * 86400, 5, 10, 60, 4 * 3600, 2, true);
    }

    public ScreeningConfig withGrid(boolean on) {
        return new ScreeningConfig(
                durationSec, thresholdKm, stepSec, sampleSec, blockSec, cellFactor, on);
    }

    public ScreeningConfig withStep(double sec) {
        return new ScreeningConfig(
                durationSec, thresholdKm, sec, sampleSec, blockSec, cellFactor, useGrid);
    }

    public ScreeningConfig withBlock(double sec) {
        return new ScreeningConfig(
                durationSec, thresholdKm, stepSec, sampleSec, sec, cellFactor, useGrid);
    }

    public ScreeningConfig withCellFactor(double factor) {
        return new ScreeningConfig(
                durationSec, thresholdKm, stepSec, sampleSec, blockSec, factor, useGrid);
    }

    public ScreeningConfig withThreshold(double km) {
        return new ScreeningConfig(
                durationSec, km, stepSec, sampleSec, blockSec, cellFactor, useGrid);
    }
}
