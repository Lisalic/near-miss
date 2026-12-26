package satcol.util;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;
import java.util.Properties;

public final class PropertiesFiles {
    private PropertiesFiles() {}

    /** Empty if the file is missing or damaged. */
    public static Optional<Properties> read(Path file) {
        if (!Files.isRegularFile(file)) return Optional.empty();
        try {
            return Optional.of(parse(Files.readString(file)));
        } catch (IOException | RuntimeException ex) {
            return Optional.empty();
        }
    }

    public static Properties parse(String text) throws IOException {
        Properties p = new Properties();
        p.load(new StringReader(text));
        return p;
    }

    /**
     * The same text on every system.
     *
     * @param comment the first line of the file; may be null
     */
    public static String format(Properties p, String comment) {
        StringWriter text = new StringWriter();
        try {
            p.store(text, comment);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return text.toString().replace(System.lineSeparator(), "\n");
    }

    public static void replace(Path file, Properties p, String comment) throws IOException {
        AtomicFiles.replace(file, format(p, comment).getBytes(StandardCharsets.UTF_8));
    }

    /** Leaves the key out if there is no value. */
    public static void putIfPresent(Properties p, String key, Object value) {
        if (value != null) p.setProperty(key, value.toString());
    }

    /** Null if the key is missing or blank. */
    public static Instant instant(Properties p, String key) {
        String v = p.getProperty(key);
        return v == null || v.isBlank() ? null : Instant.parse(v);
    }
}
