package satcol.desktop;

import javafx.application.Application;
import javafx.application.Platform;

import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;

public final class DesktopLauncher {
    private DesktopLauncher() {}

    public static void main(String[] args) throws Exception {
        if (Arrays.asList(args).contains("--check-runtime")) {
            Platform.startup(() -> {});
            Platform.exit();
            System.out.println("JavaFX runtime started successfully.");
            return;
        }

        String projectDirectory =
                System.getProperty("satcol.project", System.getProperty("user.dir"));
        Path dataDirectory = Path.of(projectDirectory, "desktop", "data");
        Files.createDirectories(dataDirectory);
        Path lockFile = dataDirectory.resolve("instance.lock");
        try (var channel =
                        FileChannel.open(
                                lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                var lock = channel.tryLock()) {
            if (lock == null) {
                System.out.println(
                        "Near Miss is already running. Quit and reopen it to load an updated build.");
                return;
            }
            Application.launch(NearMiss.class, args);
        }
    }
}
