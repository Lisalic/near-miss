package satcol.desktop;

import javafx.animation.*;
import javafx.application.*;
import javafx.beans.binding.Bindings;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.collections.transformation.SortedList;
import javafx.geometry.*;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.control.skin.VirtualFlow;
import javafx.scene.input.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.Line;
import javafx.scene.shape.SVGPath;
import javafx.scene.text.Font;
import javafx.scene.text.Text;
import javafx.scene.text.TextAlignment;
import javafx.stage.*;
import javafx.util.Duration;

import satcol.assessment.AssessedScenario;
import satcol.assessment.Assessment;
import satcol.assessment.AssessmentCsv;
import satcol.assessment.AssessmentRunner;
import satcol.assessment.AssessmentStore;
import satcol.assessment.CarriedPlans;
import satcol.assessment.ConjunctionEvent;
import satcol.assessment.PlanStore;
import satcol.assessment.PlannedChanges;
import satcol.assessment.RunMetricsLog;
import satcol.catalog.feed.CatalogService;
import satcol.catalog.feed.HttpTransport;
import satcol.plan.Approach;
import satcol.plan.GreedyOptimizer;
import satcol.plan.Maneuverability;
import satcol.plan.Scenario;
import satcol.propagate.Burn;
import satcol.risk.ManeuverPreview;
import satcol.risk.TwoBody;
import satcol.screen.ObjectPair;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

public final class NearMiss extends Application {
    enum Sort {
        PROBABILITY("Probability"),
        MISS("Miss distance"),
        TIME("Time");
        final String label;

        Sort(String l) {
            label = l;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    enum Window {
        ALL("All times", 0),
        H6("Within 6 h", 6),
        H12("Within 12 h", 12);
        final String label;
        final int hours;

        Window(String l, int h) {
            label = l;
            hours = h;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    static final String NO_DATA = "No orbit data yet";

    /** Each a family of its own; see tools/build_fonts.py. */
    private static final List<String> FONTS =
            List.of("Inter", "InterMedium", "InterSemiBold", "InterDisplay", "InterCaps", "JetBrainsMono");

    /** Space around everything that floats over the globe, and the height of the timeline. */
    private static final double MARGIN = 24, TIMELINE_H = 42;

    private final Path folder = DataFolder.find();
    private final ExecutorService previewWorker =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "maneuver-preview");
                        t.setDaemon(true);
                        return t;
                    });
    final ListView<ConjunctionEvent> queue = new ApproachList();
    final ObservableList<ConjunctionEvent> catalogEvents = FXCollections.observableArrayList();
    private final Map<String, ConjunctionEvent> catalogById = new HashMap<>();
    private FilteredList<ConjunctionEvent> filtered;
    SortedList<ConjunctionEvent> sorted;
    private final ToggleGroup filters = new ToggleGroup();
    final ToggleButton all = new ToggleButton("All"),
            critical = new ToggleButton("Critical"),
            watch = new ToggleButton("Watch"),
            unknown = new ToggleButton("Unknown"),
            queued = new ToggleButton("Changes");
    final Label dataTime = label(NO_DATA, "data-time"),
            clock = label("", "mono-metric", "dim");
    private final Region clockRule = barRule();
    final Label viewportTitle = label("", "heading"),
            viewportMeta = label("", "mono-metric", "muted"),
            noradIds = label("", "mono-metric", "muted"),
            orbitPrimary = label("", "mono-metric"),
            orbitSecondary = label("", "mono-metric", "muted");
    final SpeedSlider dv = new SpeedSlider();

    final Slider time = new Slider(-43200, 21600, 0), lead = new Slider(-6, -1, -3);

    /** The time of the burn, in orbits before the close approach; the slider has whole orbits. */
    final javafx.beans.property.DoubleProperty burnLead =
            new javafx.beans.property.SimpleDoubleProperty(3);

    private boolean leadFollowing;

    final NumberField dvField =
            NumberField.signedSpeed(dv.speed, "Speed change, negative for slower");

    /** Approaches closer than this count as too close when simulating and optimizing. */
    final javafx.beans.property.DoubleProperty limitKm =
            new javafx.beans.property.SimpleDoubleProperty(Units.now().limitKm);

    final NumberField limitField =
            NumberField.distance(limitKm, "Count approaches closer than");
    final Label timeText = label("TCA +00:00:00", "mono-metric"),
            leadText = label("3 orbits before", "mono-metric"),
            postPc = label("—", "mono-metric"),
            postMiss = label("—", "mono-metric"),
            postShift = label("—", "mono-metric");
    final Button play = new Button(),
            queueBurn = new Button("Add to plan"),
            simulateButton = new Button("Simulate"),
            optimizeButton = new Button("Optimize orbits"),
            removePlan = new Button("Remove from plan"),
            runButton = new Button("Run assessment"),
            export = new Button("Export assessment ↗");
    final MenuButton windowMenu = new MenuButton("Next 24 h");
    final Label status = label("", "muted");
    private Label optimizedNote = new Label();
    private final ProgressBar progress = new ProgressBar(0);
    final TextField search = new TextField();
    final ComboBox<Sort> sortBox = new ComboBox<>(FXCollections.observableArrayList(Sort.values()));
    final ComboBox<Window> timeBox =
            new ComboBox<>(FXCollections.observableArrayList(Window.values()));
    private final Line primaryKey = new Line(0, 0, 16, 0), secondaryKey = new Line(0, 0, 16, 0);
    final VBox inspector = new VBox(12),
            queuePane = new VBox(),
            inspectorBody = new VBox(12),
            legend = new VBox(8),
            messages = new VBox(8);
    HBox timelineBox;
    HBox topBar, filterTabs, brand;
    private final HBox windowButtons = new HBox(2);
    private Button focusButton;
    private Button aboutButton;

    /** The open "About this data" window; null when closed. */
    AboutData about;

    private OptimizePane optimizer;
    private final StackPane optimizeBox = new StackPane(optimizeButton);

    /** The results on screen with their orbit data; null until loaded or if that data is gone. */
    Scenario scenario;

    private Map<Approach, ConjunctionEvent> eventOf = Map.of();

    private String scenarioKey = "", scenarioProblem = "";

    /** What the plan does to the close approaches. {@link #catalogEvents} holds both versions. */
    PlannedChanges changes = PlannedChanges.NONE;

    /** Set to stop working out {@link #changes}; null when they are up to date. */
    java.util.concurrent.atomic.AtomicBoolean reevaluating;

    /** The entry of the list that is open; {@link #selected} is the same without its own plan. */
    private ConjunctionEvent row;

    /** The assessment's own version of approaches worked out with other plans. */
    private final Map<ConjunctionEvent, ConjunctionEvent> withOthers = new HashMap<>();

    private List<Burn> othersKnown = List.of();
    private final VBox facts = new VBox(12);

    /** Set to stop the simulation or optimization that is running; null when none is. */
    private java.util.concurrent.atomic.AtomicBoolean simulating, optimizing;

    /** Close approaches with the rest of the plan, and with the plan on screen as well. */
    private record Checked(Choice choice, List<Approach> before, List<Approach> after, int others) {}

    private Checked checked;
    private final VBox checkedBox = new VBox(9);

    /** Which object the simulated maneuver moves. */
    final ToggleGroup mover = new ToggleGroup();

    final ToggleButton moveFirst = new ToggleButton(), moveSecond = new ToggleButton();

    /** A maneuver as set with the controls. */
    record Choice(ConjunctionEvent event, double dv, double lead, boolean second) {}

    /** The maneuver whose results are on screen, and one waiting to be calculated. */
    private Choice shown, wanted;

    private boolean calculating;
    private StackPane shell;

    /** The open help pop-up with the layer that catches clicks outside it; null when closed. */
    private Pane popup;

    private Node popupSource;
    final HBox cameraTools = new HBox(4);
    final StackPane dock = new StackPane(), center = new StackPane();
    private final ConcurrentLinkedQueue<Object> pending = new ConcurrentLinkedQueue<>();
    OrbitalView orbital;
    ConjunctionEvent selected;
    ManeuverPreview preview;
    PlanStore store;
    AssessmentStore assessments;
    AssessmentRunner runner;
    CatalogService catalogService;

    Assessment assessment;
    AssessmentStore.Loaded lastComplete;
    String currentRunId;

    /** What was on screen before the current run, shown again if the run gets no orbit data. */
    private AssessmentStore.Loaded earlier;

    /** Why the latest run could not get new orbit data; stays until the next run. */
    private String notice = "";

    long runStartedNanos;
    double firstShownSec = -1;
    long staleDropped;
    String currentStage = "";
    private java.time.Duration windowLength = Assessment.DEFAULT_WINDOW;
    private boolean playing, inspecting, updating;
    private int filter;
    private AnimationTimer animator;

    /** Not JavaFX timelines: one that runs, even one that only waits, redraws 60 times a second. */
    private final ScheduledExecutorService ticker =
            Executors.newSingleThreadScheduledExecutor(
                    r -> {
                        Thread t = new Thread(r, "ticker");
                        t.setDaemon(true);
                        return t;
                    });

    /** A longer pause, such as the computer sleeping, doesn't move the timeline on. */
    private static final double MAX_FRAME_SEC = 2;

    Stage stage;
    private double dragX, dragY, pressX, pressY;
    private WindowEdges edges;

    /** Names of controls for {@link #nameField}. */
    private final Pane fieldNames = new Pane();

    @Override
    public void start(Stage stage) throws Exception {
        this.stage = stage;
        Application.setUserAgentStylesheet(null);
        for (String path : FONTS)
            try (var font = getClass().getResourceAsStream("/fonts/" + path + ".ttf")) {
                if (font != null) Font.loadFont(font, 12);
            }
        String cssUrl =
                Objects.requireNonNull(getClass().getResource("/near-miss.css")).toExternalForm();
        Application.setUserAgentStylesheet(cssUrl);
        settingsFile = folder.resolve("settings.properties");
        Units.CHOSEN.addListener((o, was, is) -> unitsChanged(was));
        Units.CHOSEN.set(Units.read(settingsFile));
        try {
            store = new PlanStore(folder.resolve("review-plans.properties"));
        } catch (Exception ex) {
            problem("Your plan can't be opened: " + FileProblem.reading(ex));
        }
        assessments = new AssessmentStore(folder.resolve("assessments"));
        catalogService =
                new CatalogService(
                        folder.resolve("catalog"),
                        new HttpTransport.Jdk(256L << 20));
        runner =
                new AssessmentRunner(
                        catalogService,
                        assessments,
                        Math.max(1, Runtime.getRuntime().availableProcessors() - 1));
        orbital = new OrbitalView();
        filtered = new FilteredList<>(catalogEvents, e -> true);
        sorted = new SortedList<>(filtered, comparator());
        BorderPane root = new BorderPane();
        root.getStyleClass().add("workspace");
        root.setTop(header());
        root.setCenter(workspace());
        fieldNames.setManaged(false);
        fieldNames.setVisible(false);
        shell = new StackPane(root, fieldNames);
        edges = new WindowEdges(stage, this::maximized);
        Scene scene = new Scene(new StackPane(shell, edges), 1420, 850, true);
        scene.setFill(Color.web("#09090B"));
        scene.getStylesheets().add(cssUrl);
        stage.initStyle(StageStyle.UNDECORATED);
        stage.setTitle("Near Miss — Close Approach Assessment");
        try (var icon = getClass().getResourceAsStream("/near-miss.png")) {
            stage.getIcons().add(new javafx.scene.image.Image(icon));
        }
        stage.setScene(scene);
        if (WINDOWS) {
            stage.outputScaleXProperty().addListener(o -> sharpenText());
            sharpenText();
            stage.maximizedProperty()
                    .addListener(
                            (o, was, is) -> {
                                if (is) Platform.runLater(this::keepTaskbarFree);
                            });
        }
        stage.outputScaleXProperty()
                .addListener(
                        o -> {
                            tabWidths.clear();
                            Platform.runLater(this::fitTopBar);
                        });
        // Escape closes what is open in the window, so it can't also leave the full screen.
        stage.setFullScreenExitKeyCombination(KeyCombination.NO_MATCH);
        stage.setFullScreenExitHint("");
        for (var size : List.of(stage.fullScreenProperty(), stage.maximizedProperty()))
            size.addListener(o -> edges.update());
        for (var size :
                List.of(
                        stage.xProperty(),
                        stage.yProperty(),
                        stage.widthProperty(),
                        stage.heightProperty())) size.addListener(o -> edges.update());
        var screen = Screen.getPrimary().getVisualBounds();
        stage.setMinWidth(Math.min(1040, screen.getWidth()));
        stage.setMinHeight(Math.min(640, screen.getHeight()));
        place(firstSize(screen));
        scene.addEventFilter(KeyEvent.KEY_PRESSED, this::shortcut);
        ticker.scheduleAtFixedRate(
                () -> Platform.runLater(this::everySecond), 0, 1, TimeUnit.SECONDS);
        ticker.scheduleAtFixedRate(
                () -> {
                    if (!pending.isEmpty()) Platform.runLater(this::drain);
                },
                250,
                250,
                TimeUnit.MILLISECONDS);
        dv.speed.addListener((o, a, b) -> controlsChanged());
        limitKm.addListener((o, a, b) -> showChecked());
        lead.valueProperty()
                .addListener(
                        (o, a, b) -> {
                            if (!leadFollowing) burnLead.set(-Math.rint(b.doubleValue()));
                        });
        burnLead.addListener(
                (o, a, b) -> {
                    leadFollowing = true;
                    if (!lead.isValueChanging()) lead.setValue(-b.doubleValue());
                    leadFollowing = false;
                    controlsChanged();
                });
        moveFirst.setToggleGroup(mover);
        moveSecond.setToggleGroup(mover);
        mover.selectedToggleProperty()
                .addListener(
                        (o, a, b) -> {
                            if (b == null) mover.selectToggle(a);
                            else if (a != null) {
                                limitLead();
                                controlsChanged();
                            }
                        });
        time.valueProperty()
                .addListener(
                        (o, a, b) -> {
                            timeText.setText(offsetText(b.doubleValue()));
                            orbital.setOffset(b.doubleValue());
                        });
        animator =
                new AnimationTimer() {
                    long previous;

                    @Override
                    public void handle(long now) {
                        if (previous > 0 && !time.isValueChanging()) {
                            double next =
                                    time.getValue()
                                            + Math.min(MAX_FRAME_SEC, (now - previous) / 1e9) * 120;
                            time.setValue(next > time.getMax() ? time.getMin() : next);
                        }
                        previous = now;
                    }

                    @Override
                    public void start() {
                        previous = 0;
                        super.start();
                    }
                };
        restoreLastComplete();
        orbital.showSurface();
        fitTopBar();
        stage.show();
    }

    /** Gray smoothing looks rough where a letter has few pixels. */
    private void sharpenText() {
        setClass(shell, "few-pixels", stage.getOutputScaleX() < 1.5);
    }

    private void everySecond() {
        if (DesktopLauncher.takeRequest(folder)) comeToFront();
        if (!maximized() && !stage.isIconified()) lastSize = bounds();
        // Not fitTopBar: trying its layouts draws the window again even if the time looks the same.
        showClock(clockPattern);
        if (assessment != null && assessment.status == Assessment.Status.RUNNING) updateStatus();
        if (selected == null) orbital.setTime(Instant.now());
    }

    private void comeToFront() {
        stage.setIconified(false);
        // Windows doesn't let an app in the background take the front in any other way.
        stage.setAlwaysOnTop(true);
        stage.toFront();
        stage.requestFocus();
        stage.setAlwaysOnTop(false);
    }

    private HBox header() {
        Node mark = icon("M8 2.5a5.5 5.5 0 1 0 0 11a5.5 5.5 0 1 0 0-11 M8 6.5a1.5 1.5 0 1 0 0 3a1.5 1.5 0 1 0 0-3");
        clock.setTooltip(new Tooltip("The current time, not the time of the orbit data"));
        HBox selection = new HBox(10, mark, dataTime, clockRule, clock);
        selection.setAlignment(Pos.CENTER_LEFT);
        dataTime.setMinWidth(Region.USE_PREF_SIZE);
        buildRunControls();
        HBox run = new HBox(8, optimizeBox, runButton, windowMenu);
        run.setAlignment(Pos.CENTER);
        run.setMinWidth(Region.USE_PREF_SIZE);
        HBox tabs = new HBox(1, all, critical, watch, unknown, queued);
        tabs.setAlignment(Pos.CENTER);
        tabs.setMinWidth(Region.USE_PREF_SIZE);
        tabs.setMaxHeight(Region.USE_PREF_SIZE);
        tabs.getStyleClass().add("segmented-control");
        filterTabs = tabs;
        brand = selection;
        for (ToggleButton t : List.of(all, critical, watch, unknown, queued))
            t.setToggleGroup(filters);
        all.setSelected(true);
        all.setOnAction(e -> showTab(0));
        critical.setOnAction(e -> showTab(1));
        watch.setOnAction(e -> showTab(2));
        unknown.setOnAction(e -> showTab(3));
        queued.setOnAction(e -> showTab(4));
        critical.setTooltip(new Tooltip("Pc ≥ 10⁻⁴"));
        watch.setTooltip(new Tooltip("10⁻⁵ ≤ Pc < 10⁻⁴"));
        unknown.setTooltip(
                liveTip(() -> "Pc not applicable: relative speed below " + Units.slowPass()));
        queued.setTooltip(new Tooltip("The speed changes in your plan. The other tabs show the close approaches with them. The plan stays on this computer."));
        filters.selectedToggleProperty()
                .addListener(
                        (o, a, b) -> {
                            if (b == null) filters.selectToggle(a);
                        });
        Button help =
                iconButton("M8 7v4 M8 4.5v.1 M14 8A6 6 0 1 1 2 8A6 6 0 0 1 14 8", "About this data");
        help.setOnAction(e -> showAbout());
        aboutButton = help;
        Button minimize = iconButton("M4 8h8", "Minimize window"),
                maximize = iconButton("M4 4h8v8H4z", MAC ? "Full screen" : "Maximize window"),
                close = iconButton("M4 4l8 8 M12 4l-8 8", "Close workspace");
        Button settings = settingsButton();
        for (Button b : List.of(settings, help, minimize, maximize, close))
            b.getStyleClass().add("window-button");
        minimize.setOnAction(e -> stage.setIconified(true));
        maximize.setOnAction(e -> toggleMaximized());
        close.setOnAction(e -> stage.close());
        windowButtons.getChildren().setAll(settings, help, minimize, maximize, close);
        windowButtons.setAlignment(Pos.CENTER);
        windowButtons.setMinWidth(Region.USE_PREF_SIZE);
        // Two equal spaces keep the run controls in the middle of the room between its neighbors.
        HBox header = new HBox(8, selection, spacer(), run, spacer(), tabs, barRule(), windowButtons);
        topBar = header;
        for (Region n : List.of(header, dataTime, tabs))
            n.widthProperty().addListener((o, a, b) -> Platform.runLater(this::fitTopBar));
        header.setAlignment(Pos.CENTER_LEFT);
        header.setPrefHeight(46);
        header.setMinHeight(46);
        header.setMinWidth(0);
        header.getStyleClass().add("topbar");
        header.setOnMousePressed(
                e -> {
                    if (e.getButton() == MouseButton.PRIMARY && !interactive(e.getTarget())) {
                        pressX = e.getScreenX();
                        pressY = e.getScreenY();
                        dragX = pressX - stage.getX();
                        dragY = pressY - stage.getY();
                    }
                });
        header.setOnMouseDragged(
                e -> {
                    if (!e.isPrimaryButtonDown() || interactive(e.getTarget())) return;
                    if (filled()
                            && Math.hypot(e.getScreenX() - pressX, e.getScreenY() - pressY) > 6) {
                        // As with other windows, dragging it off brings back the earlier size.
                        dragX *= restored.getWidth() / stage.getWidth();
                        stage.setWidth(restored.getWidth());
                        stage.setHeight(restored.getHeight());
                        restored = null;
                    }
                    if (!maximized()) {
                        stage.setX(e.getScreenX() - dragX);
                        stage.setY(e.getScreenY() - dragY);
                    }
                });
        header.setOnMouseClicked(
                e -> {
                    if (e.getClickCount() == 2 && !interactive(e.getTarget())) toggleMaximized();
                });
        return header;
    }

    static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
    private static final boolean MAC = System.getProperty("os.name").startsWith("Mac");
    private static final boolean LINUX = System.getProperty("os.name").startsWith("Linux");

    /** Where the window was before {@link #fillScreen}, and where that put it. */
    private Rectangle2D restored, filled;

    /** Where the window was lately while it didn't fill the screen. */
    private Rectangle2D lastSize;

    private boolean maximized() {
        return filled() || stage.isMaximized() || stage.isFullScreen();
    }

    /** False again once something else, such as Windows, has moved the window away. */
    private boolean filled() {
        return restored != null && same(bounds(), filled);
    }

    private static boolean same(Rectangle2D a, Rectangle2D b) {
        return Math.abs(a.getMinX() - b.getMinX()) <= 2
                && Math.abs(a.getMinY() - b.getMinY()) <= 2
                && Math.abs(a.getWidth() - b.getWidth()) <= 2
                && Math.abs(a.getHeight() - b.getHeight()) <= 2;
    }

    /** The size that the window opens with, in the middle of the free part of a screen. */
    private static Rectangle2D firstSize(Rectangle2D screen) {
        double w = Math.min(1440, screen.getWidth() - 40),
                h = Math.min(900, screen.getHeight() - 50);
        return new Rectangle2D(
                screen.getMinX() + (screen.getWidth() - w) / 2,
                screen.getMinY() + (screen.getHeight() - h) / 2,
                w,
                h);
    }

    private Rectangle2D bounds() {
        return new Rectangle2D(stage.getX(), stage.getY(), stage.getWidth(), stage.getHeight());
    }

    void toggleMaximized() {
        if (MAC) stage.setFullScreen(!stage.isFullScreen());
        else if (LINUX) stage.setMaximized(!stage.isMaximized());
        else fillScreen();
    }

    /**
     * Fills the free part of the screen that has most of the window, or goes back. Windows itself would
     * cover the taskbar with a window that has no system frame.
     */
    void fillScreen() {
        if (filled()) {
            Rectangle2D to = restored;
            restored = null;
            place(to);
            return;
        }
        Rectangle2D now = bounds();
        filled =
                Screen.getScreensForRectangle(now).stream()
                        .max(Comparator.comparingDouble(x -> shared(x.getBounds(), now)))
                        .orElse(Screen.getPrimary())
                        .getVisualBounds();
        // After Win+Up the window can be large already; that is not a size to go back to.
        if (!same(now, filled)) restored = now;
        else if (restored == null) restored = lastSize == null ? firstSize(filled) : lastSize;
        place(filled);
    }

    private void place(Rectangle2D to) {
        stage.setX(to.getMinX());
        stage.setY(to.getMinY());
        stage.setWidth(to.getWidth());
        stage.setHeight(to.getHeight());
    }

    /** After Win+Up: takes back the system's own maximizing and fills the free part instead. */
    void keepTaskbarFree() {
        if (!stage.isMaximized()) return;
        stage.setMaximized(false);
        // The system may need a moment to bring back the earlier size.
        var restoring = new PauseTransition(Duration.millis(150));
        restoring.setOnFinished(
                e -> {
                    if (!maximized()) fillScreen();
                });
        restoring.play();
    }

    private static double shared(Rectangle2D a, Rectangle2D b) {
        return Math.max(0, Math.min(a.getMaxX(), b.getMaxX()) - Math.max(a.getMinX(), b.getMinX()))
                * Math.max(0, Math.min(a.getMaxY(), b.getMaxY()) - Math.max(a.getMinY(), b.getMinY()));
    }

    /** Where the settings are kept between starts. */
    private Path settingsFile;

    final ContextMenu settingsMenu = new ContextMenu();

    private Button settingsButton() {
        Button b =
                iconButton(
                        "M2 5h6 M12 5h2 M10 3a2 2 0 1 0 0 4a2 2 0 1 0 0-4 M2 11h2 M8 11h6 M6 9a2 2 0 1 0 0 4a2 2 0 1 0 0-4",
                        "Settings");
        var group = new ToggleGroup();
        for (Units u : Units.values()) {
            var item =
                    new RadioMenuItem(
                            u == Units.US
                                    ? "US units (miles, feet, mph)"
                                    : "Metric units (kilometers, meters)");
            item.setToggleGroup(group);
            item.setSelected(u == Units.now());
            item.setOnAction(e -> chooseUnits(u));
            settingsMenu.getItems().add(item);
        }
        b.setOnAction(
                e -> {
                    if (settingsMenu.isShowing()) settingsMenu.hide();
                    else settingsMenu.show(b, Side.BOTTOM, 0, 6);
                });
        return b;
    }

    void chooseUnits(Units units) {
        if (units == Units.now()) return;
        Units.CHOSEN.set(units);
        try {
            units.write(settingsFile);
        } catch (Exception ex) {
            problem("Could not save the setting: " + FileProblem.writing(ex));
        }
    }

    /** Shows everything in the new units. Texts made with {@link #live} change by themselves. */
    private void unitsChanged(Units was) {
        // A limit that nobody set stays a round number.
        if (limitKm.get() == was.limitKm) limitKm.set(Units.now().limitKm);
        if (stage.getScene() == null) return;
        closePopup();
        refreshRows();
        updatePlaceholder();
        if (shown != null) showMiss();
        showChecked();
    }

    /** Widths of the longest expected texts, so that nothing moves as a count or time changes. */
    private void reserveTopBar() {
        double date = 0;
        for (String month : List.of("Mar", "May", "Nov")) {
            dataTime.setText("28 " + month + " 2028, 08:48 UTC");
            dataTime.setGraphic(dataTimeName);
            date = Math.max(date, dataTime.prefWidth(-1));
        }
        updateDataTime();
        dateWidth = date;
        // Measured in both forms: at 125% scaling, rounding makes the padding differ from the style sheet.
        for (var widths : List.of(tabWidths, tightTabWidths)) {
            widths.clear();
            setClass(filterTabs, "tight", widths == tightTabWidths);
            for (var t :
                    Map.of(
                                    all, 888_888,
                                    critical, 8_888,
                                    watch, 88_888,
                                    unknown, 88_888,
                                    queued, 8_888)
                            .entrySet()) {
                showCount(t.getKey(), t.getValue());
                t.getKey().setMinWidth(Region.USE_COMPUTED_SIZE);
                t.getKey().setPrefWidth(Region.USE_COMPUTED_SIZE);
                t.getKey().applyCss();
                widths.put(t.getKey(), Math.ceil(t.getKey().prefWidth(-1)) + 1);
            }
        }
        updateCounts();
    }

    private double dateWidth;
    private final Map<ToggleButton, Double> tabWidths = new HashMap<>(),
            tightTabWidths = new HashMap<>();

    /** Shortens the clock, hides it, then narrows the tabs when the top bar has too little room. */
    void fitTopBar() {
        if (topBar.getWidth() <= 0 || dataTime.getSkin() == null || all.getSkin() == null) {
            showClock("HH:mm:ss");
            return;
        }
        if (tabWidths.isEmpty()) reserveTopBar();
        for (int step = 0; step < 6; step++) {
            showClock(step == 0 ? "HH:mm:ss" : step == 1 ? "HH:mm" : null);
            boolean tight = step >= 3;
            boolean narrow = step >= 4;
            compactRun(narrow);
            topBar.setSpacing(narrow ? 4 : 8);
            windowButtons.setSpacing(narrow ? 0 : 2);
            // On a small screen the window buttons matter more; the date is in About this data too.
            brand.setVisible(step < 5);
            brand.setManaged(step < 5);
            setClass(filterTabs, "tight", tight);
            (tight ? tightTabWidths : tabWidths)
                    .forEach(
                            (t, w) -> {
                                t.setMinWidth(w);
                                t.setPrefWidth(w);
                            });
            // Measured with the widest date, so that the result never depends on the text shown.
            dataTime.setPrefWidth(Math.max(dateWidth, dataTime.prefWidth(-1)));
            brand.setMinWidth(brand.prefWidth(-1));
            dataTime.setPrefWidth(Region.USE_COMPUTED_SIZE);
            if (topBar.prefWidth(-1) <= topBar.getWidth()) return;
        }
    }

    private void compactRun(boolean on) {
        compact = on;
        double[] widths = {on ? COMPACT_OPTIMIZE_W : 120, 124, 92};
        Region[] parts = {optimizeButton, runButton, windowMenu};
        for (int i = 0; i < 3; i++) {
            parts[i].setMinWidth(widths[i]);
            parts[i].setPrefWidth(widths[i]);
            parts[i].setMaxWidth(widths[i]);
        }
        nameOptimizeButton();
    }

    private static final double CONTROL_H = 28;

    /** Wide enough for "Optimizing…". */
    private static final double COMPACT_OPTIMIZE_W = 108;

    private boolean compact;

    private void nameOptimizeButton() {
        optimizeButton.setText(
                optimizing != null ? "Optimizing…" : compact ? "Optimize" : "Optimize orbits");
    }

    private String clockPattern;

    private void showClock(String pattern) {
        clockPattern = pattern;
        clock.setText(
                pattern == null
                        ? ""
                        : DateTimeFormatter.ofPattern("'Now' " + pattern + " 'UTC'")
                                .withZone(ZoneOffset.UTC)
                                .format(Instant.now()));
        for (Node n : List.of(clock, clockRule)) {
            n.setVisible(pattern != null);
            n.setManaged(pattern != null);
        }
    }

    private boolean interactive(Object target) {
        if (!(target instanceof Node n)) return false;
        for (Node x = n; x != null; x = x.getParent())
            if (x instanceof ButtonBase || x instanceof ComboBoxBase<?>) return true;
        return false;
    }

    private StackPane workspace() {
        center.getChildren().add(orbital);
        VBox intro =
                new VBox(
                        8,
                        label("CLOSE APPROACH", "eyebrow"),
                        viewportTitle,
                        row(noradIds, viewportMeta));
        intro.setMaxWidth(530);
        intro.setMaxHeight(Region.USE_PREF_SIZE);
        intro.setPickOnBounds(false);
        intro.getChildren().getLast().setPickOnBounds(false);
        for (Node n : List.of(intro.getChildren().getFirst(), viewportTitle, viewportMeta))
            n.setMouseTransparent(true);
        viewportTitle.setWrapText(true);
        viewportTitle.setMinHeight(Region.USE_PREF_SIZE);
        noradIds.setMinWidth(Region.USE_PREF_SIZE);
        noradIds.managedProperty().bind(noradIds.textProperty().isNotEmpty());
        noradIds.setTooltip(
                new Tooltip(
                        "NORAD catalog IDs: the numbers that identify these two objects in the public satellite catalog"));
        StackPane.setAlignment(intro, Pos.TOP_LEFT);
        StackPane.setMargin(intro, new Insets(MARGIN, 420, 0, MARGIN));
        center.getChildren().add(intro);
        primaryKey.setStrokeWidth(1.5);
        secondaryKey.setStrokeWidth(1.5);
        legend.getChildren()
                .setAll(
                        row(primaryKey, orbitPrimary),
                        row(secondaryKey, orbitSecondary));
        legend.setMouseTransparent(true);
        legend.setMaxHeight(Region.USE_PREF_SIZE);
        legend.setMaxWidth(500);
        StackPane.setAlignment(legend, Pos.BOTTOM_LEFT);
        StackPane.setMargin(legend, new Insets(0, 420, MARGIN + TIMELINE_H + 52, MARGIN));
        center.getChildren().add(legend);
        Button reset = iconButton("M3 6a5 5 0 1 1 0 5 M3 2v4h4", "Reset view");
        reset.setText("Reset view");
        reset.setOnAction(e -> orbital.home());
        Button focus =
                iconButton(
                        "M2 6V2h4 M10 2h4v4 M14 10v4h-4 M6 14H2v-4 M6 8h4 M8 6v4",
                        "Focus encounter");
        focus.setText("Focus encounter");
        focus.setOnAction(e -> orbital.focus());
        focusButton = focus;
        cameraTools.getChildren().setAll(reset, focus);
        cameraTools.setAlignment(Pos.CENTER_LEFT);
        cameraTools.setMaxHeight(Region.USE_PREF_SIZE);
        cameraTools.setMaxWidth(420);
        StackPane.setAlignment(cameraTools, Pos.BOTTOM_LEFT);
        StackPane.setMargin(cameraTools, new Insets(0, 420, MARGIN + TIMELINE_H + 12, MARGIN - 8));
        center.getChildren().add(cameraTools);
        HBox timeline = timeline();
        timelineBox = timeline;
        timeline.setMaxWidth(560);
        timeline.prefWidthProperty().bind(center.widthProperty().subtract(470));
        timeline.setMinHeight(TIMELINE_H);
        timeline.setMaxHeight(TIMELINE_H);
        StackPane.setAlignment(timeline, Pos.BOTTOM_LEFT);
        center.widthProperty()
                .addListener(
                        (o, a, b) ->
                                StackPane.setMargin(
                                        timeline,
                                        new Insets(
                                                0,
                                                420,
                                                MARGIN,
                                                Math.max(MARGIN, (b.doubleValue() - 416 - 560) / 2))));
        center.getChildren().add(timeline);
        // To the right of the camera buttons and above the timeline.
        messages.setAlignment(Pos.BOTTOM_RIGHT);
        messages.setFillWidth(false);
        messages.setPickOnBounds(false);
        messages.maxWidthProperty()
                .bind(Bindings.min(440, center.widthProperty().subtract(416 + 280)));
        messages.setMaxHeight(Region.USE_PREF_SIZE);
        StackPane.setAlignment(messages, Pos.BOTTOM_RIGHT);
        StackPane.setMargin(messages, new Insets(0, 396 + MARGIN, MARGIN + TIMELINE_H + 16, 0));
        center.getChildren().add(messages);
        buildQueue();
        inspector.getStyleClass().add("panel-surface");
        inspector.setPadding(new Insets(10, 16, 16, 16));
        inspector.setVisible(false);
        inspector.setManaged(false);
        dock.getChildren().addAll(queuePane, inspector);
        dock.setPrefWidth(380);
        dock.setMaxWidth(380);
        dock.setMinWidth(380);
        StackPane.setAlignment(dock, Pos.CENTER_RIGHT);
        StackPane.setMargin(dock, new Insets(16, 16, 16, 0));
        center.getChildren().add(dock);
        return center;
    }

    private HBox timeline() {
        play.setGraphic(icon("M5 3l8 5-8 5z"));
        play.setAccessibleText("Play or pause timeline");
        play.setTooltip(new Tooltip("Play / pause (Space)"));
        play.setOnAction(e -> togglePlay());
        time.setAccessibleText("Hours relative to closest approach");
        time.setBlockIncrement(60);
        HBox.setHgrow(time, Priority.ALWAYS);
        play.getStyleClass().add("window-button");
        timeText.setMinWidth(Region.USE_PREF_SIZE);
        HBox box =
                row(
                        play,
                        timeText,
                        barRule(),
                        label("−12h", "mono-metric", "dim"),
                        time,
                        label("+6h", "mono-metric", "dim"),
                        barRule(),
                        label("120×", "mono-metric", "dim"));
        box.setSpacing(10);
        box.getStyleClass().add("timeline-pill");
        return box;
    }

    private void buildRunControls() {
        runButton.getStyleClass().add("btn-primary");
        runButton.setOnAction(
                e -> {
                    if (assessment != null && assessment.status == Assessment.Status.RUNNING)
                        cancelRun();
                    else runAssessment();
                });
        runButton.setTooltip(
                liveTip(
                        () ->
                                "Screen the catalog for close approaches within "
                                        + Units.searchDistance()
                                        + " ("
                                        + ModelNotes.SHORTCUT_PREFIX
                                        + "R)"));
        for (var w : List.of(java.time.Duration.ofHours(24), java.time.Duration.ofHours(72))) {
            MenuItem item = new MenuItem("Next " + w.toHours() + " h");
            item.setOnAction(
                    e -> {
                        windowLength = w;
                        windowMenu.setText("Next " + w.toHours() + " h");
                        updatePlaceholder();
                    });
            windowMenu.getItems().add(item);
        }
        windowMenu.setAccessibleText("How far ahead the next assessment looks");
        windowMenu.setTooltip(
                new Tooltip(
                        "How far ahead the next assessment looks. Doesn't change the results shown."));
        optimizeButton.getStyleClass().add("btn-ghost");
        optimizeButton.setOnAction(e -> showOptimizer());
        windowMenu.setMinHeight(CONTROL_H);
        windowMenu.setPrefHeight(CONTROL_H);
        compactRun(false);
    }

    private void buildQueue() {
        queuePane.getStyleClass().add("panel-surface");
        progress.setMaxWidth(Double.MAX_VALUE);
        progress.setPrefHeight(2);
        progress.setVisible(false);
        progress.setManaged(false);
        status.setWrapText(true);
        status.setMinHeight(Region.USE_PREF_SIZE);
        for (Control c : List.of(search, sortBox, timeBox, dvField, limitField)) nameField(c);
        search.setPromptText("Search name or NORAD ID");
        search.setAccessibleText("Search encounters by satellite name or NORAD ID");
        search.textProperty().addListener((o, a, b) -> applyFilter());
        sortBox.getSelectionModel().select(Sort.PROBABILITY);
        sortBox.setAccessibleText("Sort encounters");
        sortBox.setOnAction(
                e -> {
                    sortRows();
                    keepSelectionVisible();
                });
        timeBox.getSelectionModel().select(Window.ALL);
        timeBox.setAccessibleText("Time of closest approach filter");
        timeBox.setOnAction(e -> applyFilter());
        sortBox.setMaxWidth(Double.MAX_VALUE);
        timeBox.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(sortBox, Priority.ALWAYS);
        HBox.setHgrow(timeBox, Priority.ALWAYS);
        HBox controls = new HBox(8, sortBox, timeBox);
        VBox head =
                new VBox(
                        10,
                        label("CLOSE APPROACHES", "eyebrow"),
                        status,
                        progress,
                        search,
                        controls);
        head.getStyleClass().add("panel-head");
        queue.getStyleClass().add("event-list");
        queue.setItems(sorted);
        queue.setCellFactory(view -> new EventCell());
        queue.getSelectionModel()
                .selectedItemProperty()
                .addListener(
                        (o, a, b) -> {
                            if (!updating && b != null) select(b);
                        });
        // The row is remembered from the press: a list that gets the focus, or new results, may
        // replace its cells before the button is released, and then the click hits no row.
        queue.addEventFilter(
                MouseEvent.MOUSE_PRESSED,
                e ->
                        pressed =
                                e.getButton() == MouseButton.PRIMARY && cellAt(e) != null
                                        ? cellAt(e).getItem()
                                        : null);
        queue.setOnMouseClicked(
                e -> {
                    ConjunctionEvent on = pressed;
                    pressed = null;
                    if (e.getButton() != MouseButton.PRIMARY || on == null) return;
                    ListCell<?> cell = cellAt(e);
                    if (e.isStillSincePress() || cell != null && cell.getItem() == on)
                        showInspector();
                });
        queue.setAccessibleText("Close approach list");
        VBox.setVgrow(queue, Priority.ALWAYS);
        export.setOnAction(e -> exportAssessment());
        export.setMaxWidth(Double.MAX_VALUE);
        export.getStyleClass().addAll("btn-ghost", "btn-block");
        VBox tail = new VBox(export);
        tail.getStyleClass().add("panel-foot");
        queuePane.getChildren().addAll(head, queue, tail);
    }

    /** On Windows, JavaFX reads the name of a text or combo box from a label that belongs to it. */
    private void nameField(Control field) {
        Label name = new Label();
        name.textProperty().bind(field.accessibleTextProperty());
        name.setLabelFor(field);
        // Not shown, but JavaFX only answers for labels that are in the window.
        fieldNames.getChildren().add(name);
    }

    private ConjunctionEvent pressed;

    private ListCell<ConjunctionEvent> cellAt(MouseEvent e) {
        if (e.getTarget() instanceof Node n)
            for (Node x = n; x != null && x != queue; x = x.getParent())
                if (x instanceof EventCell cell && !cell.isEmpty()) return cell;
        return null;
    }

    private int rowsVersion;

    private final class EventCell extends ListCell<ConjunctionEvent> {
        private ConjunctionEvent drawn;
        private int drawnVersion;
        private Bounds place;

        EventCell() {
            // As wide as the list: a longer name is cut off instead of the numbers beside it.
            setPrefWidth(0);
        }

        @Override
        protected void updateItem(ConjunctionEvent e, boolean empty) {
            super.updateItem(e, empty);
            if (empty || e == null) {
                drawn = null;
                setGraphic(null);
                setAccessibleText(null);
            } else if (e != drawn || drawnVersion != rowsVersion) {
                drawn = e;
                drawnVersion = rowsVersion;
                if (getGraphic() instanceof Region last && last.getWidth() > 0)
                    place = last.getBoundsInParent();
                VBox row = eventCell(e);
                setGraphic(row);
                if (place != null && getScene() != null) {
                    // The list also fills cells after their turn in the layout. Without this, the row
                    // stays empty until the next frame.
                    row.applyCss();
                    row.resizeRelocate(
                            place.getMinX(), place.getMinY(), place.getWidth(), place.getHeight());
                    row.layout();
                }
                setAccessibleText(describe(e));
            }
        }
    }

    private VBox eventCell(ConjunctionEvent e) {
        Label name = label(e.primary(), "emphasis"), tag = label(rowTag(e), "micro-label");
        Label time = label(shortUtc(e.tca()), "mono-metric", "dim"),
                ids = label(e.noradA() + " / " + e.noradB(), "mono-metric", "dim");
        for (Label l : List.of(tag, time, ids)) l.setMinWidth(Region.USE_PREF_SIZE);
        HBox numbers;
        ConjunctionEvent rated = rated(e);
        if (changes.replaced().contains(e)) {
            // In the list of changes: the assessment's result, then the one with the whole plan.
            numbers =
                    row(
                            label(Units.distance(e.missKm()), "mono-metric", "dim"),
                            label("→", "mono-metric", "dim"),
                            label(nowDistance(rated), "mono-metric"));
        } else
            numbers =
                    row(
                            label(Units.distance(e.missKm()), "mono-metric"),
                            label("·", "dim"),
                            label(Units.passing(e.speedKmS()), "mono-metric", "muted"));
        numbers.getChildren().addAll(spacer(), ids);
        HBox top = row(name, tag, spacer());
        if (rated != null) top.getChildren().add(badge(rated.pc()));
        top.setMinHeight(20);
        VBox cell =
                new VBox(5, top, row(label("vs. " + e.secondary(), "muted"), spacer(), time), numbers);
        cell.getStyleClass().add("event-cell");
        return cell;
    }

    private static String nowDistance(ConjunctionEvent now) {
        return now == null ? "over " + Units.searchDistance() : Units.distance(now.missKm());
    }

    private String rowTag(ConjunctionEvent e) {
        return queued(e) ? filter == 4 ? "" : "CHANGED" : isNew(e) ? "NEW" : "";
    }

    /** The numbers that a row of the list shows; null if the objects no longer come close. */
    private ConjunctionEvent rated(ConjunctionEvent e) {
        return changes.replaced().contains(e) ? changes.now().get(e) : e;
    }

    private String describe(ConjunctionEvent e) {
        ConjunctionEvent rated = rated(e);
        return e.primary()
                + " versus "
                + e.secondary()
                + ", "
                + (rated == null
                        ? "no longer close"
                        : rated.tier().name().toLowerCase(Locale.ROOT))
                + ", miss "
                + Units.distance(e.missKm())
                + (changes.replaced().contains(e)
                        ? ", with your plan " + nowDistance(changes.now().get(e))
                        : "")
                + (rated == null ? "" : ", probability " + pc(rated.pc()))
                + ", closest approach "
                + utc(e.tca());
    }

    /** The assessment's own results. */
    private List<ConjunctionEvent> found() {
        if (changes.events().isEmpty()) return List.copyOf(catalogEvents);
        var added = new HashSet<>(changes.events());
        return catalogEvents.stream().filter(e -> !added.contains(e)).toList();
    }

    private int foundCount() {
        return catalogEvents.size() - changes.events().size();
    }

    /** The assessment's version of an approach; null if only the plan causes it. */
    private ConjunctionEvent original(ConjunctionEvent e) {
        if (e == null || isNew(e)) return null;
        ConjunctionEvent o = withOthers.get(e);
        return o != null ? o : changes.before().getOrDefault(e, e);
    }

    /** Whether an approach is there only because of the plan. */
    private boolean isNew(ConjunctionEvent e) {
        return PlannedChanges.isNew(e);
    }

    private String planKey(ConjunctionEvent e) {
        ConjunctionEvent o = original(e);
        return o == null ? "" : o.planKey();
    }

    private PlanStore.Plan planOf(ConjunctionEvent e) {
        return store == null || e == null || store.plans().isEmpty()
                ? null
                : store.plans().get(planKey(e));
    }

    /** An approach with the whole plan; null if the objects no longer come close. */
    private ConjunctionEvent withPlan(ConjunctionEvent e) {
        ConjunctionEvent o = original(e);
        return o != null && changes.replaced().contains(o) ? changes.now().get(o) : o == null ? e : o;
    }

    /** With the rest of the plan but not its own change: where the controls start from. */
    private ConjunctionEvent withoutOwn(ConjunctionEvent e) {
        ConjunctionEvent o = original(e);
        if (o == null || scenario == null) return e;
        List<Burn> others = new ArrayList<>();
        plannedBurns(p -> true, o)
                .values()
                .forEach(
                        b -> {
                            if (b.noradId() == o.noradA() || b.noradId() == o.noradB())
                                others.add(b);
                        });
        if (others.isEmpty()) return o;
        if (others.equals(othersKnown))
            for (var known : withOthers.entrySet())
                if (known.getValue() == o) return known.getKey();
        try {
            var c = scenario.conjunctionWith(o.noradA(), o.noradB(), sinceStart(o), others);
            if (c == null) return o;
            var made = PlannedChanges.event(assessment.windowStart, o, c, scenario::name);
            withOthers.clear();
            othersKnown = others;
            withOthers.put(made, o);
            return made;
        } catch (RuntimeException ex) {
            return o;
        }
    }

    /** Sorts by the numbers that the rows show; approaches that are no longer close come last. */
    Comparator<ConjunctionEvent> comparator() {
        PlannedChanges now = changes;
        Function<ConjunctionEvent, ConjunctionEvent> rated =
                e -> now.replaced().contains(e) ? now.now().get(e) : e;
        Comparator<ConjunctionEvent> byId = Comparator.comparing(ConjunctionEvent::id);
        Comparator<ConjunctionEvent> byPc =
                Comparator.comparingDouble(
                        e -> {
                            ConjunctionEvent r = rated.apply(e);
                            return r == null ? 2 : r.pc() == null ? 1 : -r.pc();
                        });
        Comparator<ConjunctionEvent> byMiss =
                Comparator.comparingDouble(
                        e -> {
                            ConjunctionEvent r = rated.apply(e);
                            return r == null ? Double.POSITIVE_INFINITY : r.missKm();
                        });
        return switch (sortBox.getValue() == null ? Sort.PROBABILITY : sortBox.getValue()) {
            case PROBABILITY -> byPc.thenComparing(byMiss).thenComparing(byId);
            case MISS -> byMiss.thenComparing(byPc).thenComparing(byId);
            case TIME -> Comparator.comparing(ConjunctionEvent::tca).thenComparing(byId);
        };
    }

    private void sortRows() {
        boolean was = updating;
        updating = true;
        sorted.setComparator(comparator());
        updating = was;
    }

    /** Draws all rows again, also those whose close approach is the same as before. */
    private void refreshRows() {
        rowsVersion++;
        queue.refresh();
    }

    Predicate<ConjunctionEvent> predicate() {
        String q = search.getText() == null ? "" : search.getText().trim().toUpperCase(Locale.ROOT);
        Window w = timeBox.getValue() == null ? Window.ALL : timeBox.getValue();
        Instant origin = assessment != null ? assessment.windowStart : null;
        Instant until =
                origin == null || w.hours == 0
                        ? null
                        : origin.plus(java.time.Duration.ofHours(w.hours));
        int f = filter;
        var replaced = changes.replaced();
        var added = new HashSet<>(changes.events());
        return e -> {
            // The list of changes has the assessment's version, the others the latest one.
            if (f == 4 ? added.contains(e) : replaced.contains(e)) return false;
            boolean tier =
                    switch (f) {
                        case 1 -> e.tier() == ConjunctionEvent.Tier.CRITICAL;
                        case 2 -> e.tier() == ConjunctionEvent.Tier.WATCH;
                        case 3 -> e.tier() == ConjunctionEvent.Tier.UNKNOWN;
                        case 4 -> queued(e);
                        default -> true;
                    };
            if (!tier) return false;
            if (until != null && e.tca().isAfter(until)) return false;
            if (q.isEmpty()) return true;
            return e.primary().toUpperCase(Locale.ROOT).contains(q)
                    || e.secondary().toUpperCase(Locale.ROOT).contains(q)
                    || String.valueOf(e.noradA()).equals(q)
                    || String.valueOf(e.noradB()).equals(q)
                    || q.chars().allMatch(Character::isDigit)
                            && (String.valueOf(e.noradA()).startsWith(q)
                                    || String.valueOf(e.noradB()).startsWith(q));
        };
    }

    void applyFilter() {
        // The list may move its selection while entries come and go; that doesn't open them.
        boolean was = updating;
        updating = true;
        filtered.setPredicate(predicate());
        updating = was;
        // The open entry may have another version in this tab.
        ConjunctionEvent open = original(row), latest = withPlan(open);
        if (open != null) row = filter == 4 || latest == null ? open : latest;
        keepSelectionVisible();
        updateCounts();
        updatePlaceholder();
    }

    private void showTab(int f) {
        setFilter(f);
        // Otherwise an open close approach hides the list that was asked for.
        if (inspecting) hideInspector();
    }

    void setFilter(int f) {
        boolean tagsChange = (filter == 4) != (f == 4);
        filter = f;
        filters.selectToggle(
                switch (f) {
                    case 1 -> critical;
                    case 2 -> watch;
                    case 3 -> unknown;
                    case 4 -> queued;
                    default -> all;
                });
        applyFilter();
        if (tagsChange) refreshRows();
    }

    void updateCounts() {
        long c = 0, w = 0, u = 0, q = 0;
        int n = 0;
        var added = new HashSet<>(changes.events());
        for (ConjunctionEvent e : catalogEvents) {
            if (!added.contains(e) && queued(e)) q++;
            if (changes.replaced().contains(e)) continue;
            n++;
            switch (e.tier()) {
                case CRITICAL -> c++;
                case WATCH -> w++;
                case UNKNOWN -> u++;
                default -> {}
            }
        }
        showCount(all, n);
        showCount(critical, c);
        showCount(watch, w);
        showCount(unknown, u);
        showCount(queued, q);
    }

    private static void showCount(ToggleButton tab, long n) {
        if (tab.getGraphic() instanceof Label count) count.setText(fmt(n));
        else tab.setGraphic(label(fmt(n), "count"));
        tab.setAccessibleText(tab.getText() + " (" + fmt(n) + ")");
    }

    private boolean queued(ConjunctionEvent e) {
        return planOf(e) != null;
    }

    private void keepSelectionVisible() {
        if (selected == null) return;
        int i = sorted.indexOf(row);
        updating = true;
        if (i >= 0) {
            if (queue.getSelectionModel().getSelectedIndex() != i)
                queue.getSelectionModel().select(i);
        } else queue.getSelectionModel().clearSelection();
        updating = false;
    }

    private void updatePlaceholder() {
        VBox box = new VBox(14);
        box.setAlignment(Pos.CENTER);
        box.setPadding(new Insets(24));
        if (assessment == null
                || assessment.catalog == null && assessment.status != Assessment.Status.RUNNING) {
            Button run = new Button("Run assessment");
            run.getStyleClass().setAll("button", "btn-primary");
            run.setOnAction(e -> runAssessment());
            run.setTooltip(runButton.getTooltip());
            boolean failed =
                    assessment != null && assessment.status == Assessment.Status.FAILED;
            Label text =
                    wrapped(
                            failed
                                    ? failureText(assessment.error, assessment.retryAt)
                                    : "Run assessment downloads public orbit data, then checks every object in it for passes within "
                                            + Units.searchDistance()
                                            + " of another over the next "
                                            + windowLength.toHours()
                                            + " hours. Results appear here as they are found. You need an internet connection, and it can take a few minutes.");
            text.setTextAlignment(TextAlignment.CENTER);
            box.getChildren()
                    .addAll(
                            label(failed ? "Assessment failed" : "No results yet", "title"),
                            text,
                            run);
        } else if (assessment.status == Assessment.Status.RUNNING
                && catalogEvents.isEmpty()) {
            box.getChildren().add(label("No encounters yet", "muted"));
        } else if (catalogEvents.isEmpty()) {
            box.getChildren().add(label("No encounters", "title"));
        } else box.getChildren().add(label("No matching close approaches", "title"));
        queue.setPlaceholder(box);
    }

    void restoreLastComplete() {
        var loaded = assessments.latest();
        if (loaded.isPresent()) {
            lastComplete = loaded.get();
            show(loaded.get().assessment(), loaded.get().events());
        } else {
            assessment = null;
            catalogEvents.clear();
            catalogById.clear();
            refreshAll();
        }
    }

    void show(Assessment a, List<ConjunctionEvent> list) {
        forgetChanges();
        assessment = a;
        currentRunId = null;
        loadScenario(a, list);
        catalogById.clear();
        for (ConjunctionEvent e : list) catalogById.put(e.id(), e);
        ConjunctionEvent keep =
                selected != null ? catalogById.get(selected.id()) : null;
        catalogEvents.setAll(list);
        reevaluate();
        refreshAll();
        if (keep != null) reselect(keep);
        else selectTopIfNone();
    }

    void runAssessment() {
        runAssessment(
                Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS), windowLength);
    }

    void runAssessment(Instant windowStart, java.time.Duration window) {
        if (assessment != null
                && assessment.catalog != null
                && assessment.status != Assessment.Status.RUNNING)
            earlier = new AssessmentStore.Loaded(assessment, found());
        notice = "";
        dropScenario();
        pending.clear();
        clearSelection();
        catalogEvents.clear();
        catalogById.clear();
        firstShownSec = -1;
        runStartedNanos = System.nanoTime();
        currentStage = "Checking catalog";
        assessment =
                new Assessment(
                        "pending",
                        windowStart,
                        window,
                        null,
                        Assessment.Status.RUNNING,
                        Instant.now());
        currentRunId =
                runner.start(
                        windowStart,
                        window,
                        new AssessmentRunner.Listener() {
                            @Override
                            public void stage(String id, String s) {
                                pending.add(new Object[] {"stage", id, s});
                            }

                            @Override
                            public void started(Assessment a) {
                                pending.add(new Object[] {"started", a.runId, a});
                            }

                            @Override
                            public void delta(AssessmentRunner.Delta d) {
                                pending.add(d);
                            }

                            @Override
                            public void finished(Assessment a, List<ConjunctionEvent> fin) {
                                pending.add(new Object[] {"finished", a.runId, a, fin});
                            }
                        });
        refreshAll();
    }

    void cancelRun() {
        runner.cancel();

        currentStage = "Cancelling";
        updateStatus();
    }

    void drain() {
        if (pending.isEmpty()) return;
        List<ConjunctionEvent> adds = new ArrayList<>();
        Map<String, ConjunctionEvent> replaced = new LinkedHashMap<>();
        Set<String> removed = new HashSet<>();
        Object[] finished = null;
        boolean changed = false;
        for (Object o; (o = pending.poll()) != null; ) {
            String id =
                    o instanceof AssessmentRunner.Delta d ? d.runId() : (String) ((Object[]) o)[1];
            if (currentRunId == null || !currentRunId.equals(id)) {
                staleDropped++;
                continue;
            }
            if (o instanceof AssessmentRunner.Delta d) {
                for (ConjunctionEvent e : d.upserts()) {
                    removed.remove(e.id());
                    ConjunctionEvent old = catalogById.get(e.id());
                    if (old != null && !replaced.containsKey(e.id())) replaced.put(e.id(), e);
                    else if (old != null) replaced.put(e.id(), e);
                    else {
                        int at = indexOfId(adds, e.id());
                        if (at >= 0) adds.set(at, e);
                        else adds.add(e);
                    }
                }
                for (String r : d.removed()) {
                    if (indexOfId(adds, r) >= 0) adds.remove(indexOfId(adds, r));
                    else removed.add(r);
                    replaced.remove(r);
                }
                assessment.checkedSec = d.checkedSec();
                changed = true;
            } else {
                Object[] a = (Object[]) o;
                switch ((String) a[0]) {
                    case "stage" -> currentStage = (String) a[2];
                    case "started" -> {
                        Assessment s = (Assessment) a[2];
                        s.checkedSec = 0;
                        assessment = s;
                        currentStage =
                                s.status == Assessment.Status.COMPLETE ? "Restored" : "Screening";
                    }
                    case "finished" -> finished = a;
                    default -> {}
                }
            }
        }
        if (!adds.isEmpty() || !replaced.isEmpty() || !removed.isEmpty())
            applyChanges(adds, replaced, removed);
        if (finished != null) finish((Assessment) finished[2], castEvents(finished[3]));
        if (changed || finished != null) refreshAll();
        else updateStatus();
    }

    @SuppressWarnings("unchecked")
    private static List<ConjunctionEvent> castEvents(Object o) {
        return (List<ConjunctionEvent>) o;
    }

    private static int indexOfId(List<ConjunctionEvent> l, String id) {
        for (int i = 0; i < l.size(); i++) if (l.get(i).id().equals(id)) return i;
        return -1;
    }

    private void applyChanges(
            List<ConjunctionEvent> adds,
            Map<String, ConjunctionEvent> replaced,
            Set<String> removed) {
        VirtualFlow<?> flow = queue.lookup(".virtual-flow") instanceof VirtualFlow<?> v ? v : null;
        ConjunctionEvent anchor = null;
        double anchorY = 0;
        boolean engaged = false;
        if (flow != null) {
            IndexedCell<?> first = flow.getFirstVisibleCell();
            if (first != null && first.getIndex() >= 0 && first.getIndex() < sorted.size()) {
                anchor = sorted.get(first.getIndex());
                anchorY = first.getLayoutY();
                engaged = first.getIndex() > 0 || anchorY < 0 || selected != null;
            }
        }
        updating = true;
        try {
            if (!adds.isEmpty()) {
                for (ConjunctionEvent e : adds) catalogById.put(e.id(), e);
                catalogEvents.addAll(adds);
            }
            for (var r : replaced.entrySet()) {
                ConjunctionEvent old = catalogById.get(r.getKey());
                int i = old == null ? -1 : catalogEvents.indexOf(old);
                if (i >= 0) {
                    catalogEvents.set(i, r.getValue());
                    catalogById.put(r.getKey(), r.getValue());
                    if (anchor == old) anchor = r.getValue();
                }
            }
            if (!removed.isEmpty()) {
                List<ConjunctionEvent> gone = new ArrayList<>();
                for (String id : removed) {
                    var e = catalogById.remove(id);
                    if (e != null) gone.add(e);
                }
                catalogEvents.removeAll(gone);
                if (anchor != null && removed.contains(anchor.id())) anchor = null;
            }
        } finally {
            updating = false;
        }
        if (selected != null) {
            if (removed.contains(selected.id())) {
                say(
                        "Selected encounter withdrawn: an object failed to propagate later in the window");
                clearSelection();
            } else if (replaced.containsKey(selected.id()))
                refreshSelected(replaced.get(selected.id()));
        }
        keepSelectionVisible();
        if (engaged && anchor != null && flow != null) {
            int i = sorted.indexOf(anchor);
            if (i >= 0) {
                flow.scrollToTop(i);
                if (anchorY != 0) flow.scrollPixels(-anchorY);
            }
        }
        if (firstShownSec < 0 && !catalogEvents.isEmpty())
            firstShownSec = (System.nanoTime() - runStartedNanos) / 1e9;
    }

    private void finish(Assessment a, List<ConjunctionEvent> fin) {
        currentRunId = null;
        if (a.status == Assessment.Status.COMPLETE) {
            assessment = a;
            carryPlans(a, fin);
            lastComplete = new AssessmentStore.Loaded(a, fin);

            if (fin.size() != foundCount() || !catalogById.keySet().equals(idsOf(fin)))
                show(a, fin);
            else loadScenario(a, fin);
            if (!a.error.isBlank()) problem(a.error);
            if (selected == null) selectTopIfNone();
            var source = a.catalog.sources().getFirst();
            if (source.retryAt() != null)
                notice =
                        "Couldn't update the orbit data. "
                                + failureText(source.message(), source.retryAt())
                                + " These results use the data already on this computer.";
            logRun(a);
        } else {
            assessment = a;
            var back = earlier != null ? earlier : lastComplete;
            if (catalogEvents.isEmpty() && back != null) {
                if (a.status == Assessment.Status.FAILED)
                    notice =
                            "Assessment failed. "
                                    + failureText(a.error, a.retryAt)
                                    + " Showing earlier results.";
                else say("Assessment cancelled; showing earlier results");
                show(back.assessment(), back.events());
            }
        }
        earlier = null;
        if (checked == null) showChecked();
    }

    /** Keeps the plan for close approaches that are the same in the new results. */
    private void carryPlans(Assessment a, List<ConjunctionEvent> latest) {
        if (store == null || store.plans().isEmpty()) return;
        List<ConjunctionEvent> before = new ArrayList<>();
        for (var results : Arrays.asList(lastComplete, earlier))
            if (results != null) before.addAll(results.events());
        try {
            var carried =
                    CarriedPlans.find(
                            store.plans(),
                            before,
                            latest,
                            (e, p) -> p.lead() <= orbitsBefore(e, p.second()));
            store.move(carried.moved());
            if (carried.lost() > 0) problem(lostText(carried.lost()));
        } catch (Exception ex) {
            problem("Your planned changes could not be kept: " + FileProblem.writing(ex));
        }
        refreshRows();
    }

    static String lostText(int n) {
        return fmt(n)
                + (n == 1 ? " change in your plan doesn't" : " changes in your plan don't")
                + " apply to the new assessment: the orbit data changed, or it is too late for the speed change.";
    }

    /** Turns a provider or run error into what happened and when to try again. */
    static String failureText(String error, Instant retryAt) {
        String e = error == null ? "" : error;
        var http = java.util.regex.Pattern.compile("(CelesTrak|Above Us) returned HTTP (\\d+)").matcher(e);
        var offline = java.util.regex.Pattern.compile("(CelesTrak|Above Us) could not be reached").matcher(e);
        String why;
        if (http.find()) {
            String code = http.group(2);
            why =
                    code.equals("403") || code.equals("429")
                            ? http.group(1)
                                    + " refused the download (HTTP "
                                    + code
                                    + "). This usually means the same data was downloaded recently."
                            : http.group(1) + " returned an error (HTTP " + code + ").";
        } else if (offline.find())
            why = offline.group(1) + " could not be reached. Check your internet connection.";
        else {
            why = e.replace("No orbital catalog is available yet: ", "").trim();
            if (why.isEmpty()) why = "The cause is unknown.";
            else if (!why.endsWith(".")) why += ".";
        }
        if (retryAt == null) return why;
        return why
                + (retryAt.isAfter(Instant.now())
                        ? " Try again after " + dataStamp(retryAt) + "."
                        : " You can try again now.");
    }

    private static Set<String> idsOf(List<ConjunctionEvent> l) {
        Set<String> s = new HashSet<>();
        for (var e : l) s.add(e.id());
        return s;
    }

    void showLastComplete() {
        if (lastComplete != null) {
            clearSelection();
            notice = "";
            show(lastComplete.assessment(), lastComplete.events());
        }
    }

    private void logRun(Assessment a) {
        try {
            new RunMetricsLog(folder.resolve("run-metrics.csv"))
                    .append(a, catalogEvents.size(), firstShownSec, runner.screeningThreads());
        } catch (Exception ignored) {
        }
    }

    void refreshAll() {
        applyFilter();
        updateStatus();
        updateViewport();
    }

    void updateStatus() {
        boolean running =
                assessment != null && assessment.status == Assessment.Status.RUNNING;
        windowMenu.setDisable(running);
        runButton.setText(running ? "Cancel" : "Run assessment");
        setClass(runButton, "btn-primary", !running);
        setClass(runButton, "btn-ghost", running);
        progress.setVisible(running);
        progress.setManaged(running);
        updateOptimizeButton();
        // While the plan is worked out, its results would be missing from the file.
        export.setDisable(catalogEvents.isEmpty() || reevaluating != null);
        updateDataTime();
        status.setGraphic(null);
        status.setTooltip(null);
        status.setAccessibleText(null);
        status.setManaged(assessment != null);
        if (assessment == null) {
            status.setText("");
            return;
        }
        Assessment a = assessment;
        double total = a.window.toSeconds(), checked = Math.min(total, a.checkedSec);
        switch (a.status) {
            case RUNNING -> {
                boolean screening = a.catalog != null;
                String text =
                        screening
                                ? checkedText(checked, a.window, catalogEvents.size())
                                : currentStage;
                status.setText("");
                status.setGraphic(steadyText(text));
                status.setAccessibleText(text);
                progress.setProgress(
                        screening ? checked / total : ProgressIndicator.INDETERMINATE_PROGRESS);
            }
            case COMPLETE -> {
                status.setText(windowText(a));
                status.setTooltip(new Tooltip(windowTip(a)));
            }
            case CANCELLED ->
                    status.setText(
                            cancelledText(checked, a.window, catalogEvents.size()));
            case FAILED ->
                    status.setText(
                            catalogEvents.isEmpty()
                                    ? "Failed"
                                    : "Failed. " + failureText(a.error, a.retryAt));
        }
        if (reevaluating != null) status.setText(status.getText() + "\nUpdating with your changes…");
        if (!notice.isEmpty()) status.setText(notice + "\n" + status.getText());
        if (a.status == Assessment.Status.CANCELLED || a.status == Assessment.Status.FAILED) {
            if (lastComplete != null && lastComplete.assessment() != a) {
                Hyperlink back = new Hyperlink("Show last complete");
                back.setOnAction(e -> showLastComplete());
                back.getStyleClass().add("inline-link");
                // A label centers what is below its text; this wide it starts where the text does.
                HBox line = new HBox(back);
                line.prefWidthProperty().bind(status.widthProperty());
                status.setGraphic(line);
                status.setContentDisplay(ContentDisplay.BOTTOM);
            }
        }
    }

    /** The time of the snapshot behind the results on screen, as given by its provider. */
    private void updateDataTime() {
        var c = assessment == null ? null : assessment.catalog;
        String text = dataTimeText(c), tip = dataTimeTip(c);
        String prefix = "Orbit data · ";
        boolean known = text.startsWith(prefix);
        dataTime.setText(known ? text.substring(prefix.length()) : text);
        dataTime.setGraphic(known ? dataTimeName : null);
        setClass(dataTime, "data-time", known);
        dataTime.setAccessibleText(text);
        if (dataTime.getTooltip() == null) dataTime.setTooltip(new Tooltip(tip));
        else dataTime.getTooltip().setText(tip);
    }

    static String dataTimeText(Assessment.CatalogSummary c) {
        if (c == null) return NO_DATA;
        Instant published = c.sources().getFirst().publishedAt();
        return "Orbit data · " + (published == null ? "time not given" : dataStamp(published));
    }

    static String dataTimeTip(Assessment.CatalogSummary c) {
        if (c == null)
            return "Public general perturbations (GP) data is downloaded from CelesTrak when you run an assessment.";
        var s = c.sources().getFirst();
        String provider = s.name().replaceFirst(" GP$", "");
        return "Public general perturbations (GP) data from "
                + provider
                + (c.supplementAdded() > 0
                        ? ", plus " + fmt(c.supplementAdded()) + " objects from Above Us"
                        : "")
                + ". "
                + (s.publishedAt() == null
                        ? provider + " did not give a time for this snapshot."
                        : "The time shown is when " + provider + " says this snapshot was current.")
                + " Data for individual objects can be older than the snapshot."
                + (s.downloadedAt() == null
                        ? ""
                        : "\nDownloaded " + dataStamp(s.downloadedAt()) + ".");
    }

    private final Label dataTimeName = label("Orbit data");

    private static String dataStamp(Instant t) {
        return DateTimeFormatter.ofPattern("d MMM uuuu, HH:mm 'UTC'", Locale.ROOT)
                .withZone(ZoneOffset.UTC)
                .format(t);
    }

    private void updateViewport() {
        if (selected != null) return;
        noradIds.setText("");
        setClass(viewportTitle, "long", false);
        orbitPrimary.setText("");
        orbitSecondary.setText("");
        legend.setVisible(false);
        showFocusButton(false);
        timelineBox.setVisible(false);
        if (assessment == null) {
            viewportTitle.setText("No results yet");
            viewportMeta.setText("");
            return;
        }
        viewportTitle.setText(
                assessment.status == Assessment.Status.RUNNING
                        ? "Screening"
                        : assessment.catalog == null
                                ? "No results yet"
                                : fmt(catalogEvents.size() - changes.replaced().size()) + " encounters");
        viewportMeta.setText(
                assessment.status == Assessment.Status.FAILED && assessment.catalog == null
                        ? ""
                        : windowText(assessment));
    }

    private void showFocusButton(boolean show) {
        focusButton.setVisible(show);
        focusButton.setManaged(show);
    }

    private void selectTopIfNone() {
        if (selected == null && !sorted.isEmpty()) {
            queue.getSelectionModel().select(0);
        }
    }

    private void reselect(ConjunctionEvent e) {
        selected = null;
        int i = sorted.indexOf(e);
        if (i >= 0) {
            queue.getSelectionModel().select(i);
            queue.scrollTo(i);
        }
    }

    void clearSelection() {
        selected = row = null;
        preview = null;
        setPlaying(false);
        orbital.setEvent(null);
        updating = true;
        queue.getSelectionModel().clearSelection();
        updating = false;
        hideInspector();
        updateViewport();
    }

    void select(ConjunctionEvent entry) {
        row = entry;
        ConjunctionEvent e = withoutOwn(entry);
        selected = e;
        preview = null;
        setPlaying(false);
        time.setValue(0);
        orbital.setEvent(e);
        legend.setVisible(true);
        showFocusButton(true);
        timelineBox.setVisible(true);
        showEncounterHeader(e);
        showLegend(null);
        if (inspecting) showInspectorContent();
    }

    private void showEncounterHeader(ConjunctionEvent e) {
        viewportTitle.setText(e.primary() + "\nvs. " + e.secondary());
        setClass(
                viewportTitle,
                "long",
                Math.max(e.primary().length(), e.secondary().length() + 4) > 26);
        noradIds.setText("NORAD " + e.noradA() + " / " + e.noradB() + "  ·");
        showClosestTime();
    }

    /** With the whole plan, like the numbers in the panel. */
    private void showClosestTime() {
        ConjunctionEvent now = withPlan(selected);
        viewportMeta.setText("Closest at " + utc((now == null ? selected : now).tca()));
    }

    /** Shows new numbers for the open close approach; the controls stay as they are. */
    private void refreshSelected(ConjunctionEvent e) {
        double d = dv.speed.get(), l = burnLead.get();
        boolean wasInspecting = inspecting, second = moveSecond.isSelected();
        double offset = time.getValue();
        selected = e;
        orbital.setEvent(e);
        time.setValue(offset);
        showEncounterHeader(e);
        showLegend(null);
        if (wasInspecting) {
            showInspectorContent();
            updating = true;
            if (canMove(e, second)) mover.selectToggle(second ? moveSecond : moveFirst);
            burnLead.set(l);
            limitLead();
            dv.speed.set(d);
            updating = false;
            showNow();
        }
    }

    void showInspector() {
        if (selected == null) return;
        inspecting = true;
        queuePane.setVisible(false);
        inspector.setVisible(true);
        inspector.setManaged(true);
        showInspectorContent();
        TranslateTransition slide = new TranslateTransition(Duration.millis(150), inspector);
        slide.setFromX(28);
        slide.setToX(0);
        slide.play();
        FadeTransition fade = new FadeTransition(Duration.millis(150), inspector);
        fade.setFromValue(.7);
        fade.setToValue(1);
        fade.play();
    }

    void hideInspector() {
        closePopup();
        boolean was = inspecting;
        inspecting = false;
        inspector.setVisible(false);
        inspector.setManaged(false);
        queuePane.setVisible(true);
        shown = wanted = null;
        preview = null;
        clearChecked();
        orbital.clearPreview();
        showLegend(null);
        if (was) queue.requestFocus();
    }

    boolean inspecting() {
        return inspecting;
    }

    /** The numbers at the top of an open close approach, with the whole plan. */
    private void showFacts() {
        ConjunctionEvent after = withPlan(selected);
        // After other changes the objects may no longer come close at all.
        boolean gone = after == null;
        ConjunctionEvent own = selected;
        ConjunctionEvent e = gone ? selected : after;
        boolean changed = planOf(selected) != null && (gone || !sameNumbers(e, selected));
        Label pair = label(e.primary() + "\nvs. " + e.secondary(), "pair-title");
        pair.setWrapText(true);
        pair.setMinHeight(Region.USE_PREF_SIZE);
        pair.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(pair, Priority.ALWAYS);
        Label risk = gone ? label("") : badge(e.pc());
        risk.setMinWidth(Region.USE_PREF_SIZE);
        HBox names = new HBox(12, pair, risk);
        names.setAlignment(Pos.TOP_LEFT);
        VBox heading = new VBox(6, names, label(utc(e.tca()), "mono-metric", "muted"));
        VBox p =
                new VBox(
                        7,
                        titled(
                                label("Collision Probability", "small", "muted"),
                                () -> probabilityHelp(e)),
                        label(gone ? "—" : pc(e.pc()), "mono-metric", "kpi"));
        VBox m =
                new VBox(
                        7,
                        titled(label("Total Miss Distance", "small", "muted"), null),
                        live(
                                () ->
                                        gone
                                                ? "Over " + Units.searchDistance()
                                                : Units.distance(e.missKm()),
                                "mono-metric",
                                "kpi"),
                        live(
                                () -> gone ? "" : Units.passing(e.speedKmS()) + " relative",
                                "mono-metric",
                                "muted"));
        HBox kpis = new HBox(16, p, m);
        HBox.setHgrow(p, Priority.ALWAYS);
        VBox ages =
                new VBox(
                        6,
                        titled(label("ORBIT DATA AGE", "eyebrow"), null),
                        ageRow(e.primary(), e.noradA(), e.elementAgeDaysA()),
                        ageRow(e.secondary(), e.noradB(), e.elementAgeDaysB()));
        double[] rtn = e.rtnKm();
        VBox components =
                new VBox(
                        10,
                        titled(label("MISS DISTANCE BY DIRECTION", "eyebrow"), () -> DIRECTION_HELP),
                        dataRow("Radial", live(() -> Units.signed(rtn[0]), "mono-metric")),
                        dataRow("In-track", live(() -> Units.signed(rtn[1]), "mono-metric")),
                        dataRow("Cross-track", live(() -> Units.signed(rtn[2]), "mono-metric")));
        for (Pane card : List.of(kpis, ages, components)) card.getStyleClass().add("inset-card");
        facts.getChildren().setAll(heading, kpis);
        if (changed)
            facts.getChildren()
                    .add(
                            wrapping(
                                    live(
                                            () ->
                                                    "Without this change: "
                                                            + Units.distance(own.missKm())
                                                            + ", probability "
                                                            + pc(own.pc()),
                                            "muted")));
        facts.getChildren().add(ages);
        if (!gone) facts.getChildren().add(components);
    }

    private static final double SCROLL_GUTTER = 10;

    private void showInspectorContent() {
        ConjunctionEvent e = selected;
        closePopup();
        showFacts();
        updating = true;
        Button back = iconButton("M10 3L5 8l5 5", "Back to close approach list (Esc)");
        back.setOnAction(a -> hideInspector());
        back.setText("Close approaches");
        back.getStyleClass().add("back-button");
        back.setTranslateX(-6);
        clearChecked();
        dv.setAccessibleText("Speed change: slower to the left, faster to the right");
        lead.setBlockIncrement(1);
        lead.setMajorTickUnit(1);
        lead.setMinorTickCount(0);
        lead.setSnapToTicks(true);
        lead.setAccessibleText("Time of the burn, in orbits before the close approach");
        var saved = planOf(e);
        // A plan from an earlier version may move an object that can't.
        boolean usable = saved != null && canMove(e, saved.second());
        boolean movable = !isNew(e) && (canMove(e, false) || canMove(e, true));
        mover.selectToggle(
                (usable ? saved.second() : !canMove(e, false)) ? moveSecond : moveFirst);
        burnLead.set(usable ? saved.lead() : 3);
        limitLead();
        dv.speed.set(usable ? saved.dv() : 0);
        VBox simulation =
                new VBox(9, titled(label("SIMULATE MANEUVER", "eyebrow"), () -> MANEUVER_HELP));
        if (saved != null && !usable)
            simulation
                    .getChildren()
                    .add(
                            wrapping(
                                    live(
                                            () ->
                                                    String.format(
                                                            Locale.ROOT,
                                                            "In plan: %s, %s, %s",
                                                            AboutData.names(e)[
                                                                    saved.second() ? 1 : 0],
                                                            Units.speedChange(saved.dv()),
                                                            orbits(saved.lead())),
                                            "muted")));
        optimizedNote =
                wrapped(
                        "Added by Optimize orbits. The numbers below include the other changes in your plan.");
        showOptimizedNote(saved);
        if (usable) simulation.getChildren().add(optimizedNote);
        if (isNew(e)) {
            simulation
                    .getChildren()
                    .add(
                            wrapped(
                                    "This close approach is there because of a change in your plan. To avoid it, edit that change."));
            ConjunctionEvent cause = causeOf(e);
            if (cause != null) {
                Button open = new Button("Open the change");
                open.getStyleClass().setAll("button", "btn-ghost");
                open.setMaxWidth(Double.MAX_VALUE);
                open.setOnAction(a -> openChange(cause));
                simulation.getChildren().add(open);
            }
        } else if (!movable) simulation.getChildren().add(wrapped(neitherMoves(e)));
        else
            simulation
                    .getChildren()
                    .addAll(
                            moverChoice(e),
                            row(
                                    label("Speed change", "muted"),
                                    spacer(),
                                    dvField,
                                    live(() -> Units.now().speedName, "muted")),
                            dv,
                            row(
                                    label("Slower", "small", "dim"),
                                    spacer(),
                                    label("Faster", "small", "dim")),
                            row(label("Time of burn", "muted"), spacer(), leadText),
                            lead,
                            row(
                                    label("Earlier", "small", "dim"),
                                    spacer(),
                                    label("Close approach  →", "small", "dim")),
                            rule(),
                            dataRow("New collision probability", postPc),
                            dataRow("New miss distance", postMiss),
                            dataRow("Closest approach moves", postShift),
                            rule(),
                            row(
                                    label("Count approaches under", "muted"),
                                    spacer(),
                                    limitField,
                                    live(() -> Units.now().limitName, "muted")),
                            checkedBox);
        showChecked();
        simulation.getStyleClass().add("inset-card");
        inspectorBody.getChildren().setAll(facts, simulation);
        ScrollPane scroll = new ScrollPane(inspectorBody);
        // The scroll bar has a gutter of its own, so the cards line up with the buttons below.
        VBox.setMargin(scroll, new Insets(0, -SCROLL_GUTTER, 0, 0));
        inspectorBody.prefWidthProperty().bind(scroll.widthProperty().subtract(SCROLL_GUTTER));
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        queueBurn.setMaxWidth(Double.MAX_VALUE);
        queueBurn.getStyleClass().setAll("button", "btn-primary", "btn-block");
        queueBurn.setOnAction(a -> savePlan());
        removePlan.setOnAction(a -> removePlan());
        removePlan.setMaxWidth(Double.MAX_VALUE);
        queueBurn.setTooltip(new Tooltip("Keeps this speed change in your plan, on this computer"));
        inspector.getChildren().setAll(back, scroll);
        simulateButton.setMaxWidth(Double.MAX_VALUE);
        simulateButton.getStyleClass().setAll("button", "btn-ghost", "btn-block");
        simulateButton.setOnAction(a -> simulate());
        HBox actions = new HBox(8, queueBurn, simulateButton);
        for (Button b : List.of(queueBurn, simulateButton)) {
            b.setPrefWidth(100);
            HBox.setHgrow(b, Priority.ALWAYS);
        }
        if (movable) inspector.getChildren().add(actions);
        if (movable && store == null)
            inspector
                    .getChildren()
                    .add(
                            wrapped(
                                    "Changes can't be added because your plan can't be opened. Fix the file, then open the app again."));
        inspector.getChildren().add(removePlan);
        updating = false;
        showNow();
    }

    /** The control for choosing which object makes the maneuver. */
    private VBox moverChoice(ConjunctionEvent e) {
        String[] names = AboutData.names(e);
        VBox options = new VBox(2);
        options.getStyleClass().addAll("segmented-control", "stacked");
        for (boolean second : new boolean[] {false, true}) {
            ToggleButton b = second ? moveSecond : moveFirst;
            b.setText(names[second ? 1 : 0]);
            b.setWrapText(true);
            b.setMinHeight(Region.USE_PREF_SIZE);
            b.setMaxWidth(Double.MAX_VALUE);
            b.setDisable(!e.previewable() || !canMove(e, second));
            // A disabled control shows no tooltip of its own.
            StackPane box = new StackPane(b);
            if (!canMove(e, second))
                Tooltip.install(box, new Tooltip(cannotMove(e, second)));
            options.getChildren().add(box);
        }
        return new VBox(7, label("Object to move", "muted"), options);
    }

    private Choice choice() {
        return new Choice(
                selected,
                dv.speed.get(),
                burnLead.get(),
                moveSecond.isSelected());
    }

    /** False when neither object can move or the orbit doesn't allow a simulation. */
    private boolean canSimulate() {
        return selected != null
                && !isNew(selected)
                && inspecting
                && selected.previewable()
                && (canMove(selected, false) || canMove(selected, true))
                && burnLead.get() <= orbitsBefore(selected, moveSecond.isSelected());
    }

    /** Why an object can't maneuver; null if it can, as far as is known. */
    private String cannotMove(ConjunctionEvent e, boolean second) {
        String byName = Maneuverability.cannotMove(second ? e.secondary() : e.primary());
        if (byName != null || scenario == null) return byName;
        return scenario.cannotMove(second ? e.noradB() : e.noradA());
    }

    private boolean canMove(ConjunctionEvent e, boolean second) {
        return cannotMove(e, second) == null;
    }

    private String neitherMoves(ConjunctionEvent e) {
        String a = cannotMove(e, false), b = cannotMove(e, true);
        String[] names = AboutData.names(e);
        return a.equals(b)
                ? "Neither object can maneuver: " + lower(a) + "."
                : "Neither object can maneuver. " + names[0] + ": " + lower(a) + ". " + names[1]
                        + ": " + lower(b) + ".";
    }

    private static String lower(String s) {
        return s.substring(0, 1).toLowerCase(Locale.ROOT) + s.substring(1);
    }

    private static double[] mover(ConjunctionEvent e, boolean second) {
        return second ? e.stateB() : e.stateA();
    }

    /** Seconds from the start of the window to the close approach. */
    private double sinceStart(ConjunctionEvent e) {
        return assessment.secondsUntil(e);
    }

    /** How many orbits there are between the start of the window and the close approach. */
    private double orbitsBefore(ConjunctionEvent e, boolean second) {
        if (assessment == null || !e.previewable()) return 0;
        return sinceStart(e) / TwoBody.periodSec(mover(e, second));
    }

    /** Keeps the burn inside the window, where the orbits are known. */
    private void limitLead() {
        if (selected == null) return;
        double room = orbitsBefore(selected, moveSecond.isSelected());
        int most = (int) Math.min(6, room);
        // The optimizer's burns can be at any time; the others are whole orbits before.
        if (burnLead.get() > room) burnLead.set(Math.max(1, most));
        leadFollowing = true;
        lead.setMin(-Math.max(2, most));
        lead.setValue(-burnLead.get());
        leadFollowing = false;
        lead.setDisable(most < 2);
        dv.setDisable(burnLead.get() > room);
        dvField.setDisable(burnLead.get() > room);
    }

    /** Shows the results for the controls at once, for a close approach that was just opened. */
    private void showNow() {
        shown = wanted = null;
        preview = null;
        showControls();
        if (canSimulate()) {
            Choice c = choice();
            if (c.dv() == 0) apply(c, null);
            else
                try {
                    apply(c, c.event().preview(c.dv(), c.lead(), c.second()));
                } catch (RuntimeException ex) {
                    unavailable(ex.getMessage());
                }
        } else
            unavailable(
                    selected != null && selected.previewable()
                            ? "Too soon: a burn needs at least one orbit between the start of these results and the close approach"
                            : "The simulation doesn't work for this orbit");
        updateQueueButton();
    }

    private void showControls() {
        leadText.setText(orbits(choice().lead()));
    }

    private static String orbits(double n) {
        return String.format(
                Locale.ROOT, n == Math.rint(n) ? "%.0f orbit%s before" : "%.1f orbit%s before",
                n,
                n == 1 ? "" : "s");
    }

    /** Works in the background; the last results stay on screen until the new ones are ready. */
    private void controlsChanged() {
        if (updating || selected == null || !inspecting) return;
        showControls();
        if (checked != null && !checked.choice().equals(choice())) clearChecked();
        if (!canSimulate()) {
            showNow();
            return;
        }
        Choice c = choice();
        if (c.dv() == 0) {
            wanted = null;
            apply(c, null);
        } else if (c.equals(shown)) wanted = null;
        else {
            wanted = c;
            if (!calculating) calculateNext();
        }
        updateQueueButton();
    }

    private void calculateNext() {
        Choice c = wanted;
        if (c == null) return;
        wanted = null;
        calculating = true;
        previewWorker.execute(
                () -> {
                    ManeuverPreview result = null;
                    String error = null;
                    try {
                        result = c.event().preview(c.dv(), c.lead(), c.second());
                    } catch (Exception ex) {
                        error = String.valueOf(ex.getMessage());
                    }
                    var p = result;
                    var why = error;
                    Platform.runLater(
                            () -> {
                                calculating = false;
                                Choice now = canSimulate() ? choice() : null;
                                // Sliders may have moved on, but not to another object or to zero.
                                if (now != null
                                        && now.event() == c.event()
                                        && now.second() == c.second()
                                        && now.dv() != 0
                                        && !now.equals(shown)) {
                                    if (p != null) apply(c, p);
                                    else if (now.equals(c)) unavailable(why);
                                    updateQueueButton();
                                }
                                calculateNext();
                            });
                });
    }

    /** Shows a maneuver's numbers and orbit together; without a speed change, the original ones. */
    private void apply(Choice c, ManeuverPreview p) {
        shown = c;
        preview = p;
        postPc.setTooltip(null);
        postPc.setText(pc(p == null ? c.event().pc() : p.pc()));
        showMiss();
        postShift.setText(p == null ? "no change" : shiftText(p.tcaShiftSec()));
        if (p == null) orbital.clearPreview();
        else orbital.setPreview(p, c.dv(), c.second());
        showLegend(p == null ? null : c.second());
    }

    private void showMiss() {
        postMiss.setText(
                Units.distance(preview == null ? shown.event().missKm() : preview.missKm()));
    }

    private void unavailable(String why) {
        shown = null;
        preview = null;
        postPc.setText("Unavailable");
        postPc.setTooltip(new Tooltip(why));
        postMiss.setText("—");
        postShift.setText("—");
        orbital.clearPreview();
        showLegend(null);
    }

    static String shiftText(double seconds) {
        double s = Math.abs(seconds);
        return (s < .05 ? "under 0.1" : String.format(Locale.ROOT, "%.1f", s))
                + (seconds < 0 ? " s earlier" : " s later");
    }

    /** Names of the orbits on the globe; {@code second} says which is planned, null for neither. */
    private void showLegend(Boolean second) {
        if (selected == null) return;
        boolean a = second != null && !second, b = second != null && second;
        orbitPrimary.setText(selected.primary() + (a ? " (changed)" : ""));
        setClass(orbitPrimary, "planned", a);
        primaryKey.setStroke(a ? OrbitalView.PLAN : OrbitalView.FIRST);
        orbitSecondary.setText(selected.secondary() + (b ? " (changed)" : ""));
        setClass(orbitSecondary, "planned", b);
        secondaryKey.setStroke(b ? OrbitalView.PLAN : OrbitalView.riskColor(selected.tier()));
    }

    private void showOptimizedNote(PlanStore.Plan saved) {
        boolean optimized = saved != null && saved.optimized();
        optimizedNote.setVisible(optimized);
        optimizedNote.setManaged(optimized);
    }

    private void updateQueueButton() {
        if (selected == null) return;
        var saved = planOf(selected);
        showOptimizedNote(saved);
        boolean matches =
                saved != null
                        && saved.second() == moveSecond.isSelected()
                        && Math.abs(saved.dv() - choice().dv()) < 1e-9
                        && Math.abs(saved.lead() - choice().lead()) < 1e-9;
        queueBurn.setText(
                matches
                        ? "✓  In plan"
                        : saved == null ? "Add to plan" : "Update plan");
        setClass(queueBurn, "in-plan", matches);
        queueBurn.setDisable(store == null || preview == null || !choice().equals(shown));
        updateSimulateButton();
        removePlan.setVisible(saved != null);
        removePlan.setManaged(saved != null);
    }

    private void savePlan() {
        if (store == null || preview == null || !choice().equals(shown)) return;
        try {
            store.put(
                    new PlanStore.Plan(
                            planKey(selected),
                            shown.dv(),
                            shown.lead(),
                            Instant.now(),
                            preview.pc(),
                            preview.missKm(),
                            shown.second()));
            refreshRows();
            applyFilter();
            updateQueueButton();
            say("Added to plan" + startOptimizerAgain());
            reevaluate();
        } catch (Exception ex) {
            problem("Could not add to plan: " + FileProblem.writing(ex));
        }
    }

    private void removePlan() {
        if (store == null || selected == null) return;
        var saved = planOf(selected);
        boolean listed = saved != null && !canMove(selected, saved.second());
        try {
            store.remove(planKey(selected));
            refreshRows();
            applyFilter();
            if (selected != null && inspecting) {
                if (listed) showInspectorContent();
                else updateQueueButton();
            }
            say("Removed from plan" + (saved == null || saved.optimized() ? "" : startOptimizerAgain()));
            reevaluate();
        } catch (Exception ex) {
            problem("Could not remove from plan: " + FileProblem.writing(ex));
        }
    }

    static final String DIRECTION_HELP =
            "Where the second object is, as seen from the first, at the closest point. Also called RTN (radial, transverse, normal).\n\n"
                    + "Radial: + is farther from Earth, − is closer.\n"
                    + "In-track: + is ahead, − is behind, roughly along the first object's path.\n"
                    + "Cross-track: sideways, out of the first object's orbital plane.";
    static final String MANEUVER_HELP =
            "Shows what would happen if one of the objects sped up or slowed down a little, 1 to 6 of its own orbits before the close approach. Debris, rocket bodies, inactive satellites and docked objects can't maneuver. "
                    + "The collision probability is recalculated with the same assumptions, and a burn can make it higher.\n\n"
                    + "The numbers beside the sliders are a quick estimate for these two objects. Simulate calculates the new orbit in full and checks it against every object, together with the rest of your plan. When a change is in your plan, all close approaches of that satellite are calculated again and the lists show the new results.\n\n"
                    + "Nothing is sent to any spacecraft.";

    static String probabilityHelp(ConjunctionEvent e) {
        String odds = oddsText(e.pc());
        return "The estimated chance that the two objects collide on this pass."
                + (odds.isEmpty() ? "" : " " + odds)
                + String.format(
                        Locale.ROOT,
                        "\n\nPublic orbit data doesn't include its own uncertainty or object sizes, so the app assumes typical values, including a combined radius of %s. Use it to rank close approaches, not as a verified risk.",
                        Units.length(e.radiusKm()));
    }

    /** "3.81×10⁻⁴ is about 1 in 2,600."; empty when the probability is unknown or below 10⁻¹². */
    static String oddsText(Double pc) {
        if (pc == null || pc < 1e-12) return "";
        var n = new java.math.BigDecimal(1 / pc).round(new java.math.MathContext(2));
        String text;
        if (n.doubleValue() < 1e6)
            text = n.doubleValue() < 10 ? n.stripTrailingZeros().toPlainString() : fmt(n.longValue());
        else {
            int step = n.doubleValue() >= 1e12 ? 12 : n.doubleValue() >= 1e9 ? 9 : 6;
            text =
                    n.movePointLeft(step).stripTrailingZeros().toPlainString()
                            + (step == 12 ? " trillion" : step == 9 ? " billion" : " million");
        }
        return pc(pc) + " is about 1 in " + text + ".";
    }

    /** A heading with a small "?" button that opens the help text beside it. */
    private HBox titled(Label title, Supplier<String> help) {
        HBox h = new HBox(6, title);
        h.setAlignment(Pos.CENTER_LEFT);
        h.setMinHeight(18);
        if (help == null) return h;
        Button b = new Button("?");
        b.getStyleClass().add("help-button");
        b.setAccessibleText("Help: " + title.getText());
        b.setOnAction(e -> openPopup(b, help.get()));
        h.getChildren().add(b);
        return h;
    }

    private void openPopup(Node source, String text) {
        closePopup();
        Label card = label(text, "help-popup");
        card.setWrapText(true);
        card.setMaxWidth(320);
        card.setFocusTraversable(true);
        Pane layer = new Pane(card);
        // A click outside closes the pop-up and does nothing else.
        layer.setOnMousePressed(
                e -> {
                    if (e.getTarget() == layer) closePopup();
                    e.consume();
                });
        for (var type : List.of(MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED, MouseEvent.MOUSE_DRAGGED))
            layer.addEventHandler(type, MouseEvent::consume);
        layer.setOnScroll(e -> e.consume());
        popup = layer;
        popupSource = source;
        shell.getChildren().add(layer);
        layer.applyCss();
        double width = Math.min(320, card.prefWidth(-1)), height = card.prefHeight(width);
        card.resize(width, height);
        card.setPrefSize(width, height);
        Bounds at = shell.sceneToLocal(source.localToScene(source.getBoundsInLocal()));
        double y = at.getMaxY() + 6;
        if (y + height > shell.getHeight() - 8) y = at.getMinY() - 6 - height;
        card.setLayoutX(
                Math.max(8, Math.min(shell.getWidth() - width - 16, at.getMinX() - width / 2)));
        card.setLayoutY(Math.max(8, Math.min(shell.getHeight() - height - 8, y)));
        shell.widthProperty().addListener(popupResize);
        shell.heightProperty().addListener(popupResize);
        card.requestFocus();
    }

    private final javafx.beans.InvalidationListener popupResize = o -> closePopup();

    void closePopup() {
        if (popup == null) return;
        Pane layer = popup;
        popup = null;
        shell.widthProperty().removeListener(popupResize);
        shell.heightProperty().removeListener(popupResize);
        shell.getChildren().remove(layer);
        if (popupSource.getScene() != null) popupSource.requestFocus();
        popupSource = null;
    }

    private static HBox ageRow(String name, int norad, double days) {
        Label who = label(name), id = label(String.valueOf(norad), "mono-metric", "dim");
        who.setTooltip(new Tooltip(name));
        id.setMinWidth(Region.USE_PREF_SIZE);
        id.setTooltip(new Tooltip("NORAD catalog ID"));
        Label age = label(String.format(Locale.ROOT, "%.1f days", Math.abs(days)), "mono-metric");
        age.setMinWidth(Region.USE_PREF_SIZE);
        age.setTooltip(
                new Tooltip("Time between this object's orbit data and the closest approach"));
        return row(who, id, spacer(), age);
    }

    private void shortcut(KeyEvent e) {
        if (about != null) {
            if (e.isShortcutDown() && (e.getCode() == KeyCode.R || e.getCode() == KeyCode.F))
                closeAbout();
            else {
                about.key(e);
                return;
            }
        }
        if (optimizerOpen()) {
            if (e.isShortcutDown() && (e.getCode() == KeyCode.R || e.getCode() == KeyCode.F))
                closeOptimizer();
            else {
                if (e.getCode() == KeyCode.ESCAPE) {
                    closeOptimizer();
                    e.consume();
                }
                return;
            }
        }
        if (popup != null) {
            // The pop-up takes the keyboard; app shortcuts close it and then work as usual.
            boolean app = e.isShortcutDown() && !e.getCode().isModifierKey();
            if (app
                    || List.of(KeyCode.ESCAPE, KeyCode.ENTER, KeyCode.SPACE, KeyCode.TAB)
                            .contains(e.getCode())) closePopup();
            if (!app) {
                e.consume();
                return;
            }
        }
        if (e.getCode() == KeyCode.ENTER && e.getTarget() instanceof ButtonBase b) {
            b.fire();
            e.consume();
            return;
        }
        if (e.isShortcutDown() && e.getCode() == KeyCode.R) {
            if (assessment != null && assessment.status == Assessment.Status.RUNNING) cancelRun();
            else runAssessment();
            e.consume();
            return;
        }
        if (MAC && e.isMetaDown() && e.isControlDown() && e.getCode() == KeyCode.F) {
            toggleMaximized();
            e.consume();
            return;
        }
        if (e.isShortcutDown() && e.getCode() == KeyCode.F) {
            if (inspecting) hideInspector();
            search.requestFocus();
            search.selectAll();
            e.consume();
            return;
        }
        if (e.getCode() == KeyCode.ESCAPE) {
            if (e.getTarget() == search && !search.getText().isEmpty()) search.clear();
            else hideInspector();
            e.consume();
            return;
        }
        if (e.getTarget() instanceof ToggleButton t && t.getToggleGroup() == mover) {
            // The arrow keys switch between the two objects.
            ToggleButton other =
                    e.getCode() == KeyCode.UP
                            ? moveFirst
                            : e.getCode() == KeyCode.DOWN ? moveSecond : null;
            if (other != null) {
                if (!other.isDisabled()) {
                    other.fire();
                    other.requestFocus();
                }
                e.consume();
            }
            if (e.getCode() != KeyCode.ESCAPE) return;
        }
        if (e.getTarget() instanceof Slider
                || e.getTarget() instanceof TextInputControl
                || e.getTarget() instanceof ComboBoxBase<?>) return;
        if (e.getCode() == KeyCode.SPACE && !(e.getTarget() instanceof ButtonBase)) {
            togglePlay();
            e.consume();
        } else if (e.getCode() == KeyCode.ENTER && !inspecting) {
            showInspector();
            e.consume();
        } else if (e.getCode() == KeyCode.UP || e.getCode() == KeyCode.DOWN) {
            if (sorted.isEmpty()) return;
            int i =
                    queue.getSelectionModel().getSelectedIndex()
                            + (e.getCode() == KeyCode.UP ? -1 : 1);
            i = Math.max(0, Math.min(queue.getItems().size() - 1, i));
            queue.getSelectionModel().select(i);
            queue.scrollTo(i);
            e.consume();
        }
    }

    /** Reads the orbit data behind finished results, which simulating and optimizing need. */
    private void loadScenario(Assessment a, List<ConjunctionEvent> list) {
        if (a.key.equals(scenarioKey) && a.complete()) return;
        dropScenario();
        if (!a.complete() || a.catalog == null) return;
        scenarioKey = a.key;
        scenarioProblem = "Reading the orbit data";
        runner.compute(
                () -> {
                    AssessedScenario loaded = null;
                    String why = "";
                    try {
                        loaded = AssessedScenario.load(catalogService, a, list).orElse(null);
                        if (loaded == null)
                            why =
                                    "Newer orbit data has replaced the data behind these results. Run a new assessment first.";
                    } catch (Exception | LinkageError ex) {
                        why = "The orbit data can't be read: " + ex.getMessage();
                    }
                    AssessedScenario ready = loaded;
                    String problem = why;
                    Platform.runLater(
                            () -> {
                                if (!a.key.equals(scenarioKey)) return;
                                scenario = ready == null ? null : ready.scenario();
                                eventOf = ready == null ? Map.of() : ready.eventOf();
                                scenarioProblem = problem;
                                updateOptimizeButton();
                                // Now it is known which objects are active or docked.
                                if (inspecting && selected != null) refreshSelected(selected);
                                reevaluate();
                            });
                    return null;
                });
    }

    /** Goes back to the assessment's own results. */
    private void forgetChanges() {
        if (reevaluating != null) reevaluating.set(true);
        reevaluating = null;
        putChanges(PlannedChanges.NONE);
    }

    private void putChanges(PlannedChanges next) {
        updating = true;
        if (!changes.events().isEmpty())
            catalogEvents.removeAll(new HashSet<>(changes.events()));
        changes = next;
        withOthers.clear();
        othersKnown = List.of();
        catalogEvents.addAll(next.events());
        updating = false;
        sortRows();
        refreshRows();
    }

    /** Works out all close approaches of the satellites with a planned change again. */
    void reevaluate() {
        if (scenario == null) return;
        if (reevaluating != null) reevaluating.set(true);
        reevaluating = null;
        List<Burn> burns = List.copyOf(plannedBurns(p -> true, null).values());
        if (burns.isEmpty()) {
            showChanges(PlannedChanges.NONE);
            return;
        }
        var stop = new java.util.concurrent.atomic.AtomicBoolean();
        reevaluating = stop;
        Scenario s = scenario;
        Instant start = assessment.windowStart;
        Set<Integer> moved = new HashSet<>();
        for (Burn b : burns) moved.add(b.noradId());
        List<ConjunctionEvent> old =
                found().stream()
                        .filter(e -> moved.contains(e.noradA()) || moved.contains(e.noradB()))
                        .toList();
        updateStatus();
        runner.compute(
                () -> {
                    PlannedChanges result = null;
                    String why = null;
                    try {
                        result =
                                PlannedChanges.of(
                                        start, old, s.conjunctionsWith(burns, stop::get, null), s::name);
                    } catch (CancellationException ex) {
                        return null;
                    } catch (Exception ex) {
                        why = ex.getMessage();
                    }
                    PlannedChanges done = result;
                    String failed = why;
                    Platform.runLater(
                            () -> {
                                if (reevaluating != stop) return;
                                reevaluating = null;
                                showChanges(done == null ? PlannedChanges.NONE : done);
                                if (done == null)
                                    problem(
                                            "The lists don't include your changes: they couldn't be calculated. "
                                                    + failed);
                            });
                    return null;
                });
    }

    private void showChanges(PlannedChanges next) {
        ConjunctionEvent open = original(row), was = selected;
        putChanges(next);
        if (was != null && open == null) clearSelection();
        else if (was != null) {
            row = open;
            ConjunctionEvent e = withoutOwn(open);
            if (sameNumbers(e, was)) {
                // Nothing else changed, so what is on screen, such as a simulation, stays.
                if (e != was && e != open) {
                    withOthers.clear();
                    othersKnown = List.of();
                }
                if (was != open) withOthers.put(was, open);
                showClosestTime();
                if (inspecting) showFacts();
            } else refreshSelected(e);
        }
        applyFilter();
        updateStatus();
        updateViewport();
        if (selected == null) selectTopIfNone();
    }

    private static boolean sameNumbers(ConjunctionEvent a, ConjunctionEvent b) {
        return a == b
                || a.id().equals(b.id())
                        && a.tca().equals(b.tca())
                        && Arrays.equals(a.stateA(), b.stateA())
                        && Arrays.equals(a.stateB(), b.stateB());
    }

    /** The planned change behind an approach that wasn't there before. */
    private ConjunctionEvent causeOf(ConjunctionEvent e) {
        for (var planned : plannedBurns(p -> true, null).entrySet())
            if (e.noradA() == planned.getValue().noradId()
                    || e.noradB() == planned.getValue().noradId()) return planned.getKey();
        return null;
    }

    private void openChange(ConjunctionEvent planned) {
        showAllPlanned();
        queue.getSelectionModel().select(planned);
        queue.scrollTo(planned);
        showInspector();
    }

    private void dropScenario() {
        forgetChanges();
        clearChecked();
        if (optimizing != null) optimizing.set(true);
        optimizing = null;
        if (optimizer != null) optimizer.clear();
        scenario = null;
        eventOf = Map.of();
        scenarioKey = "";
        scenarioProblem = "Run an assessment first";
        updateOptimizeButton();
    }

    /** Why simulating and optimizing don't work now. */
    private String scenarioProblem() {
        if (assessment != null && assessment.status == Assessment.Status.RUNNING)
            return "Wait until the assessment is finished";
        return scenarioProblem.isEmpty() ? "Run an assessment first" : scenarioProblem;
    }

    /** Checks the plan on screen, together with the rest of the plan, against every object. */
    void simulate() {
        if (simulating != null) {
            clearChecked();
            return;
        }
        if (scenario == null || shown == null || shown.dv() == 0 || !shown.equals(choice())) return;
        Choice c = shown;
        Scenario s = scenario;
        List<Burn> others = plannedBurns(p -> true, original(c.event())).values().stream().toList();
        List<Burn> all = new ArrayList<>(others);
        all.add(burn(original(c.event()), c.dv(), c.lead(), c.second()));
        clearChecked();
        var stop = new java.util.concurrent.atomic.AtomicBoolean();
        simulating = stop;
        int parts = others.isEmpty() ? 1 : 2;
        updateSimulateButton();
        runner.compute(
                () -> {
                    Checked result = null;
                    String why = null;
                    try {
                        List<Approach> before =
                                others.isEmpty()
                                        ? s.approaches()
                                        : s.approachesWith(others, stop::get, d -> simulated(stop, d / 2));
                        List<Approach> after =
                                s.approachesWith(
                                        all,
                                        stop::get,
                                        d -> simulated(stop, (parts - 1 + d) / parts));
                        result = new Checked(c, before, after, others.size());
                    } catch (CancellationException ex) {
                        return null;
                    } catch (Exception ex) {
                        why = ex.getMessage();
                    }
                    Checked done = result;
                    String failed = why;
                    Platform.runLater(
                            () -> {
                                if (simulating != stop) return;
                                simulating = null;
                                checked = done;
                                showChecked();
                                updateSimulateButton();
                                if (done == null) problem("Simulation failed: " + failed);
                            });
                    return null;
                });
    }

    private void simulated(java.util.concurrent.atomic.AtomicBoolean job, double part) {
        Platform.runLater(
                () -> {
                    if (simulating == job)
                        simulateButton.setText(
                                String.format(Locale.ROOT, "Cancel · %.0f%%", part * 100));
                });
    }

    private Burn burn(ConjunctionEvent e, double dv, double lead, boolean second) {
        return new Burn(
                second ? e.noradB() : e.noradA(),
                // Whole milliseconds, so that a plan read from the file gives the same burn.
                Math.max(
                        0,
                        Math.round(
                                        (sinceStart(e) - lead * TwoBody.periodSec(mover(e, second)))
                                                * 1000)
                                / 1000.0),
                dv);
    }

    /** The planned burns for these results that are possible, by their close approach. */
    private Map<ConjunctionEvent, Burn> plannedBurns(
            Predicate<PlanStore.Plan> which, ConjunctionEvent except) {
        Map<ConjunctionEvent, Burn> burns = new LinkedHashMap<>();
        if (store == null || store.plans().isEmpty()) return burns;
        var plans = store.plans();
        for (ConjunctionEvent e : found()) {
            if (e == except) continue;
            var p = plans.get(e.planKey());
            if (p != null
                    && which.test(p)
                    && canMove(e, p.second())
                    && p.lead() <= orbitsBefore(e, p.second()))
                burns.put(e, burn(e, p.dv(), p.lead(), p.second()));
        }
        return burns;
    }

    /** Puts the optimizer's changes in the plan, in place of those from an earlier run. */
    private int plan(GreedyOptimizer.Result r) {
        if (store == null) {
            problem("The changes can't be added to the plan: the plan file can't be used");
            return 0;
        }
        Map<ObjectPair, List<Approach>> after = new HashMap<>();
        for (Approach p : r.approaches())
            after.computeIfAbsent(p.pair(), k -> new ArrayList<>()).add(p);
        List<PlanStore.Plan> plans = new ArrayList<>();
        for (var m : r.moves()) {
            ConjunctionEvent e = eventOf.get(m.reason());
            boolean second = m.burn().noradId() == e.noradB();
            double lead =
                    (sinceStart(e) - m.burn().atSec()) / TwoBody.periodSec(mover(e, second));
            Approach now =
                    Approach.nearest(
                            after.getOrDefault(m.reason().pair(), List.of()),
                            m.reason().tcaSec());
            double miss =
                    now != null
                            ? now.missKm()
                            : e.preview(m.burn().dvMps(), lead, second).missKm();
            plans.add(
                    new PlanStore.Plan(
                            e.planKey(),
                            m.burn().dvMps(),
                            lead,
                            Instant.now(),
                            null,
                            miss,
                            second,
                            true));
        }
        return replaceOptimized(plans) ? plans.size() : 0;
    }

    private boolean replaceOptimized(List<PlanStore.Plan> plans) {
        PlanStore.Plan before = planOf(selected);
        try {
            store.replaceOptimized(plans);
        } catch (Exception ex) {
            problem("Could not change the plan: " + FileProblem.writing(ex));
            return false;
        }
        refreshRows();
        applyFilter();
        if (inspecting && selected != null) {
            // The controls show the optimizer's change, not what they were set to before.
            PlanStore.Plan now = planOf(selected);
            if (before != null && before.optimized() || now != null && now.optimized())
                showInspectorContent();
            else refreshSelected(selected);
        }
        reevaluate();
        return true;
    }

    private void showPlanned() {
        closeOptimizer();
        showAllPlanned();
    }

    private void showAllPlanned() {
        hideInspector();
        search.clear();
        timeBox.getSelectionModel().select(Window.ALL);
        setFilter(4);
    }

    private void removeOptimized() {
        if (!replaceOptimized(List.of())) return;
        optimizer.clear();
        say("Removed from plan");
    }

    /** Stops a running simulation and removes its results. */
    private void clearChecked() {
        if (simulating != null) simulating.set(true);
        simulating = null;
        checked = null;
        showChecked();
        updateSimulateButton();
    }

    private void showChecked() {
        checkedBox.getChildren().clear();
        if (checked == null || scenario == null) {
            checkedBox
                    .getChildren()
                    .add(
                            wrapped(
                                    scenario == null
                                            ? "Simulate isn't available. " + scenarioProblem()
                                            : "Simulate checks the new path against every object."));
            return;
        }
        var e = checked.choice().event();
        var c = scenario.change(checked.before(), checked.after(), limitKm.get());
        Approach now =
                Approach.nearest(
                        checked.after().stream()
                                .filter(p -> p.has(e.noradA()) && p.has(e.noradB()))
                                .toList(),
                        sinceStart(e));
        checkedBox
                .getChildren()
                .addAll(
                        dataRow(
                                countLabel(limitKm.get()), fmt(c.before()) + " → " + fmt(c.after())),
                        dataRow("Resolved", fmt(c.resolved())),
                        dataRow("New", fmt(c.created())),
                        dataRow(
                                "This close approach",
                                Units.distance(e.missKm())
                                        + " → "
                                        + (now == null ? "over " + Units.searchDistance() : Units.distance(now.missKm()))));
        if (checked.others() > 0)
            checkedBox
                    .getChildren()
                    .add(
                            wrapped(
                                    "Both counts include the "
                                            + (checked.others() == 1
                                                    ? "other change in your plan."
                                                    : fmt(checked.others())
                                                            + " other changes in your plan.")));
    }

    static String countLabel(double limitKm) {
        return "Approaches under " + Units.limit(limitKm);
    }

    private void updateSimulateButton() {
        if (simulating != null) {
            simulateButton.setText("Cancel");
            simulateButton.setDisable(false);
            return;
        }
        simulateButton.setText("Simulate");
        simulateButton.setDisable(
                scenario == null
                        || optimizing != null
                        || selected == null
                        || preview == null
                        || !choice().equals(shown));
    }

    private void updateOptimizeButton() {
        optimizeButton.setDisable(scenario == null);
        nameOptimizeButton();
        // A disabled button shows no tooltip of its own.
        String tip =
                scenario != null
                        ? "Find small speed changes that keep objects apart"
                        : scenarioProblem();
        if (optimizeTip.getText().isEmpty()) Tooltip.install(optimizeBox, optimizeTip);
        optimizeTip.setText(tip);
    }

    private final Tooltip optimizeTip = new Tooltip();

    boolean optimizerOpen() {
        return optimizer != null && optimizer.getParent() != null;
    }

    OptimizePane showOptimizer() {
        if (optimizer == null) {
            optimizer =
                    new OptimizePane(
                            limitKm,
                            icon("M4 4l8 8 M12 4l-8 8"),
                            this::optimize,
                            this::closeOptimizer,
                            this::showPlanned,
                            this::removeOptimized,
                            id -> scenario == null ? "" : scenario.name(id));
            nameField(optimizer.limit);
            nameField(optimizer.max);
        }
        closePopup();
        if (!optimizerOpen()) shell.getChildren().add(optimizer);
        shell.getScene().focusOwnerProperty().addListener(keepOptimizerFocus);
        optimizer.start.requestFocus();
        return optimizer;
    }

    /** Closes the window; a search that is running goes on. */
    void closeOptimizer() {
        shell.getScene().focusOwnerProperty().removeListener(keepOptimizerFocus);
        shell.getChildren().remove(optimizer);
        optimizeButton.requestFocus();
    }

    private final javafx.beans.value.ChangeListener<Node> keepOptimizerFocus =
            (o, a, b) -> {
                for (Node n = b; n != null; n = n.getParent()) if (n == optimizer) return;
                Platform.runLater(
                        () -> {
                            if (optimizerOpen()) optimizer.start.requestFocus();
                        });
            };

    /** The limits of the search that is running. */
    private GreedyOptimizer.Limits optimizerLimits;

    /** After a change to the user's own plan, which the running search doesn't know about. */
    private String startOptimizerAgain() {
        if (optimizing == null) return "";
        optimizing.set(true);
        optimizing = null;
        optimize(optimizerLimits);
        return ". Optimize orbits started again to include this.";
    }

    /** Starts the search, or cancels the one that is running. */
    void optimize() {
        if (optimizing != null) {
            optimizing.set(true);
            optimizing = null;
            optimizer.clear();
            updateOptimizeButton();
            updateSimulateButton();
            return;
        }
        optimize(new GreedyOptimizer.Limits(limitKm.get(), optimizer.maxSpeed.get()));
    }

    private void optimize(GreedyOptimizer.Limits limits) {
        if (scenario == null) return;
        clearChecked();
        var stop = new java.util.concurrent.atomic.AtomicBoolean();
        optimizing = stop;
        optimizerLimits = limits;
        Scenario s = scenario;
        String burnAt =
                stamp(
                        "d MMM HH:mm 'UTC'",
                        assessment.windowStart.plusSeconds((long) GreedyOptimizer.BURN_AT_SEC));
        var kept = plannedBurns(p -> !p.optimized(), null);
        List<GreedyOptimizer.Move> planned = new ArrayList<>();
        eventOf.forEach(
                (reason, e) -> {
                    if (kept.containsKey(e))
                        planned.add(new GreedyOptimizer.Move(kept.get(e), reason));
                });
        optimizer.running(true);
        optimizer.at("Starting", 0);
        updateOptimizeButton();
        updateSimulateButton();
        long[] last = {0};
        runner.compute(
                () -> {
                    GreedyOptimizer.Result result = null;
                    String why = null;
                    try {
                        result =
                                GreedyOptimizer.run(
                                        s,
                                        planned,
                                        limits,
                                        stop::get,
                                        (doing, part) -> {
                                            long now = System.nanoTime();
                                            if (now - last[0] < 100_000_000L) return;
                                            last[0] = now;
                                            Platform.runLater(
                                                    () -> {
                                                        if (optimizing == stop)
                                                            optimizer.at(doing, part);
                                                    });
                                        });
                    } catch (CancellationException ex) {
                        return null;
                    } catch (Exception ex) {
                        why = ex.getMessage();
                    }
                    GreedyOptimizer.Result done = result;
                    String failed = why;
                    Platform.runLater(
                            () -> {
                                if (optimizing != stop) return;
                                optimizing = null;
                                updateOptimizeButton();
                                updateSimulateButton();
                                if (done == null) optimizer.message("It didn't work: " + failed);
                                else {
                                    int added = plan(done);
                                    optimizer.show(done, limits.missKm(), added, burnAt);
                                    if (!optimizerOpen()) say(fmt(added) + " changes added to plan");
                                }
                            });
                    return null;
                });
    }

    private void togglePlay() {
        if (selected == null) return;
        setPlaying(!playing);
    }

    private void setPlaying(boolean on) {
        playing = on;
        play.setGraphic(icon(on ? "M5 3v10 M11 3v10" : "M5 3l8 5-8 5z"));
        if (on) animator.start();
        else animator.stop();
    }

    void showAbout() {
        closeAbout();
        closePopup();
        about =
                new AboutData(
                        assessment,
                        foundCount(),
                        selected,
                        technicalText(),
                        icon("M4 4l8 8 M12 4l-8 8"),
                        this::openLink,
                        this::closeAbout);
        shell.getChildren().add(about);
        shell.getScene().focusOwnerProperty().addListener(keepFocus);
        about.close.requestFocus();
    }

    void closeAbout() {
        if (about == null) return;
        shell.getScene().focusOwnerProperty().removeListener(keepFocus);
        shell.getChildren().remove(about);
        about = null;
        aboutButton.requestFocus();
    }

    /** While "About this data" is open, the keyboard doesn't reach the app underneath. */
    private final javafx.beans.value.ChangeListener<Node> keepFocus =
            (o, a, b) -> {
                for (Node n = b; n != null; n = n.getParent()) if (n == about) return;
                Platform.runLater(
                        () -> {
                            if (about != null) about.close.requestFocus();
                        });
            };

    /** The command that opens an address in the browser. */
    List<String> browser =
            System.getProperty("os.name").startsWith("Mac")
                    ? List.of("open")
                    : System.getProperty("os.name").startsWith("Windows")
                            ? List.of("rundll32", "url.dll,FileProtocolHandler")
                            : List.of("xdg-open");

    private void openLink(String url, Runnable failed) {
        List<String> command = new ArrayList<>(browser);
        command.add(url);
        Thread t =
                new Thread(
                        () -> {
                            boolean opened;
                            try {
                                Process p =
                                        new ProcessBuilder(command)
                                                .redirectErrorStream(true)
                                                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                                                .start();
                                // Some systems keep the command running as long as the browser.
                                opened = !p.waitFor(10, TimeUnit.SECONDS) || p.exitValue() == 0;
                            } catch (Exception ex) {
                                opened = false;
                            }
                            if (!opened) Platform.runLater(failed);
                        },
                        "open-link");
        t.setDaemon(true);
        t.start();
    }

    /** Everything about the run that only matters for checking or reporting a problem. */
    String technicalText() {
        StringBuilder b = new StringBuilder();
        b.append("Model ID: ").append(Assessment.MODEL_VERSION).append('\n');
        if (assessment != null && assessment.catalog != null) {
            Assessment a = assessment;
            b.append("Cache key: ").append(a.key).append('\n');
            b.append("Content ID: ").append(a.catalog.contentId()).append('\n');
            b.append("Window start: ").append(a.windowStart).append('\n');
            if (a.timings != null) {
                var t = a.timings;
                b.append(
                        String.format(
                                Locale.ROOT,
                                "Stage timings: catalog %.1f s, first result %.1f s, screening %.1f s (propagation %.1f s, filter %.1f s, refinement %.1f s), ranking %.1f s, total %.1f s%nPeak heap: %d MB%n",
                                t.catalogSec(),
                                t.firstResultSec(),
                                t.screeningSec(),
                                t.propagateSec(),
                                t.filterSec(),
                                t.refineSec(),
                                t.riskSec(),
                                t.totalSec(),
                                t.peakHeapMb()));
            }
            if (!a.error.isBlank()) b.append("Message: ").append(a.error).append('\n');
            for (var s : a.catalog.sources()) {
                b.append('\n').append(s.name()).append(" (").append(s.feedId()).append(")\n");
                b.append("Status: ").append(s.status());
                if (s.message() != null && !s.message().isBlank())
                    b.append(", ").append(s.message());
                b.append('\n');
                Map<String, Object> facts = new LinkedHashMap<>();
                facts.put("Snapshot ID", s.version());
                facts.put("SHA-256", s.sha256());
                facts.put("Provider time", s.publishedAt());
                facts.put("Upstream retrieval", s.upstreamRetrievedAt());
                facts.put("Downloaded", s.downloadedAt());
                facts.put("Last check", s.lastCheckAt());
                facts.put("Not before", s.retryAt());
                facts.forEach(
                        (k, v) -> {
                            if (v != null) b.append(k).append(": ").append(v).append('\n');
                        });
                b.append("Records: ").append(fmt(s.objectCount()));
                b.append(", used: ").append(fmt(s.used())).append('\n');
            }
        }
        section(b, "Assessment", assessmentText());
        section(b, "Orbit data", sourcesText());
        if (selected != null) section(b, "Selected close approach", selectedText());
        section(b, "Model", ModelNotes.MODEL);
        section(b, "Maneuvers and the plan", ModelNotes.PLANS);
        section(b, "3D view", ModelNotes.VIEW);
        section(b, "Validation", ModelNotes.VALIDATION);
        return b.toString().trim();
    }

    private static void section(StringBuilder b, String title, String text) {
        b.append("\n").append(title.toUpperCase(Locale.ROOT)).append('\n');
        b.append(text.trim()).append('\n');
    }

    private static Label wrapped(String text) {
        return wrapping(label(text, "muted"));
    }

    private static Label wrapping(Label l) {
        l.setWrapText(true);
        l.setMinHeight(Region.USE_PREF_SIZE);
        return l;
    }

    String assessmentText() {
        if (assessment == null) return "No assessment has been run on this computer yet.";
        Assessment a = assessment;
        StringBuilder b = new StringBuilder();
        b.append(
                String.format(
                        Locale.ROOT,
                        "Status: %s. Window %s to %s (%d h). Close approaches within %.0f km; filter step %.0f s, SGP4 sampled every %.0f s and refined with exact SGP4 to the time of closest approach.",
                        a.status.name().toLowerCase(Locale.ROOT),
                        utc(a.windowStart),
                        utc(a.windowEnd()),
                        a.window.toHours(),
                        Assessment.THRESHOLD_KM,
                        Assessment.STEP_SEC,
                        Assessment.SAMPLE_SEC));
        if (a.status != Assessment.Status.COMPLETE)
            b.append(
                    String.format(
                            Locale.ROOT,
                            " Checked %s of %d h: partial results do not cover the rest of the window.",
                            hours(Math.min(a.checkedSec, a.window.toSeconds())),
                            a.window.toHours()));
        b.append(
                String.format(
                        Locale.ROOT,
                        " %s encounters retained; none are truncated.",
                        fmt(foundCount())));
        if (a.timings != null && a.timings.totalSec() > 0) {
            var t = a.timings;
            b.append(
                    String.format(
                            Locale.ROOT,
                            " Measured: catalog %.1f s, first result %.1f s, screening %.1f s, ranking %.1f s, total %.1f s; peak heap ≈ %d MB; %d objects failed to propagate and were excluded.",
                            t.catalogSec(),
                            t.firstResultSec(),
                            t.screeningSec(),
                            t.riskSec(),
                            t.totalSec(),
                            t.peakHeapMb(),
                            t.failedObjects()));
        }
        b.append("\nCache key ")
                .append(a.key)
                .append(" · model ")
                .append(Assessment.MODEL_VERSION)
                .append(
                        ". Results are reused only for the same snapshot content, exact window, settings and model.");
        return b.toString();
    }

    String sourcesText() {
        StringBuilder b = new StringBuilder();
        if (assessment != null && assessment.catalog != null) {
            var c = assessment.catalog;
            b.append(
                    String.format(
                            Locale.ROOT,
                            "%s objects screened (content %s). Element age at window start: median %.1f d; ",
                            fmt(c.objects()),
                            c.contentId().substring(0, 16),
                            c.medianAgeDays()));
            c.ageBands().forEach((k, v) -> b.append(k).append(' ').append(fmt(v)).append("; "));
            b.append('\n');
            for (var s : c.sources()) {
                b.append("\n")
                        .append(s.name())
                        .append(" — ")
                        .append(s.status().toLowerCase(Locale.ROOT))
                        .append(
                                s.message() == null || s.message().isBlank()
                                        ? ""
                                        : ": " + s.message())
                        .append('\n');
                if (s.version() != null) b.append("Snapshot ").append(s.version());
                if (s.publishedAt() != null)
                    b.append(" · provider time ").append(utc(s.publishedAt()));
                if (s.upstreamRetrievedAt() != null)
                    b.append(" · upstream retrieval ").append(utc(s.upstreamRetrievedAt()));
                if (s.downloadedAt() != null)
                    b.append(" · downloaded ").append(utc(s.downloadedAt()));
                if (s.lastCheckAt() != null)
                    b.append(" · last check ").append(utc(s.lastCheckAt()));
                if (s.sha256() != null)
                    b.append(" · SHA-256 ").append(s.sha256(), 0, 16).append('…');
                b.append(
                        String.format(
                                Locale.ROOT,
                                " · %s records, %s used.%n",
                                fmt(s.objectCount()),
                                fmt(s.used())));
            }
            if (c.supplementExcludedByAge() > 0)
                b.append(
                        String.format(
                                Locale.ROOT,
                                "%s mirror records were older than %d days at the window start and were not screened.%n",
                                fmt(c.supplementExcludedByAge()),
                                CatalogService.SUPPLEMENT_MAX_AGE.toDays()));
            b.append('\n');
        }
        b.append(ModelNotes.COVERAGE);
        return b.toString();
    }

    private String selectedText() {
        var e = selected;
        double[] sig = e.covariance().sigmas(e.elementAgeDaysA()), sigB = e.covariance().sigmas(e.elementAgeDaysB());
        return e.provenance()
                + String.format(
                        Locale.ROOT,
                        "%nPrimary assumed σ R/T/N %.0f / %.0f / %.0f m; secondary %.0f / %.0f / %.0f m. Element ages %.2f d / %.2f d at TCA. Combined hard-body radius %.0f m. Frame %s.%s",
                        sig[0] * 1000,
                        sig[1] * 1000,
                        sig[2] * 1000,
                        sigB[0] * 1000,
                        sigB[1] * 1000,
                        sigB[2] * 1000,
                        Math.abs(e.elementAgeDaysA()),
                        Math.abs(e.elementAgeDaysB()),
                        e.radiusKm() * 1000,
                        e.frame(),
                        e.previewable()
                                ? ""
                                : " The two-body maneuver preview needs bound orbits and is unavailable for this geometry.");
    }

    private void exportAssessment() {
        if (catalogEvents.isEmpty()) return;
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Export close approaches");
        String name =
                "assessment-"
                                + (assessment == null
                                        ? "partial"
                                        : DateTimeFormatter.ofPattern("yyyyMMdd-HHmm", Locale.ROOT)
                                                .withZone(ZoneOffset.UTC)
                                                .format(assessment.windowStart))
                                + ".csv";
        chooser.setInitialFileName(name);
        chooser.getExtensionFilters()
                .add(new FileChooser.ExtensionFilter("CSV assessment", "*.csv"));
        var target = chooser.showSaveDialog(stage);
        if (target == null) return;
        try {
            List<ConjunctionEvent> rows = found().stream().sorted(comparator()).toList();
            String csv =
                    AssessmentCsv.format(
                            List.of(
                                    assessmentText(),
                                    sourcesText(),
                                    ModelNotes.MODEL,
                                    ModelNotes.PLANS),
                            rows,
                            store == null ? Map.of() : store.plans(),
                            changes);
            // Without the mark at the start, Excel doesn't read the file as UTF-8.
            Files.writeString(target.toPath(), '\uFEFF' + csv);
            say("Exported " + fmt(rows.size()) + " encounters to " + target.getName());
        } catch (Exception ex) {
            problem("Export failed: " + FileProblem.writing(ex));
        }
    }

    /** Shows a short confirmation that goes away by itself. */
    void say(String text) {
        messages.getChildren().removeIf(n -> !n.getStyleClass().contains("problem"));
        Label l = label(text, "message");
        l.setWrapText(true);
        l.setMinHeight(Region.USE_PREF_SIZE);
        l.setMouseTransparent(true);
        messages.getChildren().add(l);
        FadeTransition fade = new FadeTransition(Duration.millis(400), l);
        fade.setDelay(Duration.seconds(4));
        fade.setToValue(0);
        fade.setOnFinished(e -> messages.getChildren().remove(l));
        fade.play();
    }

    /** Shows an error that stays until it is dismissed. */
    void problem(String text) {
        Label l = label(text);
        l.setWrapText(true);
        l.setMinHeight(Region.USE_PREF_SIZE);
        HBox.setHgrow(l, Priority.ALWAYS);
        Button dismiss = iconButton("M4 4l8 8 M12 4l-8 8", "Dismiss");
        dismiss.getStyleClass().add("window-button");
        HBox box = new HBox(10, l, dismiss);
        box.setAlignment(Pos.TOP_LEFT);
        box.getStyleClass().addAll("message", "problem");
        box.setUserData(text);
        dismiss.setOnAction(e -> messages.getChildren().remove(box));
        messages.getChildren().removeIf(n -> Objects.equals(n.getUserData(), text));
        messages.getChildren().add(box);
    }

    @Override
    public void stop() {
        if (animator != null) animator.stop();
        ticker.shutdownNow();
        if (orbital != null) orbital.dispose();
        previewWorker.shutdownNow();
        if (runner != null) runner.shutdown();
    }

    static Label label(String text, String... styles) {
        Label l = new Label(text);
        l.getStyleClass().addAll(styles);
        return l;
    }

    /** A label that follows the chosen units. */
    static Label live(Supplier<String> text, String... styles) {
        Label l = label("", styles);
        l.textProperty().bind(Units.text(text));
        return l;
    }

    private static Tooltip liveTip(Supplier<String> text) {
        Tooltip t = new Tooltip();
        t.textProperty().bind(Units.text(text));
        return t;
    }

    private static Region spacer() {
        Region r = new Region();
        HBox.setHgrow(r, Priority.ALWAYS);
        return r;
    }

    private static HBox row(Node... nodes) {
        HBox h = new HBox(8, nodes);
        h.setAlignment(Pos.CENTER_LEFT);
        return h;
    }

    private static Region rule() {
        Region r = new Region();
        r.getStyleClass().add("rule");
        return r;
    }

    private static Region barRule() {
        Region r = new Region();
        r.getStyleClass().add("bar-rule");
        return r;
    }

    private static void setClass(Node n, String name, boolean on) {
        if (!on) n.getStyleClass().remove(name);
        else if (!n.getStyleClass().contains(name)) n.getStyleClass().add(name);
    }

    private static HBox dataRow(String key, String value) {
        return dataRow(key, label(value, "mono-metric"));
    }

    private static HBox dataRow(String key, Label value) {
        return row(label(key, "muted"), spacer(), value);
    }

    private static Label badge(Double probability) {
        Label b =
                label(
                        pc(probability),
                        "pill",
                        "pill-" + ConjunctionEvent.Tier.of(probability).name().toLowerCase(Locale.ROOT));
        b.setMinWidth(Region.USE_PREF_SIZE);
        b.setTooltip(
                new Tooltip(
                        probability == null
                                ? "Unknown: Pc not applicable below " + Units.slowPass()
                                : ConjunctionEvent.Tier.of(probability).name().charAt(0)
                                        + ConjunctionEvent.Tier.of(probability)
                                                .name()
                                                .substring(1)
                                                .toLowerCase(Locale.ROOT)
                                        + " · assumed covariance"));
        return b;
    }

    static Node icon(String content) {
        SVGPath p = new SVGPath();
        p.setContent(content);
        p.getStyleClass().add("icon");
        StackPane box = new StackPane(p);
        box.setMinSize(16, 16);
        box.setPrefSize(16, 16);
        box.setMaxSize(16, 16);
        return box;
    }

    private static Button iconButton(String path, String accessible) {
        Button b = new Button();
        b.setGraphic(icon(path));
        b.setAccessibleText(accessible);
        b.setTooltip(new Tooltip(accessible));
        return b;
    }

    static String pc(Double value) {
        if (value == null) return "UNKNOWN";
        if (value < 1e-12) return "<10⁻¹²";
        String[] parts = String.format(Locale.ROOT, "%.2e", value).split("e");
        int exponent = Integer.parseInt(parts[1]);
        return exponent == 0 ? parts[0] : parts[0] + "×10" + superscript(exponent);
    }

    private static String superscript(int n) {
        StringBuilder out = new StringBuilder();
        for (char c : Integer.toString(n).toCharArray())
            out.append(c == '-' ? '⁻' : "⁰¹²³⁴⁵⁶⁷⁸⁹".charAt(c - '0'));
        return out.toString();
    }

    static String fmt(long n) {
        return String.format(Locale.ROOT, "%,d", n);
    }

    private static String hours(double sec) {
        return String.format(Locale.ROOT, "%.1f", sec / 3600);
    }

    private static String utc(Instant value) {
        return DateTimeFormatter.ofPattern("MMM dd · HH:mm:ss 'UTC'", Locale.ROOT)
                .withZone(ZoneOffset.UTC)
                .format(value);
    }

    /** The window of an assessment, such as "24 hours from 16 Dec, 12:14 UTC". */
    static String windowText(Assessment a) {
        return a.window.toHours() + " hours from " + stamp("d MMM, HH:mm 'UTC'", a.windowStart);
    }

    static String windowTip(Assessment a) {
        return "Covers close approaches from "
                + stamp("d MMM uuuu, HH:mm", a.windowStart)
                + " to "
                + stamp("d MMM uuuu, HH:mm 'UTC'", a.windowEnd())
                + ".";
    }

    static String checkedText(double seconds, java.time.Duration window, int found) {
        return String.format(
                Locale.ROOT,
                "Checked %d of %d hours, %,d found so far",
                (long) (seconds / 3600),
                window.toHours(),
                found);
    }

    static String cancelledText(double seconds, java.time.Duration window, int found) {
        return String.format(
                Locale.ROOT,
                "Cancelled after %d of %d hours, %,d found",
                (long) (seconds / 3600),
                window.toHours(),
                found);
    }

    private static String stamp(String pattern, Instant t) {
        return DateTimeFormatter.ofPattern(pattern, Locale.ROOT).withZone(ZoneOffset.UTC).format(t);
    }

    /** Digits in equally wide cells, as JavaFX can't turn on the font's own fixed-width digits. */
    private HBox steadyText(String text) {
        HBox box = new HBox();
        box.setAlignment(Pos.CENTER_LEFT);
        if (digitWidth == 0)
            for (char c = '0'; c <= '9'; c++) {
                Text t = steadyPart(String.valueOf(c));
                HBox probe = new HBox(t);
                shell.getChildren().add(probe);
                probe.applyCss();
                digitWidth = Math.max(digitWidth, t.getLayoutBounds().getWidth());
                shell.getChildren().remove(probe);
            }
        for (String part : text.split("(?<=\\d)|(?=\\d)")) {
            Text t = steadyPart(part);
            if (part.length() == 1 && Character.isDigit(part.charAt(0))) {
                StackPane cell = new StackPane(t);
                cell.setSnapToPixel(false);
                cell.setMinWidth(digitWidth);
                cell.setMaxWidth(digitWidth);
                cell.setPrefWidth(digitWidth);
                box.getChildren().add(cell);
            } else box.getChildren().add(t);
        }
        box.setSnapToPixel(false);
        return box;
    }

    private static Text steadyPart(String s) {
        Text t = new Text(s);
        t.getStyleClass().add("steady-text");
        return t;
    }

    private double digitWidth;

    private static String shortUtc(Instant value) {
        return DateTimeFormatter.ofPattern("dd MMM HH:mm", Locale.ROOT)
                .withZone(ZoneOffset.UTC)
                .format(value);
    }

    private static String offsetText(double value) {
        long s = Math.round(Math.abs(value));
        return String.format(
                Locale.ROOT,
                "TCA %s%02d:%02d:%02d",
                value < 0 ? "−" : "+",
                s / 3600,
                s / 60 % 60,
                s % 60);
    }
}
