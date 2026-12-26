package satcol.desktop;

import javafx.beans.property.DoubleProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ProgressBar;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import satcol.plan.GreedyOptimizer;
import satcol.plan.Scenario;
import satcol.propagate.Burn;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.IntFunction;
import java.util.function.Supplier;

/** The "Optimize orbits" window: its settings, progress and results. The work is done elsewhere. */
final class OptimizePane extends StackPane {
    /** Above this distance one fix tends to cause other close approaches. */
    static final double HARD_KM = 1;

    final Button close = new Button(), start = new Button("Start");
    final NumberField limit, max;
    final Button list = new Button("Show in list"), remove = new Button("Remove from plan");
    final VBox results = new VBox(12);
    final ListView<Burn> burns = new ListView<>();

    /** The largest speed change of one satellite, in m/s. */
    final DoubleProperty maxSpeed = new SimpleDoubleProperty(Units.now().sliderEnd);

    private final Label doing = NearMiss.label("", "muted");
    private final Label hard =
            live(
                    () -> "Above " + Units.length(HARD_KM) + " this can take much longer and leave more unsolved, because moving one satellite often brings it close to another.");
    private final ProgressBar bar = new ProgressBar(0);
    private final VBox progress = new VBox(8, doing, bar);

    OptimizePane(
            DoubleProperty limitKm,
            Node closeIcon,
            Runnable onStart,
            Runnable onClose,
            Runnable onList,
            Runnable onRemove,
            IntFunction<String> nameOf) {
        getStyleClass().add("modal-layer");
        close.setGraphic(closeIcon);
        close.setAccessibleText("Close");
        close.getStyleClass().add("window-button");
        close.setOnAction(e -> onClose.run());
        HBox head = line(NearMiss.label("Optimize orbits", "title"), close);
        limit = NumberField.distance(limitKm, "Smallest distance allowed");
        max = NumberField.speed(maxSpeed, "Largest change per satellite");
        Units.CHOSEN.addListener(
                (o, was, is) -> {
                    // A largest change that nobody set stays a round number.
                    if (maxSpeed.get() == was.sliderEnd) maxSpeed.set(is.sliderEnd);
                    redraw.run();
                });
        hard.visibleProperty().bind(limitKm.greaterThan(HARD_KM));
        hard.managedProperty().bind(hard.visibleProperty());
        start.getStyleClass().setAll("button", "btn-primary", "btn-block");
        start.setMaxWidth(Double.MAX_VALUE);
        start.setOnAction(
                e -> {
                    limit.commit();
                    max.commit();
                    onStart.run();
                });
        list.setOnAction(e -> onList.run());
        remove.setOnAction(e -> onRemove.run());
        for (Button b : List.of(list, remove)) {
            b.getStyleClass().setAll("button", "btn-ghost", "btn-block");
            b.setMaxWidth(Double.MAX_VALUE);
            b.setPrefWidth(100);
            HBox.setHgrow(b, Priority.ALWAYS);
        }
        bar.setMaxWidth(Double.MAX_VALUE);
        burns.setCellFactory(
                v ->
                        new ListCell<>() {
                            @Override
                            protected void updateItem(Burn b, boolean empty) {
                                super.updateItem(b, empty);
                                setText(null);
                                if (empty || b == null) {
                                    setGraphic(null);
                                    return;
                                }
                                HBox row =
                                        line(
                                                new HBox(
                                                        8,
                                                        NearMiss.label(
                                                                nameOf.apply(b.noradId())),
                                                        NearMiss.label(
                                                                String.valueOf(b.noradId()),
                                                                "mono-metric",
                                                                "dim")),
                                                NearMiss.label(
                                                        Units.speedChange(b.dvMps()), "mono-metric"));
                                row.setPadding(new Insets(6, 10, 6, 10));
                                setGraphic(row);
                            }
                        });
        burns.setAccessibleText("Speed change of each satellite");
        burns.getStyleClass().add("list-card");
        burns.setPrefHeight(210);
        burns.setMinHeight(80);
        VBox.setVgrow(burns, Priority.ALWAYS);
        VBox.setVgrow(results, Priority.ALWAYS);
        VBox panel =
                new VBox(
                        12,
                        head,
                        card(
                                line(
                                        NearMiss.label("Keep objects apart by at least"),
                                        unit(limit, () -> Units.now().limitName)),
                                line(
                                        NearMiss.label("Largest change per satellite"),
                                        unit(max, () -> Units.now().speedName))),
                        hard,
                        start,
                        progress,
                        results);
        panel.getStyleClass().add("panel-surface");
        panel.setPadding(new Insets(14, 16, 16, 16));
        panel.setMaxWidth(480);
        panel.setMaxHeight(Region.USE_PREF_SIZE);
        setMargin(panel, new Insets(36));
        getChildren().add(panel);
        addEventHandler(MouseEvent.ANY, MouseEvent::consume);
        setOnScroll(e -> e.consume());
        clear();
    }

    /** Draws the results on screen again. */
    private Runnable redraw = () -> {};

    /** Back to how it looks before the first start. */
    void clear() {
        redraw = () -> {};
        running(false);
        results.getChildren().clear();
        shown(results, false);
    }

    void running(boolean on) {
        start.setText(on ? "Cancel" : "Start");
        limit.setDisable(on);
        max.setDisable(on);
        shown(progress, on);
        if (on) shown(results, false);
    }

    void at(String text, double done) {
        doing.setText(text);
        bar.setProgress(done);
    }

    void message(String text) {
        redraw = () -> {};
        running(false);
        results.getChildren().setAll(wrapped(text));
        shown(results, true);
    }

    /** @param planned how many changes were added to the plan */
    void show(GreedyOptimizer.Result r, double limitKm, int planned, String burnAt) {
        running(false);
        redraw = () -> draw(r, limitKm, planned, burnAt);
        redraw.run();
        shown(results, true);
    }

    private void draw(GreedyOptimizer.Result r, double limitKm, int planned, String burnAt) {
        var c = r.change();
        results.getChildren().clear();
        VBox facts =
                card(
                        fact(
                                NearMiss.countLabel(limitKm),
                                NearMiss.fmt(c.before()) + " → " + NearMiss.fmt(c.after())),
                        fact("Changes added to plan", NearMiss.fmt(planned)),
                        fact("Total speed change", Units.totalChange(r.totalMps())));
        String left = leftText(r, c);
        if (!left.isEmpty()) facts.getChildren().add(wrapped(left));
        results.getChildren().add(facts);
        List<Burn> largest =
                r.moves().stream()
                        .map(GreedyOptimizer.Move::burn)
                        .sorted(Comparator.comparingDouble(b -> -Math.abs(b.dvMps())))
                        .toList();
        burns.getItems().setAll(largest);
        burns.refresh();
        if (!largest.isEmpty())
            results.getChildren()
                    .addAll(
                            NearMiss.label(
                                    "SPEED CHANGES, ALL AT " + burnAt.toUpperCase(Locale.ROOT),
                                    "eyebrow"),
                            burns);
        if (planned > 0) results.getChildren().add(new HBox(8, list, remove));
    }

    /** Why approaches are left, such as "Left: 13 where neither object can maneuver." */
    static String leftText(GreedyOptimizer.Result r, Scenario.Change c) {
        var parts = new java.util.ArrayList<String>();
        if (r.immovable() > 0) parts.add(r.immovable() + " where neither object can maneuver");
        if (r.tooSoon() > 0) parts.add(r.tooSoon() + " too soon for a burn to help enough");
        if (r.unsolved() > 0)
            parts.add(r.unsolved() + " where no change up to the limit worked");
        if (parts.isEmpty()) return "";
        return "Left: "
                + String.join(", ", parts)
                + "."
                + (c.created() > 0
                        ? " " + c.created() + " of these " + (c.created() == 1 ? "is" : "are")
                                + " new."
                        : "");
    }

    private static void shown(Node n, boolean on) {
        n.setVisible(on);
        n.setManaged(on);
    }

    private static VBox card(Node... rows) {
        VBox v = new VBox(10, rows);
        v.getStyleClass().add("inset-card");
        return v;
    }

    private static HBox fact(String name, String value) {
        return line(NearMiss.label(name, "muted"), NearMiss.label(value, "mono-metric"));
    }

    private static HBox unit(Node field, Supplier<String> unit) {
        Label l = NearMiss.live(unit, "muted");
        l.setMinWidth(30);
        HBox h = new HBox(8, field, l);
        h.setAlignment(Pos.CENTER_RIGHT);
        return h;
    }

    private static HBox line(Node left, Node right) {
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        HBox h = new HBox(8, left, gap, right);
        h.setAlignment(Pos.CENTER_LEFT);
        return h;
    }

    private static Label wrapped(String text) {
        return wrapping(NearMiss.label(text, "muted"));
    }

    private static Label live(Supplier<String> text) {
        return wrapping(NearMiss.live(text, "muted"));
    }

    private static Label wrapping(Label l) {
        l.setWrapText(true);
        l.setMinHeight(Region.USE_PREF_SIZE);
        return l;
    }
}
