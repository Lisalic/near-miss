package satcol.desktop;

import javafx.application.Application;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;

public final class DesktopLauncher {
    /** A second copy of the app leaves this file, and the open window comes to the front. */
    private static final String REQUEST = "show-window";

    private DesktopLauncher() {}

    public static void main(String[] args) throws Exception {
        if (Arrays.asList(args).contains("--check-runtime")) {
            RuntimeCheck.run();
            return;
        }

        Path folder = DataFolder.find();
        try {
            start(folder, args);
        } catch (IOException ex) {
            ex.printStackTrace();
            StartProblem.show(folder);
        }
    }

    private static void start(Path folder, String[] args) throws IOException {
        Files.createDirectories(folder);
        Path lockFile = folder.resolve("instance.lock");
        try (var channel =
                        FileChannel.open(
                                lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                var lock = channel.tryLock()) {
            if (lock == null) {
                request(folder);
                System.out.println(
                        "Near Miss is already running. Quit and reopen it to load an updated build.");
                return;
            }
            takeRequest(folder);
            Application.launch(NearMiss.class, args);
        }
    }

    static void request(Path folder) throws IOException {
        Files.writeString(folder.resolve(REQUEST), "");
    }

    /** Whether the app was opened again since the last call. */
    static boolean takeRequest(Path folder) {
        try {
            return Files.deleteIfExists(folder.resolve(REQUEST));
        } catch (IOException ex) {
            return false;
        }
    }
}
