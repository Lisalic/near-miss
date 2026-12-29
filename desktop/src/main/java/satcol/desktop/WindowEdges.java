package satcol.desktop;

import javafx.geometry.Rectangle2D;
import javafx.scene.Cursor;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Region;
import javafx.stage.Stage;

import java.util.function.BooleanSupplier;

/** Lets the mouse resize a window without a system frame, from every edge and corner. */
final class WindowEdges extends Pane {
    private static final double EDGE = 6, CORNER = 14;

    /** One edge or corner: -1, 0 or 1 for left, none, right and for top, none, bottom. */
    private static final class Grip extends Region {
        final int across, down;

        Grip(int across, int down, Cursor cursor) {
            this.across = across;
            this.down = down;
            setCursor(cursor);
        }
    }

    private final Stage stage;
    private final BooleanSupplier fixed;
    private Rectangle2D before;
    private double fromX, fromY;

    /** @param fixed whether the window fills the screen, so that its size can't be changed */
    WindowEdges(Stage stage, BooleanSupplier fixed) {
        this.stage = stage;
        this.fixed = fixed;
        setPickOnBounds(false);
        getChildren()
                .addAll(
                        new Grip(0, -1, Cursor.N_RESIZE),
                        new Grip(0, 1, Cursor.S_RESIZE),
                        new Grip(-1, 0, Cursor.W_RESIZE),
                        new Grip(1, 0, Cursor.E_RESIZE),
                        new Grip(-1, -1, Cursor.NW_RESIZE),
                        new Grip(1, -1, Cursor.NE_RESIZE),
                        new Grip(-1, 1, Cursor.SW_RESIZE),
                        new Grip(1, 1, Cursor.SE_RESIZE));
        for (var n : getChildren()) listen((Grip) n);
        update();
    }

    /** Hides the edges while the window fills the screen. */
    void update() {
        setVisible(!fixed.getAsBoolean());
    }

    private void listen(Grip g) {
        g.setOnMousePressed(
                e -> {
                    if (e.getButton() != MouseButton.PRIMARY) return;
                    before =
                            new Rectangle2D(
                                    stage.getX(),
                                    stage.getY(),
                                    stage.getWidth(),
                                    stage.getHeight());
                    fromX = e.getScreenX();
                    fromY = e.getScreenY();
                    e.consume();
                });
        g.setOnMouseDragged(e -> drag(g, e));
        g.setOnMouseReleased(
                e -> {
                    // The last movements may only arrive with the release.
                    drag(g, e);
                    before = null;
                });
    }

    private void drag(Grip g, MouseEvent e) {
        if (before == null) return;
        Rectangle2D to =
                resized(
                        before,
                        g.across,
                        g.down,
                        e.getScreenX() - fromX,
                        e.getScreenY() - fromY,
                        stage.getMinWidth(),
                        stage.getMinHeight());
        stage.setX(to.getMinX());
        stage.setY(to.getMinY());
        stage.setWidth(to.getWidth());
        stage.setHeight(to.getHeight());
        e.consume();
    }

    /** The window after moving one edge or corner; the opposite one stays where it is. */
    static Rectangle2D resized(
            Rectangle2D from,
            int across,
            int down,
            double moveX,
            double moveY,
            double minWidth,
            double minHeight) {
        double width = Math.max(minWidth, from.getWidth() + across * moveX),
                height = Math.max(minHeight, from.getHeight() + down * moveY);
        return new Rectangle2D(
                across < 0 ? from.getMaxX() - width : from.getMinX(),
                down < 0 ? from.getMaxY() - height : from.getMinY(),
                width,
                height);
    }

    @Override
    protected void layoutChildren() {
        double w = getWidth(), h = getHeight();
        for (var n : getChildren()) {
            Grip g = (Grip) n;
            boolean corner = g.across != 0 && g.down != 0;
            double gw = corner ? CORNER : g.across != 0 ? EDGE : Math.max(0, w - 2 * CORNER),
                    gh = corner ? CORNER : g.down != 0 ? EDGE : Math.max(0, h - 2 * CORNER);
            g.resizeRelocate(
                    g.across < 0 ? 0 : g.across > 0 ? w - gw : CORNER,
                    g.down < 0 ? 0 : g.down > 0 ? h - gh : CORNER,
                    gw,
                    gh);
        }
    }
}
