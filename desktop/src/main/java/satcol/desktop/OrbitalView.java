package satcol.desktop;

import javafx.animation.AnimationTimer;
import javafx.application.Platform;
import javafx.geometry.Point2D;
import javafx.geometry.Point3D;
import javafx.scene.*;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;
import javafx.scene.paint.PhongMaterial;
import javafx.scene.shape.*;
import javafx.scene.text.Text;
import javafx.scene.transform.Affine;
import javafx.scene.transform.Rotate;

import satcol.assessment.ConjunctionEvent;
import satcol.risk.ManeuverPreview;
import satcol.risk.TwoBody;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

final class OrbitalView extends Pane {
    static final double SCALE = 220.0 / 6378.137;
    private final Group universe = new Group(), rotating = new Group();
    private final PerspectiveCamera camera = new PerspectiveCamera(true);
    private final GlobeCamera view = new GlobeCamera();

    /** Points the line of sight at the middle of the clear part of the window. */
    private Trackball aim = new Trackball();

    private final Affine orientation = new Affine();
    private static final Color OUTLINE = Color.web("#09090B");
    private static final Color GRID = Color.web("#404049"), RIM = Color.web("#74747F", .5);
    static final Color PLAN = Color.web("#38BDF8"), FIRST = Color.web("#FAFAFA");

    /** Size of the close approach marker on the screen. */
    static final double RING = 8;

    /**
     * A line on or above the globe. It is drawn in 2D, which is smooth on every graphics card and
     * keeps its width where a flat 3D line would be seen from the side.
     *
     * @param width in globe units; {@code least} is in pixels
     */
    private record Curve(List<Point3D> points, Color color, double width, double least) {}

    /** A place on the screen with half the width of the line there. */
    private record Spot(double x, double y, double half) {}

    private final Canvas lines = new Canvas();
    private boolean linesChanged = true;

    /** The grid turns with the Earth; the rim is a circle of radius 1 around the line of sight. */
    private final List<Curve> grid = new ArrayList<>();

    private final Curve rim;

    /** The two orbits, and the planned one that replaces one of them; null when there is none. */
    private List<Curve> orbits = List.of();

    private Curve planned;

    /** Marks drawn over the globe, always the same size on the screen. */
    private final Pane marks = new Pane();

    private final Circle ring = mark(RING, null, FIRST),
            dot = mark(2.2, FIRST, null),
            first = mark(4, FIRST, OUTLINE),
            second = mark(4, FIRST, OUTLINE),
            original = mark(4.6, null, FIRST),
            moved = mark(4, PLAN, OUTLINE),
            burn = mark(2.4, PLAN, null);
    private final Text burnLabel = new Text("Burn");
    private boolean secondMoves;
    private ConjunctionEvent event;
    private double[] shifted;
    private double shiftedAt, burnAt, offset;
    private SubScene subScene;
    static final double EARTH_R = GlobeCamera.EARTH_R;

    private static final double RIM_R = 221;

    /** Width covered by the panel on the right. */
    static final double PANEL_W = 396;

    /** The original position is shown next to the planned one within this time of the approach. */
    private static final double COMPARE_SEC = 600;

    private static final double FLIGHT_NS = 5.5e8;

    private AnimationTimer flight;

    private final Group earthFixed = new Group();
    private final Rotate earthTurn = new Rotate(0, Rotate.Y_AXIS);
    private final PhongMaterial earthMaterial = new PhongMaterial(Color.web("#141418"));
    private final ExecutorService textureWorker =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "earth-texture");
                        t.setDaemon(true);
                        t.setPriority(Thread.NORM_PRIORITY - 1);
                        return t;
                    });
    private final AtomicReference<double[]> wantedSubsolar = new AtomicReference<>();
    private final AtomicBoolean textureJob = new AtomicBoolean();
    private volatile EarthTextures textures;
    private Future<EarthTextures> loading;
    private double[] requestedSubsolar, shownSubsolar;
    private Instant time = Instant.now();

    OrbitalView() {
        setMinSize(0, 0);
        MeshView earth = new MeshView(earthMesh(EARTH_R, 96, 192));
        earth.setCullFace(CullFace.NONE);
        earthMaterial.setSpecularColor(Color.BLACK);
        earth.setMaterial(earthMaterial);
        for (int latitude = -75; latitude <= 75; latitude += 15) {
            List<Point3D> points = new ArrayList<>();
            double lat = Math.toRadians(latitude);
            for (int i = 0; i <= 144; i++) {
                double lon = i * Math.PI * 2 / 144;
                points.add(
                        new Point3D(
                                220.3 * Math.cos(lat) * Math.cos(lon),
                                -220.3 * Math.sin(lat),
                                220.3 * Math.cos(lat) * Math.sin(lon)));
            }
            grid.add(new Curve(points, GRID, .19, .5));
        }
        for (int longitude = 0; longitude < 180; longitude += 15) {
            List<Point3D> points = new ArrayList<>();
            double lon = Math.toRadians(longitude);
            for (int i = 0; i <= 144; i++) {
                double lat = i * Math.PI * 2 / 144;
                points.add(
                        new Point3D(
                                220.3 * Math.cos(lat) * Math.cos(lon),
                                -220.3 * Math.sin(lat),
                                220.3 * Math.cos(lat) * Math.sin(lon)));
            }
            grid.add(new Curve(points, GRID, .19, .5));
        }

        List<Point3D> edge = new ArrayList<>();
        for (int i = 0; i <= 192; i++) {
            double t = i * 2 * Math.PI / 192;
            edge.add(new Point3D(Math.cos(t), Math.sin(t), 0));
        }
        rim = new Curve(edge, RIM, .6, 1);
        earthFixed.getChildren().add(earth);
        earthFixed.getTransforms().add(earthTurn);
        rotating.getChildren().add(earthFixed);
        rotating.getTransforms().add(orientation);
        universe.getChildren().addAll(rotating, new AmbientLight(Color.web("#75757D")));
        PointLight key = new PointLight(Color.web("#BCBCC5"));
        key.setTranslateX(-600);
        key.setTranslateY(-400);
        key.setTranslateZ(-900);
        universe.getChildren().add(key);
        camera.setNearClip(.1);
        camera.setFarClip(20000);
        camera.setFieldOfView(34);
        SubScene scene = new SubScene(universe, 1000, 800, true, SceneAntialiasing.BALANCED);
        scene.setFill(Color.web("#09090B"));
        scene.setCamera(camera);
        scene.widthProperty().bind(widthProperty());
        scene.heightProperty().bind(heightProperty());
        getChildren().add(scene);
        this.subScene = scene;
        lines.setMouseTransparent(true);
        lines.widthProperty().bind(widthProperty());
        lines.heightProperty().bind(heightProperty());
        getChildren().add(lines);
        widthProperty().addListener((o, a, b) -> applyView());
        heightProperty().addListener((o, a, b) -> applyView());
        reset();
        scene.setOnMousePressed(
                e -> {
                    if (e.getButton() == MouseButton.PRIMARY)
                        beginDrag(e.getSceneX(), e.getSceneY());
                });
        scene.setOnMouseDragged(
                e -> {
                    if (e.isPrimaryButtonDown()) dragTo(e.getSceneX(), e.getSceneY());
                });
        scene.setOnMouseReleased(e -> view.letGo());
        scene.setOnScroll(
                e -> {
                    // The tail of an earlier swipe must not cut short a move that has just begun.
                    if (flight == null || !e.isInertia()) zoomBy(e.getDeltaY());
                    e.consume();
                });
        burnLabel.setFill(PLAN);
        burnLabel.getStyleClass().add("burn-label");
        marks.getChildren().addAll(original, second, first, moved, ring, dot, burn, burnLabel);
        marks.setMouseTransparent(true);
        Rectangle bounds = new Rectangle();
        bounds.widthProperty().bind(widthProperty());
        bounds.heightProperty().bind(heightProperty());
        marks.setClip(bounds);
        getChildren().add(marks);
        setAccessibleText(
                "Interactive three-dimensional Earth. Drag to rotate and scroll to zoom.");
        setAccessibleRoleDescription("3-D orbit view");
        setTime(Instant.now());
        loading = textureWorker.submit(EarthTextures::load);
    }

    /** Draws the Earth's surface, so that it is there from the first frame. */
    void showSurface() {
        try {
            textures = loading.get();
        } catch (ExecutionException ex) {
            System.err.println("Earth textures unavailable: " + ex.getCause().getMessage());
            return;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return;
        }
        double[] ss = SolarGeometry.subsolarPoint(time);
        requestedSubsolar = ss;
        paint(surface(ss), ss);
    }

    void dispose() {
        if (flight != null) flight.stop();
        textureWorker.shutdownNow();
    }

    void setTime(Instant t) {
        time = t;
        earthTurn.setAngle(earthTurnDeg(t));
        redrawLines();
        if (textures == null) return;
        double[] ss = SolarGeometry.subsolarPoint(t);
        if (requestedSubsolar != null
                && Math.abs(ss[0] - requestedSubsolar[0]) < .1
                && Math.abs(wrap(ss[1] - requestedSubsolar[1])) < .15) return;
        requestedSubsolar = ss;
        wantedSubsolar.set(ss);
        if (textureJob.compareAndSet(false, true)) textureWorker.execute(this::blendLatest);
    }

    /** Keeps the globe at the current time, but doesn't draw it again for a turn nobody can see. */
    void follow(Instant now) {
        if (behind(time, now)) setTime(now);
    }

    /** In a minute the Earth turns a quarter of a degree. */
    static boolean behind(Instant shown, Instant now) {
        return Duration.between(shown, now).abs().compareTo(Duration.ofMinutes(1)) >= 0;
    }

    private WritableImage surface(double[] ss) {
        WritableImage image = new WritableImage(EarthTextures.W, EarthTextures.H);
        image.getPixelWriter()
                .setPixels(
                        0,
                        0,
                        EarthTextures.W,
                        EarthTextures.H,
                        PixelFormat.getIntArgbInstance(),
                        textures.blend(ss, null),
                        0,
                        EarthTextures.W);
        return image;
    }

    private void paint(WritableImage image, double[] ss) {
        earthMaterial.setDiffuseColor(Color.BLACK);
        earthMaterial.setSelfIlluminationMap(image);
        shownSubsolar = ss;
    }

    private void blendLatest() {
        try {
            for (double[] ss; (ss = wantedSubsolar.getAndSet(null)) != null; ) {
                WritableImage image = surface(ss);
                double[] shown = ss;
                if (wantedSubsolar.get() == null) Platform.runLater(() -> paint(image, shown));
            }
        } finally {
            textureJob.set(false);
            if (wantedSubsolar.get() != null && textureJob.compareAndSet(false, true))
                textureWorker.execute(this::blendLatest);
        }
    }

    /** About the polar (Y) axis: a point at longitude λ has right ascension λ + GMST. */
    static double earthTurnDeg(Instant t) {
        return -SolarGeometry.gmstDeg(t);
    }

    Instant time() {
        return time;
    }

    double[] shownSubsolar() {
        return shownSubsolar;
    }

    boolean texturesReady() {
        return textures != null;
    }

    private static double wrap(double deg) {
        double d = (deg + 540) % 360;
        return d < 0 ? d + 180 : d - 180;
    }

    static Point3D earthFixedPoint(double latDeg, double lonDeg, double r) {
        double p = Math.toRadians(latDeg), l = Math.toRadians(lonDeg);
        return new Point3D(
                r * Math.cos(p) * Math.cos(l), -r * Math.sin(p), r * Math.cos(p) * Math.sin(l));
    }

    static TriangleMesh earthMesh(double r, int rows, int cols) {
        TriangleMesh mesh = new TriangleMesh();
        float[] points = new float[(rows + 1) * (cols + 1) * 3],
                tex = new float[(rows + 1) * (cols + 1) * 2];
        int k = 0, u = 0;
        for (int i = 0; i <= rows; i++)
            for (int j = 0; j <= cols; j++) {
                Point3D p = earthFixedPoint(90 - 180.0 * i / rows, -180 + 360.0 * j / cols, r);
                points[k++] = (float) p.getX();
                points[k++] = (float) p.getY();
                points[k++] = (float) p.getZ();
                tex[u++] = (float) j / cols;
                tex[u++] = (float) i / rows;
            }
        int[] faces = new int[rows * cols * 12];
        int f = 0;
        for (int i = 0; i < rows; i++)
            for (int j = 0; j < cols; j++) {
                int a = i * (cols + 1) + j, b = a + 1, c = a + cols + 1, d = c + 1;
                faces[f++] = a;
                faces[f++] = a;
                faces[f++] = c;
                faces[f++] = c;
                faces[f++] = b;
                faces[f++] = b;
                faces[f++] = b;
                faces[f++] = b;
                faces[f++] = c;
                faces[f++] = c;
                faces[f++] = d;
                faces[f++] = d;
            }
        mesh.getPoints().setAll(points);
        mesh.getTexCoords().setAll(tex);
        mesh.getFaces().setAll(faces);
        return mesh;
    }

    void setEvent(ConjunctionEvent value) {
        boolean same = event != null && value != null && event.id().equals(value.id());
        event = value;
        shifted = null;
        planned = null;
        orbits = List.of();
        redrawLines();
        if (value == null) {
            setTime(Instant.now());
            placeMarks();
            return;
        }
        if (value.previewable())
            orbits =
                    List.of(
                            orbit(value.stateA(), 0, FIRST),
                            orbit(value.stateB(), 0, riskColor(value.tier())));
        second.setFill(riskColor(value.tier()));
        if (same) applyView();
        else if (getScene() == null || getWidth() <= 0) reset();
        else home();
        setOffset(0);
    }

    /** Shows the planned orbit in place of the original one of the object that moves. */
    void setPreview(ManeuverPreview preview, double dv, boolean second) {
        if (dv == 0) {
            clearPreview();
            return;
        }
        double[] state = second ? preview.stateB() : preview.stateA();
        planned = orbit(state, preview.tcaShiftSec(), PLAN);
        shifted = state;
        shiftedAt = preview.tcaShiftSec();
        burnAt = preview.burnOffsetSec();
        secondMoves = second;
        original.setStroke(second ? riskColor(event.tier()) : FIRST);
        redrawLines();
        placeMarks();
    }

    void clearPreview() {
        shifted = null;
        planned = null;
        redrawLines();
        placeMarks();
    }

    private void redrawLines() {
        linesChanged = true;
        requestLayout();
    }

    /** Lines are drawn here, so at most once per frame however much has changed. */
    @Override
    protected void layoutChildren() {
        super.layoutChildren();
        if (!linesChanged) return;
        linesChanged = false;
        drawLines();
    }

    private void drawLines() {
        GraphicsContext g = lines.getGraphicsContext2D();
        g.clearRect(0, 0, lines.getWidth(), lines.getHeight());
        if (focalLength() <= 0) return;
        for (Curve c : grid) draw(g, c, p -> eye(earthTurn.transform(p)));
        draw(g, rim, rimInView());
        for (int i = 0; i < orbits.size(); i++)
            if (planned == null || secondMoves != (i == 1)) draw(g, orbits.get(i), this::eye);
        if (planned != null) draw(g, planned, this::eye);
    }

    /** Fills the parts of a curve that can be seen; {@code eye} gives null for a hidden point. */
    private void draw(GraphicsContext g, Curve c, UnaryOperator<Point3D> eye) {
        g.setFill(c.color());
        List<Spot> part = new ArrayList<>();
        Point3D last = null, lastSeen = null;
        for (Point3D p : c.points()) {
            Point3D seen = eye.apply(p);
            if (last != null && (seen == null) != (lastSeen == null)) {
                Point3D end = seen == null ? edge(last, p, eye) : edge(p, last, eye);
                if (end != null) part.add(spot(end, c));
            }
            if (seen != null) part.add(spot(seen, c));
            else fill(g, part);
            last = p;
            lastSeen = seen;
        }
        fill(g, part);
    }

    /** Where the curve disappears between a point that can be seen and one that can't. */
    private static Point3D edge(Point3D shown, Point3D hidden, UnaryOperator<Point3D> eye) {
        Point3D found = null;
        for (int i = 0; i < 10; i++) {
            Point3D middle = shown.midpoint(hidden), seen = eye.apply(middle);
            if (seen == null) hidden = middle;
            else {
                shown = middle;
                found = seen;
            }
        }
        return found;
    }

    private Spot spot(Point3D eye, Curve c) {
        double f = focalLength() / eye.getZ();
        return new Spot(
                getWidth() / 2 + f * eye.getX(),
                getHeight() / 2 + f * eye.getY(),
                Math.max(c.least(), f * c.width()) / 2);
    }

    private static void fill(GraphicsContext g, List<Spot> part) {
        int n = part.size();
        double[] x = new double[2 * n], y = new double[2 * n];
        for (int i = 0; i < n; i++) {
            Spot at = part.get(i), from = part.get(Math.max(0, i - 1)), to = part.get(Math.min(n - 1, i + 1));
            double dx = to.x() - from.x(), dy = to.y() - from.y(), d = Math.hypot(dx, dy);
            double side = d < 1e-9 ? 0 : at.half() / d;
            x[i] = at.x() - dy * side;
            y[i] = at.y() + dx * side;
            x[2 * n - 1 - i] = at.x() + dy * side;
            y[2 * n - 1 - i] = at.y() - dx * side;
        }
        if (n > 1) g.fillPolygon(x, y, 2 * n);
        part.clear();
    }

    void setOffset(double seconds) {
        offset = seconds;
        if (event == null) return;
        setTime(event.tca().plusMillis(Math.round(seconds * 1000)));
        placeMarks();
    }

    /** Puts the marks where the objects appear on the screen; what the Earth covers is hidden. */
    private void placeMarks() {
        for (Node n : marks.getChildren()) n.setVisible(false);
        if (event == null || focalLength() <= 0) return;
        Point2D at = screen(point(event.stateA()));
        show(ring, at);
        show(dot, at);
        if (!event.previewable()) return;
        double[] a = TwoBody.propagate(event.stateA(), offset),
                b = TwoBody.propagate(event.stateB(), offset);
        if (shifted == null || secondMoves) showOutside(first, screen(point(a)), at);
        if (shifted == null || !secondMoves) showOutside(second, screen(point(b)), at);
        if (shifted == null) return;
        double[] before = secondMoves ? b : a;
        Point2D was = screen(point(before)),
                now =
                        offset < burnAt
                                ? was
                                : screen(point(TwoBody.propagate(shifted, offset - shiftedAt)));
        if (was != null
                && now != null
                && Math.abs(offset) <= COMPARE_SEC
                && was.distance(now) >= 7) {
            // At the close approach itself the marker's ring is already around this position.
            showOutside(original, was, at);
            show(moved, now);
        } else showOutside(moved, now, at);
        Point2D start =
                screen(point(TwoBody.propagate(secondMoves ? event.stateB() : event.stateA(), burnAt)));
        if (start == null) return;
        show(burn, start);
        // A whole number of orbits earlier the object was at this same point, so the two coincide.
        if (at != null && at.distance(start) < 4) dot.setVisible(false);
        burnLabel.setX(start.getX() + RING + 5);
        burnLabel.setY(start.getY() - RING + 1);
        burnLabel.setVisible(true);
    }

    private static void show(Circle c, Point2D at) {
        if (at == null) return;
        c.setCenterX(at.getX());
        c.setCenterY(at.getY());
        c.setVisible(true);
    }

    /** An object too close to the marker to tell apart is not drawn; the marker stands for it. */
    private static void showOutside(Circle c, Point2D at, Point2D marker) {
        if (at != null && (marker == null || at.distance(marker) > RING + c.getRadius() + 1))
            show(c, at);
    }

    /** Position in this view of a point in globe coordinates; null if hidden or behind the eye. */
    private Point2D screen(Point3D globePoint) {
        Point3D p = eye(globePoint);
        if (p == null) return null;
        double f = focalLength() / p.getZ();
        return new Point2D(getWidth() / 2 + f * p.getX(), getHeight() / 2 + f * p.getY());
    }

    /** A point in globe coordinates as seen from the camera; null if hidden or behind it. */
    private Point3D eye(Point3D globePoint) {
        Point3D seen = view.see(globePoint), u = seen.normalize(), c = view.earth();
        double along = u.dotProduct(c),
                disc = along * along - c.dotProduct(c) + EARTH_R * EARTH_R;
        if (disc > 0 && along > 0 && along - Math.sqrt(disc) < seen.magnitude()) return null;
        Point3D p = aim.rotate(seen);
        return p.getZ() <= 1 ? null : p;
    }

    private static Circle mark(double r, Color fill, Color stroke) {
        Circle c = new Circle(r, fill);
        c.setStroke(stroke);
        // A dark rim sets a dot apart from an orbit of the same color.
        c.setStrokeWidth(stroke == OUTLINE ? 2 : 1.2);
        return c;
    }

    /** Goes to the starting view at once. */
    void reset() {
        halt();
        view.set(start());
        applyView();
    }

    /** The whole Earth, turned so that the selected encounter faces the camera. */
    private GlobeCamera.Pose start() {
        Point3D p = event == null ? new Point3D(1, 0, 0) : point(event.stateA());
        Trackball b = new Trackball();
        b.set(Math.toDegrees(Math.atan2(p.getX(), -p.getZ())) - 35, -21);
        // These angles are measured from the camera's axis, not from the line of sight.
        Point3D sight = sight(GlobeCamera.HOME), axis = sight.crossProduct(new Point3D(0, 0, 1));
        b.turn(axis, Math.asin(Math.min(1, axis.magnitude())));
        return new GlobeCamera.Pose(b.get(), GlobeCamera.HOME, 0);
    }

    /** Moves back to the starting view. */
    void home() {
        fly(start());
    }

    /** Moves once to a close view of the selected encounter. */
    void focus() {
        if (event == null) return;
        Point3D at = point(event.stateA());
        fly(
                GlobeCamera.of(
                        FocusView.of(at, pointVector(event.stateA(), 3), pointVector(event.stateB(), 3)),
                        at));
    }

    private void fly(GlobeCamera.Pose to) {
        halt();
        GlobeCamera.Pose from = view.pose();
        flight =
                new AnimationTimer() {
                    long started;

                    @Override
                    public void handle(long now) {
                        if (started == 0) started = now;
                        double t = Math.min(1, (now - started) / FLIGHT_NS);
                        view.between(from, to, t * t * (3 - 2 * t));
                        applyView();
                        if (t >= 1) halt();
                    }
                };
        flight.start();
    }

    /** Stops a camera move where it is. */
    private void halt() {
        if (flight != null) flight.stop();
        flight = null;
    }

    boolean moving() {
        return flight != null;
    }

    GlobeCamera view() {
        return view;
    }

    /** Up close through the middle of the free space, from far away through the globe's usual place. */
    private Point3D sight(double ahead) {
        double f = focalLength();
        if (f <= 0) return new Point3D(0, 0, 1);
        double t =
                Math.max(
                        0,
                        Math.min(1, Math.log(ahead / 480) / Math.log(GlobeCamera.HOME / 480)));
        t = t * t * (3 - 2 * t);
        double home = -.12 * getWidth() / GlobeCamera.HOME, near = -PANEL_W / 2 / f;
        return new Point3D(near + (home - near) * t, 20 / f * (1 - t), 1).normalize();
    }

    private void applyView() {
        Point3D sight = sight(view.ahead()), axis = new Point3D(0, 0, 1).crossProduct(sight);
        aim = new Trackball();
        aim.turn(axis, Math.asin(Math.min(1, axis.magnitude())));
        double[] a = aim.matrix(), b = view.ball().matrix(), m = new double[9];
        for (int i = 0; i < 9; i++)
            for (int k = 0; k < 3; k++) m[i] += a[i / 3 * 3 + k] * b[k * 3 + i % 3];
        orientation.setToTransform(
                m[0], m[1], m[2], 0, m[3], m[4], m[5], 0, m[6], m[7], m[8], 0);
        Point3D earth = aim.rotate(view.earth());
        universe.setTranslateX(earth.getX());
        universe.setTranslateY(earth.getY());
        camera.setTranslateZ(-earth.getZ());
        redrawLines();
        placeMarks();
    }

    /** Puts the rim on the edge of the Earth as seen from the camera, at any distance. */
    private UnaryOperator<Point3D> rimInView() {
        Point3D earth = aim.rotate(view.earth());
        double sine = Math.min(1, EARTH_R / earth.magnitude());
        double size = RIM_R * Math.sqrt(1 - sine * sine);
        Point3D z = earth.normalize(),
                x = new Point3D(0, 1, 0).crossProduct(z).normalize().multiply(size),
                y = z.crossProduct(x),
                middle = earth.subtract(z.multiply(EARTH_R * sine));
        return p -> {
            Point3D at = middle.add(x.multiply(p.getX())).add(y.multiply(p.getY()));
            return at.getZ() <= 1 ? null : at;
        };
    }

    void zoomBy(double deltaY) {
        halt();
        view.zoom(deltaY);
        applyView();
    }

    void beginDrag(double sceneX, double sceneY) {
        halt();
        Point3D ray = ray(sceneX, sceneY);
        if (ray != null) view.grab(ray);
    }

    void dragTo(double sceneX, double sceneY) {
        Point3D ray = ray(sceneX, sceneY);
        if (ray == null) return;
        halt();
        view.drag(ray);
        applyView();
    }

    /** The globe point under a scene (window) position; null off the globe. */
    Point3D surfaceAt(double sceneX, double sceneY) {
        Point3D ray = ray(sceneX, sceneY), hit = ray == null ? null : view.surface(ray);
        return hit == null ? null : view.ball().unrotate(hit);
    }

    private double focalLength() {
        return subScene.getHeight() / 2 / Math.tan(Math.toRadians(camera.getFieldOfView() / 2));
    }

    /** Direction from the camera through a scene (window) position, relative to the sight line. */
    private Point3D ray(double sceneX, double sceneY) {
        if (subScene == null || subScene.getScene() == null) return null;
        Point2D local = subScene.sceneToLocal(sceneX, sceneY);
        return aim.unrotate(
                new Point3D(
                        local.getX() - subScene.getWidth() / 2,
                        local.getY() - subScene.getHeight() / 2,
                        focalLength()));
    }

    /** Window position of a point in globe coordinates; null if behind the eye. */
    Point2D project(Point3D globePoint) {
        if (subScene == null || subScene.getScene() == null) return null;
        Point3D p = rotating.localToScene(globePoint);
        double z = p.getZ() - camera.getTranslateZ();
        if (z <= 1e-6) return null;
        double w = subScene.getWidth(),
                h = subScene.getHeight(),
                f = focalLength();
        return subScene.localToScene(w / 2 + f * p.getX() / z, h / 2 + f * p.getY() / z);
    }

    private static Curve orbit(double[] state, double anchor, Color color) {
        List<Point3D> points = new ArrayList<>();
        for (double[] at : TwoBody.path(TwoBody.propagate(state, -anchor))) points.add(point(at));
        return new Curve(points, color, .48, 1);
    }

    static Color riskColor(ConjunctionEvent.Tier tier) {
        return Color.web(
                switch (tier) {
                    case CRITICAL -> "#EF4444";
                    case WATCH -> "#F59E0B";
                    default -> "#71717A";
                });
    }

    private static Point3D point(double[] state) {
        return pointVector(state, 0).multiply(SCALE);
    }

    private static Point3D pointVector(double[] s, int at) {
        return new Point3D(s[at], -s[at + 2], s[at + 1]);
    }
}
