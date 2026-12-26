package satcol.desktop;

import javafx.application.Application;

import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;

public final class DesktopLauncher {
    private DesktopLauncher() {}

    public static void main(String[] args) throws Exception {
        if (Arrays.asList(args).contains("--check-runtime")) {
            RuntimeCheck.run();
            return;
        }

        Path folder = DataFolder.find();
        Files.createDirectories(folder);
        Path lockFile = folder.resolve("instance.lock");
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
