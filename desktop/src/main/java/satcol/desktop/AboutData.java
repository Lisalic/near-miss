package satcol.desktop;

import javafx.animation.PauseTransition;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

import satcol.assessment.Assessment;
import satcol.assessment.ConjunctionEvent;
import satcol.catalog.feed.CatalogService;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;

/** The "About this data" window: a dark layer over the whole app with a panel in the middle. */
final class AboutData extends StackPane {
    record Link(String name, String use, String url) {}

    static final List<Link> LINKS =
            List.of(
                    new Link("CelesTrak", "orbit data", "https://celestrak.org/"),
                    new Link(
                            "CelesTrak SOCRATES",
                            "close approaches used to check the results",
                            "https://celestrak.org/SOCRATES/"),
                    new Link(
                            "Space-Track",
                            "original source of the orbit data, from the US Space Command",
                            "https://www.space-track.org/"),
                    new Link(
                            "Above Us",
                            "Space-Track orbit data, shared under the US Space Command's approval",
                            "https://aboveus.space/"),
                    new Link("Orekit", "orbit calculations", "https://www.orekit.org/"),
                    new Link(
                            "Natural Earth",
                            "map of the Earth, public domain",
                            "https://www.naturalearthdata.com/"),
                    new Link(
                            "NASA Black Marble",
                            "city lights, 2016",
                            "https://blackmarble.gsfc.nasa.gov/"));

    final Button close = new Button(), details = new Button("Technical details");
    final ScrollPane scroll;
    final TextArea technical = new TextArea();
    final VBox panel;
    private final VBox body = new VBox(22);
    private final Runnable onClose;
    private boolean pressedOutside;

    /** @param openLink opens an address and runs the second argument if that fails */
    AboutData(
            Assessment assessment,
            int found,
            ConjunctionEvent selected,
            String technicalText,
            Node closeIcon,
            BiConsumer<String, Runnable> openLink,
            Runnable onClose) {
        this.onClose = onClose;
        getStyleClass().add("modal-layer");
        if (assessment != null && assessment.catalog != null) {
            body.getChildren().add(assessmentSection(assessment, found));
            body.getChildren().add(orbitData(assessment.catalog));
        }
        body.getChildren().add(coverage());
        if (selected != null) body.getChildren().add(selection(selected));
        body.getChildren().add(method());
        VBox keys = section("Keyboard shortcuts");
        for (String[] s : ModelNotes.SHORTCUTS) keys.getChildren().add(fact(s[0], s[1]));
        body.getChildren().add(keys);
        body.getChildren().add(credits(openLink));
        for (Node s : body.getChildren()) putInCard((VBox) s);
        body.getChildren().add(technicalSection(technicalText));
        body.setPadding(new Insets(2, 16, 20, 16));

        scroll = new ScrollPane(body);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setFocusTraversable(false);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        close.setGraphic(closeIcon);
        close.setAccessibleText("Close");
        close.setTooltip(new Tooltip("Close (Esc)"));
        close.getStyleClass().add("window-button");
        close.setOnAction(e -> onClose.run());
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        HBox head = new HBox(NearMiss.label("About this data", "title"), gap, close);
        head.setAlignment(Pos.CENTER_LEFT);
        head.setPadding(new Insets(12, 12, 12, 20));
        panel = new VBox(head, scroll);
        panel.getStyleClass().add("panel-surface");
        panel.setMaxSize(640, 760);
        panel.setMinHeight(0);
        setMargin(panel, new Insets(36));
        getChildren().add(panel);

        // Only a click that both starts and ends outside the panel closes the window.
        addEventHandler(
                MouseEvent.ANY,
                e -> {
                    boolean outside = e.getTarget() == this;
                    if (e.getEventType() == MouseEvent.MOUSE_PRESSED) pressedOutside = outside;
                    else if (e.getEventType() == MouseEvent.MOUSE_CLICKED
                            && outside
                            && pressedOutside) onClose.run();
                    e.consume();
                });
        setOnScroll(e -> e.consume());
    }

    /** Handles a key while the window is open; the app underneath gets none of them. */
    void key(KeyEvent e) {
        Node at = e.getTarget() instanceof Node n ? n : this;
        KeyCode c = e.getCode();
        if (c == KeyCode.ESCAPE) onClose.run();
        else if (c == KeyCode.ENTER && at instanceof javafx.scene.control.ButtonBase b) b.fire();
        else if (at instanceof javafx.scene.control.TextInputControl
                || c == KeyCode.TAB
                || c == KeyCode.SPACE && at instanceof javafx.scene.control.ButtonBase
                || e.isShortcutDown()) return;
        else {
            double page = scroll.getViewportBounds().getHeight(),
                    room = Math.max(1, body.getHeight() - page);
            double by =
                    switch (c) {
                        case UP -> -60;
                        case DOWN -> 60;
                        case PAGE_UP -> -page * .9;
                        case PAGE_DOWN, SPACE -> page * .9;
                        case HOME -> -room;
                        case END -> room;
                        default -> 0;
                    };
            scroll.setVvalue(Math.max(0, Math.min(1, scroll.getVvalue() + by / room)));
        }
        e.consume();
    }

    private static VBox assessmentSection(Assessment a, int found) {
        VBox s = section("This assessment");
        long hours = a.window.toHours();
        s.getChildren()
                .add(
                        fact(
                                "Time period",
                                date(a.windowStart)
                                        + " to "
                                        + date(a.windowEnd())
                                        + " ("
                                        + hours
                                        + " hours)"));
        if (a.status != Assessment.Status.COMPLETE)
            s.getChildren()
                    .add(
                            fact(
                                    "Progress",
                                    (a.status == Assessment.Status.RUNNING
                                                    ? "Still running. Checked "
                                                    : "Stopped early. Checked ")
                                            + (long) (Math.min(a.checkedSec, a.window.toSeconds())
                                                    / 3600)
                                            + " of "
                                            + hours
                                            + " hours"));
        s.getChildren().add(fact("Close approaches found", NearMiss.fmt(found)));
        var t = a.timings;
        int objects = a.catalog.objects();
        if (t == null || t.totalSec() <= 0)
            s.getChildren().add(fact("Objects checked", NearMiss.fmt(objects)));
        else {
            int skipped = t.failedObjects();
            s.getChildren()
                    .addAll(
                            fact(
                                    "Objects checked",
                                    skipped == 0
                                            ? NearMiss.fmt(objects)
                                            : NearMiss.fmt(objects - skipped)
                                                    + " of "
                                                    + NearMiss.fmt(objects)),
                            fact(
                                    "Objects skipped",
                                    skipped == 0
                                            ? "None"
                                            : NearMiss.fmt(skipped)
                                                    + ", because their positions couldn't be calculated"));
        }
        s.getChildren()
                .add(
                        fact(
                                "Search distance",
                                Units.searchDistance()));
        if (t != null && t.totalSec() > 0)
            s.getChildren().add(fact("Time taken", duration(t.totalSec())));
        if (a.status != Assessment.Status.COMPLETE)
            s.getChildren()
                    .add(text("These results don't cover the rest of the time period."));
        return s;
    }

    private static VBox orbitData(Assessment.CatalogSummary c) {
        VBox s = section("Orbit data");
        var main = c.sources().getFirst();
        String provider = main.name().replaceFirst(" GP$", "");
        s.getChildren()
                .addAll(
                        fact("Source", provider),
                        fact(
                                "Snapshot time",
                                main.publishedAt() == null
                                        ? "Not given"
                                        : date(main.publishedAt())),
                        fact(
                                "Downloaded",
                                main.downloadedAt() == null
                                        ? "Not recorded"
                                        : date(main.downloadedAt())));
        String[][] bands = {
            {"≤1 d", "Up to 1 day old"},
            {"1–3 d", "1–3 days old"},
            {"3–7 d", "3–7 days old"},
            {">7 d", "Over 7 days old"}
        };
        Label ages = NearMiss.label("Data age at the start of the time period", "emphasis");
        VBox.setMargin(ages, new Insets(8, 0, 0, 0));
        s.getChildren().add(ages);
        for (String[] b : bands) {
            Integer n = c.ageBands().get(b[0]);
            s.getChildren().add(fact(b[1], NearMiss.fmt(n == null ? 0 : n) + " objects"));
        }
        if (main.retryAt() != null || "FAILED".equals(main.status()))
            s.getChildren()
                    .add(
                            text(
                                    "The orbit data couldn't be updated for this assessment, so it used the last snapshot already on this computer."));
        s.getChildren().add(text(aboveUs(c)));
        s.getChildren()
                .add(
                        text(
                                "The snapshot time is when "
                                        + provider
                                        + " says its data was current. Data for individual objects can be older."));
        return s;
    }

    /** One line about the second source, which only fills gaps left by the first. */
    static String aboveUs(Assessment.CatalogSummary c) {
        CatalogService.Source s = c.sources().size() < 2 ? null : c.sources().get(1);
        if (s == null) return "Above Us: not used.";
        boolean failed = "FAILED".equals(s.status()) || s.retryAt() != null;
        if (c.supplementAdded() > 0)
            return "Above Us: used for "
                    + NearMiss.fmt(c.supplementAdded())
                    + " objects missing from CelesTrak's data"
                    + (failed ? ". It couldn't be updated, so an earlier download was used." : ".");
        if (c.supplementExcludedByAge() > 0
                || s.message() != null && s.message().startsWith("stale"))
            return "Above Us: not used, its data was too old.";
        if (failed) return "Above Us: not used, its data couldn't be downloaded.";
        return "Above Us: not used, it had no objects to add.";
    }

    private static VBox coverage() {
        VBox s = section("What's covered");
        s.getChildren()
                .addAll(
                        text(
                                "CelesTrak doesn't publish every object in orbit in its public groups, so some are missing here. Close approaches with a missing object can't be found."),
                        fact("Payloads", "87%"),
                        fact("Rocket bodies", "20%"),
                        fact("Debris", "24%"),
                        text(
                                "Share of the tracked objects in orbit that these groups include. Measured on 16 Dec 2026, not from this assessment."));
        return s;
    }

    private static VBox selection(ConjunctionEvent e) {
        VBox s = section("Selected close approach");
        String[] names = names(e);
        for (int i = 0; i < 2; i++) {
            double days = i == 0 ? e.elementAgeDaysA() : e.elementAgeDaysB();
            double[] sigma = e.covariance().sigmas(days);
            Label name = NearMiss.label(names[i], "emphasis");
            name.setWrapText(true);
            if (i == 1) VBox.setMargin(name, new Insets(8, 0, 0, 0));
            s.getChildren()
                    .addAll(
                            name,
                            fact(
                                    "Assumed uncertainty",
                                    String.format(
                                            Locale.ROOT,
                                            "%s up or down, %s along its path, %s sideways",
                                            Units.length(sigma[0]),
                                            Units.length(sigma[1]),
                                            Units.length(sigma[2]))),
                            fact(
                                    "Orbit data age",
                                    String.format(Locale.ROOT, "%.1f days", Math.abs(days))));
        }
        Label both = NearMiss.label("Both objects", "emphasis");
        VBox.setMargin(both, new Insets(8, 0, 0, 0));
        s.getChildren()
                .addAll(
                        both,
                        fact(
                                "Combined radius",
                                Units.length(e.radiusKm()) + ", assumed"),
                        text(
                                "The uncertainty is assumed, not measured. In each direction, an object is expected to be within that distance of its calculated position about two-thirds of the time. Ages are at the closest approach."));
        if (!e.previewable())
            s.getChildren().add(text("A maneuver can't be simulated for this orbit."));
        return s;
    }

    /** Both names, with catalog numbers when the names alone can't tell the objects apart. */
    static String[] names(ConjunctionEvent e) {
        if (!e.primary().equals(e.secondary()))
            return new String[] {e.primary(), e.secondary()};
        return new String[] {
            e.primary() + " (NORAD " + e.noradA() + ")", e.secondary() + " (NORAD " + e.noradB() + ")"
        };
    }

    private static VBox method() {
        VBox s = section("How it works");
        String[][] parts = {
            {
                "Collision probability",
                "This estimates the chance that two objects hit each other, from where their orbits bring them closest. "
                        + "Public orbit data includes neither its own uncertainty nor object sizes, so the app assumes both; use the result to rank close approaches, not as a verified risk. "
                        + "When two objects pass at less than "
                        + Units.slowPass()
                        + " the method may not hold, and the probability is shown as unknown."
            },
            {
                "Simulated maneuver",
                "One of the objects speeds up or slows down a little, 1 to 6 of its own orbits before the close approach, and the result is calculated again with the same assumed uncertainties. "
                        + "The numbers beside the sliders ignore drag, Earth's uneven gravity and burn errors. Simulate includes drag and uneven gravity, and checks the new path against every object. "
                        + "A burn can make the probability higher. Once a change is in your plan, all close approaches of that satellite are calculated again, and the lists show the new results; your plan stays on this computer and nothing is sent to any spacecraft."
            },
            {
                "Optimize orbits",
                "Fixes the closest approach first: it tries small speed changes for either object, smallest first, and keeps the first one that works without bringing another known approach too close. Then it goes on to the next. "
                        + "At the end every satellite that moved is checked against all objects, and new close approaches are fixed the same way. "
                        + "Each satellite changes speed once, 30 minutes into the assessed period. The changes are added to your plan and replace those from an earlier run; plans you made yourself stay as they are. The method is simple, so a smaller total change may exist. "
                        + "Satellites on CelesTrak's active list are assumed to have thrusters, which isn't true for all of them."
            },
            {
                "3D view",
                "The globe shows the Earth, with day and night, at the time on the timeline. "
                        + "The orbits are simplified: they match the calculated positions at the closest approach and are less exact further away from it. "
                        + "Dots and markers are not to scale, and the city lights are from 2016."
            },
            {
                "How results were checked",
                "The probability calculation matches a NASA reference case to within 2.88 parts per million. "
                        + "Of 14,811 close approaches listed by CelesTrak SOCRATES on 26 Dec 2026, the app found 14,805; half of the miss distances differed by "
                        + Units.pick("1.4 ft", "0.43 m")
                        + " or less, and 99.3% by no more than "
                        + Units.pick("33 ft", "10 m")
                        + ". "
                        + "Real operations also need measured uncertainties, object sizes and orbit data from the satellites' operators."
            }
        };
        for (String[] p : parts)
            s.getChildren().add(new VBox(5, NearMiss.label(p[0], "emphasis"), text(p[1])));
        s.setSpacing(16);
        return s;
    }

    private VBox credits(BiConsumer<String, Runnable> openLink) {
        VBox s = section("Sources and credits");
        TextField address = new TextField();
        address.setEditable(false);
        address.setAccessibleText("Address to copy");
        VBox failed =
                new VBox(6, text("The browser couldn't be opened. Copy this address:"), address);
        failed.setVisible(false);
        failed.setManaged(false);
        for (Link l : LINKS) {
            Hyperlink h = new Hyperlink(l.name());
            h.getStyleClass().add("text-link");
            h.setTooltip(new Tooltip(l.url()));
            h.setMinWidth(Region.USE_PREF_SIZE);
            h.setOnAction(
                    e -> {
                        failed.setVisible(false);
                        failed.setManaged(false);
                        openLink.accept(
                                l.url(),
                                () -> {
                                    address.setText(l.url());
                                    failed.setVisible(true);
                                    failed.setManaged(true);
                                    reveal(failed);
                                    address.requestFocus();
                                    address.selectAll();
                                });
                    });
            StackPane name = new StackPane(h);
            name.setAlignment(Pos.TOP_LEFT);
            // The link's own padding sticks out, so that its text lines up with the rows above.
            name.setMinWidth(LABEL_WIDTH);
            name.setTranslateX(-5);
            HBox row = new HBox(14, name, text(l.use()));
            row.setAlignment(Pos.CENTER_LEFT);
            HBox.setHgrow(row.getChildren().get(1), Priority.ALWAYS);
            s.getChildren().add(row);
        }
        s.getChildren()
                .addAll(
                        failed,
                        text(
                                "City lights: NASA Black Marble 2016, from the Suomi NPP satellite. NASA doesn't endorse this app."));
        return s;
    }

    /** Scrolls down as far as needed to show something in the text. */
    private void reveal(Node n) {
        applyCss();
        layout();
        double page = scroll.getViewportBounds().getHeight(),
                room = body.getHeight() - page,
                end = body.sceneToLocal(n.localToScene(n.getBoundsInLocal())).getMaxY() + 20;
        if (room > 0 && end > scroll.getVvalue() * room + page)
            scroll.setVvalue(Math.min(1, (end - page) / room));
    }

    private VBox technicalSection(String value) {
        technical.setText(value);
        technical.setEditable(false);
        technical.setWrapText(true);
        technical.setPrefRowCount(18);
        technical.setAccessibleText("Technical details");
        Button copy = new Button("Copy");
        copy.getStyleClass().add("btn-ghost");
        PauseTransition reset = new PauseTransition(Duration.seconds(2));
        reset.setOnFinished(e -> copy.setText("Copy"));
        copy.setMinWidth(70);
        copy.setOnAction(
                e -> {
                    ClipboardContent content = new ClipboardContent();
                    content.putString(value);
                    copy.setText(
                            Clipboard.getSystemClipboard().setContent(content)
                                    ? "Copied"
                                    : "Not copied");
                    reset.playFromStart();
                });
        HBox tools = new HBox(copy);
        tools.setAlignment(Pos.CENTER_RIGHT);
        VBox inside = new VBox(10, tools, technical);
        inside.setVisible(false);
        inside.setManaged(false);
        details.getStyleClass().add("disclosure");
        details.setGraphic(NearMiss.icon("M6 3l5 5-5 5"));
        details.setTranslateX(-7);
        details.setOnAction(
                e -> {
                    boolean open = !inside.isVisible();
                    inside.setVisible(open);
                    inside.setManaged(open);
                    details.setGraphic(
                            NearMiss.icon(open ? "M3 6l5 5 5-5" : "M6 3l5 5-5 5"));
                    details.setAccessibleText(
                            "Technical details, " + (open ? "shown" : "hidden"));
                    if (open) {
                        applyCss();
                        layout();
                        scroll.setVvalue(1);
                    }
                });
        details.setAccessibleText("Technical details, hidden");
        return new VBox(8, details, inside);
    }

    private static final double LABEL_WIDTH = 160;

    /** Moves everything below the heading of a section into a card. */
    private static void putInCard(VBox section) {
        var children = section.getChildren();
        Node heading = children.getFirst();
        VBox card = new VBox(section.getSpacing());
        card.getStyleClass().add("inset-card");
        children.remove(heading);
        card.getChildren().setAll(List.copyOf(children));
        children.setAll(heading, card);
        section.setSpacing(8);
        VBox.setMargin(heading, new Insets(0, 0, 0, 4));
    }

    private static VBox section(String title) {
        return new VBox(9, NearMiss.label(title, "section-title"));
    }

    private static HBox fact(String name, String value) {
        Label n = NearMiss.label(name, "muted"), v = NearMiss.label(value);
        n.setMinWidth(LABEL_WIDTH);
        n.setMaxWidth(LABEL_WIDTH);
        if (value.matches(".*\\d.*")) v.getStyleClass().add("mono-metric");
        v.setWrapText(true);
        v.setMinHeight(Region.USE_PREF_SIZE);
        HBox row = new HBox(14, n, v);
        row.setAlignment(Pos.TOP_LEFT);
        return row;
    }

    private static Label text(String value) {
        Label l = NearMiss.label(value, "prose");
        l.setWrapText(true);
        l.setMinHeight(Region.USE_PREF_SIZE);
        return l;
    }

    static String date(Instant t) {
        return DateTimeFormatter.ofPattern("d MMM uuuu, HH:mm 'UTC'", Locale.ROOT)
                .withZone(ZoneOffset.UTC)
                .format(t);
    }

    static String duration(double seconds) {
        long s = Math.round(seconds);
        if (s < 60) return s + (s == 1 ? " second" : " seconds");
        return s / 60 + " min " + s % 60 + " s";
    }
}
