package satcol;

import org.orekit.data.ClasspathCrawler;
import org.orekit.data.DataContext;

import java.nio.file.Path;

/** Loads Orekit's reference data (time scales, Earth orientation) once per process. */
public final class OrekitSetup {
    private static boolean done;

    private OrekitSetup() {}

    /** The folder for downloaded catalogs: the {@code satcol.data} property, or data/. */
    public static Path dataDir() {
        return Path.of(System.getProperty("satcol.data", "data")).toAbsolutePath();
    }

    public static synchronized void init() {
        if (done) return;
        DataContext.getDefault()
                .getDataProvidersManager()
                .addProvider(
                        new ClasspathCrawler(
                                OrekitSetup.class.getClassLoader(),
                                "orekit-data/finals2000A.all.gz",
                                "orekit-data/tai-utc.dat",
                                "orekit-data/itrf-versions.conf"));
        done = true;
    }
}
