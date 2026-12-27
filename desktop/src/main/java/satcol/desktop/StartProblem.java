package satcol.desktop;

import javafx.application.Application;
import javafx.scene.control.Alert;
import javafx.scene.control.Label;
import javafx.stage.Stage;

import java.nio.file.Path;

/** The message in place of the window when the app can't keep its files. */
public final class StartProblem extends Application {
    static void show(Path folder) {
        launch(StartProblem.class, text(folder));
    }

    static String text(Path folder) {
        return "Near Miss can't use the folder where it keeps its files:\n"
                + folder
                + "\n\nCheck that you are allowed to change this folder and that the disk isn't full. "
                + "Then open Near Miss again.";
    }

    @Override
    public void start(Stage stage) {
        Label text = new Label(getParameters().getRaw().getFirst());
        text.setWrapText(true);
        text.setPrefWidth(440);
        Alert alert = new Alert(Alert.AlertType.ERROR);
        alert.setTitle("Near Miss");
        alert.setHeaderText("Near Miss can't start");
        alert.getDialogPane().setContent(text);
        alert.showAndWait();
    }
}
