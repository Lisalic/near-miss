package satcol.desktop;

/** The numbers behind the speed controls. */
final class SpeedScale {
    private SpeedScale() {}

    static double speedAt(double position) {
        return round(Math.signum(position) * position * position * end());
    }

    static double positionOf(double speed) {
        return Math.signum(speed) * Math.min(1, Math.sqrt(Math.abs(speed) / end()));
    }

    /** The end of the slider, in m/s. Larger changes can be typed. */
    static double end() {
        return Units.now().sliderEnd;
    }

    /** The smallest step, in m/s. */
    static double step() {
        return 1 / Units.now().stepsPerMps;
    }

    /** The nearest whole step. */
    static double round(double speed) {
        double steps = Units.now().stepsPerMps;
        // Adding zero turns -0 into 0.
        return Math.round(speed * steps) / steps + 0.0;
    }

    /** A typed number; null if it isn't one. In US units "1,600" is a thousand, not a fraction. */
    static Double parse(String text) {
        try {
            String t = text.trim().replace('−', '-');
            if (Units.now() == Units.US && t.matches("[+-]?\\d{1,3}(,\\d{3})+(\\.\\d*)?"))
                t = t.replace(",", "");
            double v = Double.parseDouble(t.replace(',', '.'));
            return Double.isFinite(v) ? v : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
