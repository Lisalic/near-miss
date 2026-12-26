package satcol.catalog.feed;

import satcol.catalog.GpElements;
import satcol.catalog.OmmCsv;
import satcol.util.AtomicFiles;
import satcol.util.PropertiesFiles;
import satcol.util.Sha256;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;

/** One feed's downloads on disk: immutable, checksummed folders and a pointer to the active one. */
public final class SnapshotStore {
    private static final String SCHEMA = "1";
    private static final int KEPT_SNAPSHOTS = 2;
    private static final String FACTS_FILE = "snapshot.properties",
            POINTER_FILE = "active.properties",
            STATE_FILE = "state.properties",
            NOTE_PREFIX = "x.";

    public record Snapshot(Path folder, Map<String, String> metadata, List<String> files) {
        public String get(String key) {
            return metadata.get(key);
        }

        public Optional<Instant> instant(String key) {
            return Optional.ofNullable(get(key)).filter(v -> !v.isBlank()).map(Instant::parse);
        }

        public String version() {
            return get(SnapshotMetadata.VERSION);
        }

        public Path file(String name) {
            if (!files.contains(name))
                throw new IllegalArgumentException("snapshot has no file " + name);
            return folder.resolve(name);
        }

        /** All objects in all files, each once. */
        public List<GpElements> elements() throws IOException {
            List<GpElements> all = new ArrayList<>();
            for (String f : files) all.addAll(OmmCsv.read(file(f)));
            return GpElements.newestPerObject(all);
        }
    }

    public static final class State {
        public Instant lastCheckAt;
        public String lastOutcome = "";
        public String lastError = "";

        /** The provider isn't contacted before this; null if it may be. */
        public Instant notBefore;

        public final Map<String, String> notes = new LinkedHashMap<>();
    }

    private final Path root;

    public SnapshotStore(Path root) {
        this.root = root;
    }

    /** The snapshot in use, or the newest intact one if that is damaged. */
    public synchronized Optional<Snapshot> active() {
        Set<String> names = new LinkedHashSet<>();
        PropertiesFiles.read(root.resolve(POINTER_FILE))
                .map(p -> p.getProperty("snapshot"))
                .ifPresent(names::add);
        names.addAll(newestFirst());
        return names.stream().map(n -> open(root.resolve(n))).flatMap(Optional::stream).findFirst();
    }

    private static Optional<Snapshot> open(Path folder) {
        Properties facts = PropertiesFiles.read(folder.resolve(FACTS_FILE)).orElse(null);
        if (facts == null || !SCHEMA.equals(facts.getProperty("schema"))) return Optional.empty();
        String names = facts.getProperty("files", "");
        if (names.isBlank()) return Optional.empty();
        List<String> files = List.of(names.split(","));
        try {
            for (String f : files)
                if (!Sha256.hex(Files.readAllBytes(folder.resolve(f)))
                        .equals(facts.getProperty(checksumKey(f)))) return Optional.empty();
        } catch (IOException ex) {
            return Optional.empty();
        }
        Map<String, String> metadata = new LinkedHashMap<>();
        for (String key : facts.stringPropertyNames()) metadata.put(key, facts.getProperty(key));
        return Optional.of(new Snapshot(folder, Map.copyOf(metadata), files));
    }

    private static String checksumKey(String file) {
        return "file." + file + ".sha256";
    }

    /** Stores a download, verifies it and makes it the active snapshot. */
    public synchronized Snapshot activate(
            Map<String, byte[]> files, Map<String, String> metadata, Instant now)
            throws IOException {
        if (files.isEmpty()) throw new IllegalArgumentException("a snapshot needs files");
        Files.createDirectories(root);
        Path incoming = Files.createTempDirectory(root, ".incoming-");
        try {
            write(incoming, files, metadata);
            if (open(incoming).isEmpty())
                throw new IOException("snapshot failed verification after writing");
            String name = folderName(metadata, now);
            Path target = root.resolve(name);
            Files.move(incoming, target, StandardCopyOption.ATOMIC_MOVE);
            Properties pointer = new Properties();
            pointer.setProperty("snapshot", name);
            PropertiesFiles.replace(root.resolve(POINTER_FILE), pointer, null);
            deleteOld(name);
            return open(target)
                    .orElseThrow(() -> new IOException("activated snapshot does not verify"));
        } finally {
            AtomicFiles.deleteTree(incoming);
        }
    }

    private static void write(Path folder, Map<String, byte[]> files, Map<String, String> metadata)
            throws IOException {
        Properties facts = new Properties();
        facts.putAll(metadata);
        facts.setProperty("schema", SCHEMA);
        facts.setProperty("files", String.join(",", files.keySet()));
        for (var file : files.entrySet()) {
            String name = file.getKey();
            if (!name.matches("[A-Za-z0-9._-]+"))
                throw new IllegalArgumentException("unsafe snapshot file name " + name);
            AtomicFiles.writeSynced(folder.resolve(name), file.getValue());
            facts.setProperty(checksumKey(name), Sha256.hex(file.getValue()));
        }
        AtomicFiles.writeSynced(
                folder.resolve(FACTS_FILE),
                PropertiesFiles.format(facts, null).getBytes(StandardCharsets.UTF_8));
    }

    private static String folderName(Map<String, String> metadata, Instant now) {
        String version = metadata.getOrDefault(SnapshotMetadata.VERSION, "");
        return "snap-"
                + now.toString().replace(":", "").replace(".", "")
                + "-"
                + Sha256.hex(version).substring(0, 8);
    }

    public synchronized State state() {
        Properties p = PropertiesFiles.read(root.resolve(STATE_FILE)).orElseGet(Properties::new);
        State s = new State();
        try {
            s.lastCheckAt = PropertiesFiles.instant(p, "lastCheckAt");
            s.notBefore = PropertiesFiles.instant(p, "notBefore");
        } catch (RuntimeException damaged) {
            return new State();
        }
        s.lastOutcome = p.getProperty("lastOutcome", "");
        s.lastError = p.getProperty("lastError", "");
        for (String key : p.stringPropertyNames())
            if (key.startsWith(NOTE_PREFIX))
                s.notes.put(key.substring(NOTE_PREFIX.length()), p.getProperty(key));
        return s;
    }

    public synchronized void saveState(State s) throws IOException {
        Properties p = new Properties();
        PropertiesFiles.putIfPresent(p, "lastCheckAt", s.lastCheckAt);
        PropertiesFiles.putIfPresent(p, "notBefore", s.notBefore);
        PropertiesFiles.putIfPresent(p, "lastOutcome", s.lastOutcome);
        PropertiesFiles.putIfPresent(p, "lastError", s.lastError);
        s.notes.forEach((k, v) -> PropertiesFiles.putIfPresent(p, NOTE_PREFIX + k, v));
        PropertiesFiles.replace(root.resolve(STATE_FILE), p, null);
    }

    private List<String> newestFirst() {
        if (!Files.isDirectory(root)) return List.of();
        try (var folders = Files.list(root)) {
            return folders.filter(Files::isDirectory)
                    .map(d -> d.getFileName().toString())
                    .filter(name -> name.startsWith("snap-"))
                    .sorted(Comparator.reverseOrder())
                    .toList();
        } catch (IOException ex) {
            return List.of();
        }
    }

    private void deleteOld(String active) {
        newestFirst().stream()
                .filter(name -> !name.equals(active))
                .skip(KEPT_SNAPSHOTS - 1)
                .forEach(
                        name -> {
                            try {
                                AtomicFiles.deleteTree(root.resolve(name));
                            } catch (IOException ignored) {
                                // Tried again after the next download.
                            }
                        });
    }
}
