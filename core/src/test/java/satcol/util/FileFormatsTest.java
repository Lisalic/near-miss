package satcol.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;

class FileFormatsTest {
    @TempDir Path temp;

    @Test
    void csvReadsQuotedFieldsByColumnName() {
        var header = new Csv.Header("\uFEFFName,ID,Value");
        var row = header.row("\"A, \"\"B\"\"\", 7,");
        assertEquals("A, \"B\"", row.text("NAME"));
        assertEquals(7, row.integer("ID"));
        assertEquals(1.5, row.number("VALUE", 1.5));
        assertEquals("", row.text("MISSING"));
        assertEquals("\"A, \"\"B\"\"\"", Csv.quote("A, \"B\""));
    }

    @Test
    void jsonReadsNestedValuesAndRefusesDamagedText() {
        var o = Json.object(Json.parse("{\"a\": [1, true, null], \"b\": \"x\\u0041\\n\"}"), "o");
        assertEquals("xA\n", Json.string(o, "b", true));
        assertEquals(1.0, ((List<?>) o.get("a")).getFirst());
        assertEquals(Map.of(), Json.parse(" {} "));
        for (String bad : List.of("", "{", "[1,]", "{\"a\" 1}", "nul", "\"x", "1 2"))
            assertThrows(IllegalArgumentException.class, () -> Json.parse(bad), bad);
    }

    @Test
    void replacingAFileLeavesOnlyTheNewContent() throws Exception {
        Path file = temp.resolve("new/folder/a.properties");
        var p = new Properties();
        p.setProperty("key", "first");
        PropertiesFiles.replace(file, p, null);
        p.setProperty("key", "second");
        PropertiesFiles.replace(file, p, null);
        assertEquals(p, PropertiesFiles.read(file).orElseThrow());
        try (var files = Files.list(file.getParent())) {
            assertEquals(1, files.count(), "no temporary file is left");
        }
        AtomicFiles.deleteTree(temp.resolve("new"));
        assertTrue(PropertiesFiles.read(file).isEmpty());
    }
}
