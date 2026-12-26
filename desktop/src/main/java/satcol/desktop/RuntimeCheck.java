package satcol.desktop;

import javafx.animation.PauseTransition;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.stage.Stage;
import javafx.util.Duration;

import satcol.OrekitSetup;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;

/** Opens the whole window for a moment, with an empty data folder, to see that it starts here. */
public final class RuntimeCheck extends Application {
    private final NearMiss app = new NearMiss();

    static void run() throws Exception {
        Path folder = Files.createTempDirectory("near-miss-check-");
        System.setProperty("satcol.home", folder.toString());
        try {
            OrekitSetup.init();
            launch(RuntimeCheck.class);
            System.out.println("Near Miss started successfully.");
        } finally {
            try (var files = Files.walk(folder)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList())
                    Files.deleteIfExists(file);
            }
        }
    }

    @Override
    public void start(Stage stage) throws Exception {
        app.start(stage);
        var pause = new PauseTransition(Duration.seconds(3));
        pause.setOnFinished(e -> Platform.exit());
        pause.play();
    }

    @Override
    public void stop() {
        app.stop();
    }
}
