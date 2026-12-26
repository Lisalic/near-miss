package satcol.desktop;

import javafx.beans.binding.Bindings;
import javafx.beans.binding.StringBinding;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.function.Supplier;

/** The units on screen. Calculations and files always use km and m/s. */
enum Units {
    US(1 / 3280.839895, "ft", "%.0f", 165, 9840, 1600, .0254, "in/s", "%.2f", .04, 98.4, 8, .05),
    METRIC(1, "km", "%.2f", .05, 3, .5, .01, "cm/s", "%.1f", .1, 250, 20, .1);

    /** The units in use; US unless the user chose metric. */
    static final ObjectProperty<Units> CHOSEN = new SimpleObjectProperty<>(US);

    private static final double FT_PER_KM = 3280.839895, MI_PER_KM = 1 / 1.609344;

    /** A distance typed by the user: how much one is in km, and the numbers allowed. */
    final double limitUnit, limitMin, limitMax;

    final String limitName, limitFormat;

    /** The distance to keep, in km, before the user sets one. */
    final double limitKm;

    /** A speed change: how much one is in m/s, and the numbers allowed. */
    final double speedUnit, speedMin, speedMax;

    final String speedName, speedFormat;

    /** The end of the speed slider and the largest change before the user sets one, in m/s. */
    final double sliderEnd;

    /** How many of the slider's smallest steps make 1 m/s. */
    final double stepsPerMps;

    Units(
            double limitUnit,
            String limitName,
            String limitFormat,
            double limitMin,
            double limitMax,
            double limit,
            double speedUnit,
            String speedName,
            String speedFormat,
            double speedMin,
            double speedMax,
            double sliderEnd,
            double step) {
        this.limitUnit = limitUnit;
        this.limitName = limitName;
        this.limitFormat = limitFormat;
        this.limitMin = limitMin;
        this.limitMax = limitMax;
        this.limitKm = limit * limitUnit;
        this.speedUnit = speedUnit;
        this.speedName = speedName;
        this.speedFormat = speedFormat;
        this.speedMin = speedMin;
        this.speedMax = speedMax;
        this.sliderEnd = sliderEnd * speedUnit;
        this.stepsPerMps = 1 / (step * speedUnit);
    }

    static Units now() {
        return CHOSEN.get();
    }

    private static boolean us() {
        return now() == US;
    }

    /** Text that is worked out again when the units change. */
    static StringBinding text(Supplier<String> text) {
        return Bindings.createStringBinding(text::get, CHOSEN);
    }

    /** One of two texts, for sentences with a fixed value in them. */
    static String pick(String us, String metric) {
        return us() ? us : metric;
    }

    private static String format(String format, Object... values) {
        return String.format(Locale.ROOT, format, values);
    }

    /** A distance between objects: feet below a mile, meters below a kilometer. */
    static String distance(double km) {
        if (!us()) return km < 1 ? format("%.0f m", km * 1000) : format("%.2f km", km);
        double miles = km * MI_PER_KM;
        return miles < 1 ? format("%,.0f ft", km * FT_PER_KM) : format("%.2f mi", miles);
    }

    /** A distance along one direction, with its sign. */
    static String signed(double km) {
        return us() ? format("%+,.1f ft", km * FT_PER_KM) : format("%+.1f m", km * 1000);
    }

    /** A length in whole feet or meters. */
    static String length(double km) {
        return us() ? format("%,.0f ft", km * FT_PER_KM) : format("%,.0f m", km * 1000);
    }

    /** How fast two objects pass each other. */
    static String passing(double kmPerSec) {
        return us()
                ? format("%,.0f mph", kmPerSec * MI_PER_KM * 3600)
                : format("%.2f km/s", kmPerSec);
    }

    /** A speed change such as "+0.47 in/s". */
    static String speedChange(double mps) {
        Units u = now();
        return format(u.speedFormat.replace("%", "%+") + " " + u.speedName, mps / u.speedUnit);
    }

    static String totalChange(double mps) {
        return us() ? format("%.2f ft/s", mps / .3048) : format("%.2f m/s", mps);
    }

    /** The limit for close approaches, such as "1,600 ft" or "0.5 km". */
    static String limit(double km) {
        if (us()) return length(km);
        return java.math.BigDecimal.valueOf(Math.round(km * 100), 2)
                        .stripTrailingZeros()
                        .toPlainString()
                + " km";
    }

    /** How far apart objects can be and still be listed. */
    static String searchDistance() {
        return pick("3.1 miles", "5 km");
    }

    /** The relative speed below which no collision probability is given. */
    static String slowPass() {
        return pick("1,120 mph", "0.5 km/s");
    }

    /** Reads the choice; anything but a clear "metric" means US. */
    static Units read(Path file) {
        try {
            return Files.readString(file).strip().equals("units=metric") ? METRIC : US;
        } catch (IOException ex) {
            return US;
        }
    }

    void write(Path file) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        Files.writeString(file, "units=" + name().toLowerCase(Locale.ROOT) + "\n");
    }
}
