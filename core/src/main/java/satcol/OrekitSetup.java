package satcol;

import org.orekit.data.DataContext;
import org.orekit.data.DirectoryCrawler;

import java.nio.file.Files;
import java.nio.file.Path;

/** Loads Orekit's reference data (time scales, Earth orientation) once per process. */
public final class OrekitSetup {
    private static boolean done;

    private OrekitSetup() {}

    /** The folder for catalogs and reference data: the {@code satcol.data} property, or data/. */
    public static Path dataDir() {
        return Path.of(System.getProperty("satcol.data", "data")).toAbsolutePath();
    }

    public static synchronized void init() {
        if (done) return;
        Path folder = dataDir().resolve("orekit-data");
        if (!Files.isDirectory(folder))
            throw new IllegalStateException(
                    "Orekit data not found at "
                            + folder
                            + " (run python tools/fetch_orekit_data.py)");
        DataContext.getDefault()
                .getDataProvidersManager()
                .addProvider(new DirectoryCrawler(folder.toFile()));
        done = true;
    }
}
