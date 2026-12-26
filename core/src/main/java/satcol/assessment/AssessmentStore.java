package satcol.assessment;

import satcol.util.AtomicFiles;
import satcol.util.PropertiesFiles;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Properties;

/** The last few complete assessments, as {@link AssessmentFormat} files in one folder. */
public final class AssessmentStore {
    private static final String EXTENSION = ".tsv.gz", LATEST = "latest.properties";
    private static final int KEPT = 4;

    public record Loaded(Assessment assessment, List<ConjunctionEvent> events) {}

    private final Path folder;

    public AssessmentStore(Path folder) {
        this.folder = folder;
    }

    /** The one that was saved last; empty if there is none or it is damaged. */
    public Optional<Loaded> latest() {
        return PropertiesFiles.read(folder.resolve(LATEST))
                .map(pointer -> pointer.getProperty("key"))
                .flatMap(this::load);
    }

    /** Empty if there is none under this key or it is damaged. */
    public Optional<Loaded> load(String key) {
        Path file = file(key);
        if (!key.matches("[0-9a-f]{32}") || !Files.isRegularFile(file)) return Optional.empty();
        try {
            return Optional.of(AssessmentFormat.read(Files.readAllBytes(file), key));
        } catch (IOException | RuntimeException ex) {
            return Optional.empty();
        }
    }

    public void save(Assessment assessment, List<ConjunctionEvent> events) throws IOException {
        if (!assessment.complete())
            throw new IllegalArgumentException("Only complete assessments are cached");
        AtomicFiles.replace(file(assessment.key), AssessmentFormat.write(assessment, events));
        Properties pointer = new Properties();
        pointer.setProperty("key", assessment.key);
        pointer.setProperty("savedAt", Instant.now().toString());
        PropertiesFiles.replace(folder.resolve(LATEST), pointer, null);
        prune(file(assessment.key));
    }

    private Path file(String key) {
        return folder.resolve(key + EXTENSION);
    }

    private void prune(Path newest) {
        try (var files = Files.list(folder)) {
            List<Path> old =
                    files.filter(file -> file.toString().endsWith(EXTENSION))
                            .filter(file -> !file.equals(newest))
                            .sorted(Comparator.comparing(AssessmentStore::modified).reversed())
                            .skip(KEPT - 1)
                            .toList();
            for (Path file : old) Files.deleteIfExists(file);
        } catch (IOException ex) {
            // Old files only take up space; the next save tries again.
        }
    }

    private static FileTime modified(Path file) {
        try {
            return Files.getLastModifiedTime(file);
        } catch (IOException ex) {
            return FileTime.fromMillis(0);
        }
    }
}
