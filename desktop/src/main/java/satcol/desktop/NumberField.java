package satcol.desktop;

import javafx.beans.property.DoubleProperty;
import javafx.scene.control.TextField;

import java.util.Locale;
import java.util.function.Function;

/** A small text box for a number, kept in step with a property that other controls also use. */
final class NumberField extends TextField {
    /** @param unit how much one in the box is worth in the property, such as 0.01 for cm in m */
    record Scale(double unit, double min, double max, String format, String name) {}

    private final DoubleProperty value;
    private final Function<Units, Scale> scaleOf;
    private Scale scale;

    private NumberField(DoubleProperty value, Function<Units, Scale> scaleOf, String what) {
        this.value = value;
        this.scaleOf = scaleOf;
        getStyleClass().addAll("number-field", "mono-metric");
        setPrefColumnCount(5);
        value.addListener((o, a, b) -> show());
        setOnAction(e -> commit());
        focusedProperty()
                .addListener(
                        (o, was, is) -> {
                            if (!is) commit();
                        });
        accessibleTextProperty()
                .bind(Units.text(() -> what + ", in " + scaleOf.apply(Units.now()).name()));
        Units.CHOSEN.addListener((o, a, b) -> useUnits());
        useUnits();
    }

    /** A distance in km. */
    static NumberField distance(DoubleProperty km, String what) {
        return new NumberField(
                km,
                u -> new Scale(u.limitUnit, u.limitMin, u.limitMax, u.limitFormat, u.limitName),
                what);
    }

    /** A speed change in m/s, never negative. */
    static NumberField speed(DoubleProperty mps, String what) {
        return new NumberField(
                mps,
                u -> new Scale(u.speedUnit, u.speedMin, u.speedMax, u.speedFormat, u.speedName),
                what);
    }

    /** A speed change in m/s, negative for slower. */
    static NumberField signedSpeed(DoubleProperty mps, String what) {
        return new NumberField(
                mps,
                u ->
                        new Scale(
                                u.speedUnit,
                                -u.speedMax,
                                u.speedMax,
                                u.speedFormat.replace("%", "%+"),
                                u.speedName),
                what);
    }

    private void useUnits() {
        scale = scaleOf.apply(Units.now());
        show();
    }

    /** Takes over what was typed; anything that isn't a number is put back as it was. */
    void commit() {
        Double typed = SpeedScale.parse(getText());
        if (typed != null && !getText().equals(text())) {
            double allowed = Math.max(scale.min(), Math.min(scale.max(), typed));
            // As many decimals as the box shows, so that the number used is the one on screen.
            value.set(Double.parseDouble(text(allowed)) * scale.unit() + 0.0);
        }
        show();
    }

    private String text() {
        return text(value.get() / scale.unit());
    }

    private String text(double v) {
        // Zero has no sign.
        return String.format(
                Locale.ROOT, v == 0 ? scale.format().replace("+", "") : scale.format(), v);
    }

    private void show() {
        setText(text());
    }
}
