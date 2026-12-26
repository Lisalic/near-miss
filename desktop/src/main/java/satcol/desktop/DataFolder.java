package satcol.desktop;

import java.nio.file.Path;
import java.util.Map;

/** Where the app keeps its files: the usual place for the system, in the user's home folder. */
final class DataFolder {
    private static final String NAME = "Near Miss";

    private DataFolder() {}

    /** The {@code satcol.home} property chooses another folder. */
    static Path find() {
        String chosen = System.getProperty("satcol.home");
        return chosen != null
                ? Path.of(chosen).toAbsolutePath()
                : usual(
                        System.getProperty("os.name"),
                        Path.of(System.getProperty("user.home")),
                        System.getenv());
    }

    static Path usual(String system, Path home, Map<String, String> environment) {
        if (system.startsWith("Mac"))
            return home.resolve("Library").resolve("Application Support").resolve(NAME);
        if (system.startsWith("Windows"))
            return base(environment.get("LOCALAPPDATA"), home.resolve("AppData").resolve("Local"))
                    .resolve(NAME);
        return base(environment.get("XDG_DATA_HOME"), home.resolve(".local").resolve("share"))
                .resolve("near-miss");
    }

    private static Path base(String folder, Path otherwise) {
        return folder == null || folder.isBlank() ? otherwise : Path.of(folder);
    }
}
