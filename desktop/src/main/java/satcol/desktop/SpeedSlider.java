package satcol.desktop;

import javafx.beans.property.DoubleProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.scene.control.Slider;

/** Slower to the left, faster to the right, with a finer scale near the middle. */
final class SpeedSlider extends Slider {
    /** The speed change in m/s, which can be beyond the ends of the slider. */
    final DoubleProperty speed = new SimpleDoubleProperty();

    private boolean following;

    SpeedSlider() {
        super(-1, 1, 0);
        valueProperty()
                .addListener(
                        (o, a, b) -> {
                            if (!following) speed.set(SpeedScale.speedAt(b.doubleValue()));
                        });
        speed.addListener((o, a, b) -> follow());
        Units.CHOSEN.addListener((o, a, b) -> follow());
    }

    private void follow() {
        following = true;
        // While dragging, the thumb stays under the pointer.
        if (!isValueChanging()) setValue(SpeedScale.positionOf(speed.get()));
        following = false;
    }

    /** The arrow keys move by the smallest step, wherever the thumb is. */
    @Override
    public void increment() {
        speed.set(Math.max(speed.get(), Math.min(SpeedScale.end(), SpeedScale.round(speed.get() + SpeedScale.step()))));
    }

    @Override
    public void decrement() {
        speed.set(Math.min(speed.get(), Math.max(-SpeedScale.end(), SpeedScale.round(speed.get() - SpeedScale.step()))));
    }
}
