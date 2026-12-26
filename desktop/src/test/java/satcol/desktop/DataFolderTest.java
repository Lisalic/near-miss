package satcol.desktop;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Map;

class DataFolderTest {
    private static final Path HOME = Path.of("home", "ada");

    @Test
    void everySystemUsesItsUsualFolder() {
        assertEquals(
                HOME.resolve("Library/Application Support/Near Miss"),
                DataFolder.usual("Mac OS X", HOME, Map.of()));
        assertEquals(
                HOME.resolve("AppData/Local/Near Miss"),
                DataFolder.usual("Windows 11", HOME, Map.of()));
        assertEquals(
                HOME.resolve(".local/share/near-miss"),
                DataFolder.usual("Linux", HOME, Map.of()));
    }

    @Test
    void theEnvironmentCanMoveIt() {
        assertEquals(
                Path.of("local", "Near Miss"),
                DataFolder.usual("Windows 11", HOME, Map.of("LOCALAPPDATA", "local")));
        assertEquals(
                Path.of("share", "near-miss"),
                DataFolder.usual("Linux", HOME, Map.of("XDG_DATA_HOME", "share")));
        assertEquals(
                HOME.resolve(".local/share/near-miss"),
                DataFolder.usual("Linux", HOME, Map.of("XDG_DATA_HOME", "")));
    }
}
