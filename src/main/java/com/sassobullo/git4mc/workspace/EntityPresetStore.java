package com.sassobullo.git4mc.workspace;

import com.sassobullo.git4mc.repo.RepoManager;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Task 48: the per-repository {@code .gitignore} entity capture preset store.
 *
 * <p>This is the versioned companion of {@link BlockIgnoreStore}: the block
 * ignore list keeps its own v1 state file untouched, while every repository's
 * mutually exclusive entity preset ({@code none}, {@code items}, {@code all})
 * persists below the same {@code data/git4mc/} state directory.  Existing
 * installations simply have no preset file and therefore default to
 * {@link EntityPreset#NONE}; the block-ignore data remains readable exactly
 * as before.</p>
 *
 * <p>State format v1: a version header followed by one tab-separated row per
 * repository whose preset is NOT the default — the repository name and the
 * preset name.  A {@code none} row never round-trips (it is tolerated on load
 * like the block store's empty id field, but selecting {@code none} drops the
 * row), which keeps the persisted state minimal and deterministic.  Rows are
 * stored sorted by repository name.  A structurally malformed state fails
 * explicitly instead of silently resetting, mirroring the task 18 metadata
 * and task 30 ignore-list contracts.  The store never accesses the entity
 * registry: preset names are fixed enum values validated on parse.</p>
 *
 * <p>All writes are atomic-only replacements (temporary file plus
 * {@code ATOMIC_MOVE}) with in-memory rollback when the persist fails, and
 * no-op mutations — re-selecting the current preset or clearing the default —
 * never rewrite the state file.</p>
 */
public final class EntityPresetStore {
    /** Conventional state file name below the save's state directory. */
    public static final String STATE_FILE_NAME = "entity-presets.tsv";
    /** Current header; the version selects the expected row shape. */
    private static final String STATE_HEADER = "# git4mc entity presets v1";
    /** Number of fields in a v1 row: repository, preset name. */
    private static final int V1_FIELD_COUNT = 2;
    private static final long MAX_STATE_BYTES = 16L * 1024L * 1024L;
    private static final Map<Path, Object> STATE_LOCKS = new ConcurrentHashMap<>();

    private final Path stateFile;
    private final Object mutex;
    /** Only non-default presets are kept; an absent repository is NONE. */
    private final Map<String, EntityPreset> presetsByRepository = new HashMap<>();
    private boolean loaded;

    /** Creates an in-memory preset store, primarily for tools and tests. */
    public EntityPresetStore() {
        this.stateFile = null;
        this.mutex = new Object();
    }

    /**
     * Creates a preset store backed by a state file.  If {@code stateFile}
     * is an existing directory, the conventional state file below it is used.
     */
    public EntityPresetStore(Path stateFile) {
        Objects.requireNonNull(stateFile, "stateFile");
        Path normalized = stateFile.toAbsolutePath().normalize();
        if (Files.isDirectory(normalized)) {
            normalized = normalized.resolve(STATE_FILE_NAME);
        }
        this.stateFile = normalized;
        this.mutex = STATE_LOCKS.computeIfAbsent(normalized, ignored -> new Object());
        synchronized (mutex) {
            load();
        }
    }

    /**
     * Returns a preset store whose state file lives directly below the
     * server save's {@code data/git4mc/} state directory.
     */
    public static EntityPresetStore forStateDirectory(Path stateDirectory) {
        Objects.requireNonNull(stateDirectory, "stateDirectory");
        Path normalized = stateDirectory.toAbsolutePath().normalize();
        return new EntityPresetStore(normalized.resolve(STATE_FILE_NAME));
    }

    public Optional<Path> stateFile() {
        return Optional.ofNullable(stateFile);
    }

    /**
     * Returns the repository's entity preset, or {@link EntityPreset#NONE}
     * when the repository has not chosen one (the default for every
     * repository, including pre-task-48 installations).
     */
    public EntityPreset preset(String repository) {
        String validRepository = RepoManager.validateRepositoryName(repository);
        synchronized (mutex) {
            reloadIfPresent();
            return presetsByRepository.getOrDefault(validRepository, EntityPreset.NONE);
        }
    }

    /**
     * Selects {@code preset} for the repository, replacing the previous
     * selection, and persists the result.  The presets are mutually exclusive:
     * one selection always supersedes the last.  Re-selecting the repository's
     * current preset — including selecting {@link EntityPreset#NONE} for a
     * repository which already has no stored preset — is an idempotent no-op
     * that never rewrites the state file.  A failed persist rolls the
     * in-memory entry back.
     *
     * @throws IllegalArgumentException if {@code preset} is null
     */
    public void set(String repository, EntityPreset preset) {
        Objects.requireNonNull(preset, "preset");
        String validRepository = RepoManager.validateRepositoryName(repository);
        synchronized (mutex) {
            reloadIfPresent();
            EntityPreset existing = presetsByRepository
                    .getOrDefault(validRepository, EntityPreset.NONE);
            if (existing == preset) {
                return;
            }
            if (preset == EntityPreset.NONE) {
                // The default never round-trips as a row: drop the entry.
                presetsByRepository.remove(validRepository);
            } else {
                presetsByRepository.put(validRepository, preset);
            }
            try {
                persist();
            } catch (RuntimeException e) {
                // Keep the in-memory state consistent with the durable state
                // when the change could not be saved.
                if (existing == EntityPreset.NONE) {
                    presetsByRepository.remove(validRepository);
                } else {
                    presetsByRepository.put(validRepository, existing);
                }
                throw e;
            }
        }
    }

    /**
     * Resets the repository to the default {@link EntityPreset#NONE} preset.
     * Equivalent to {@code set(repository, EntityPreset.NONE)}: a repository
     * which already has no stored preset is an idempotent no-op.
     */
    public void clear(String repository) {
        set(repository, EntityPreset.NONE);
    }

    private void reloadIfPresent() {
        if (stateFile != null && Files.exists(stateFile)) {
            load();
        }
    }

    private void load() {
        if (stateFile == null || !Files.exists(stateFile)) {
            loaded = true;
            return;
        }
        if (!Files.isRegularFile(stateFile)) {
            throw new IllegalStateException("Entity preset state is not a regular file: "
                    + stateFile);
        }

        try {
            if (Files.size(stateFile) > MAX_STATE_BYTES) {
                throw new IllegalStateException("Entity preset state is too large: " + stateFile);
            }
            Map<String, EntityPreset> newPresets = new HashMap<>();
            try (BufferedReader reader = Files.newBufferedReader(stateFile, StandardCharsets.UTF_8)) {
                String line;
                int lineNumber = 0;
                boolean headerSeen = false;
                while ((line = reader.readLine()) != null) {
                    lineNumber++;
                    if (line.isBlank()) {
                        continue;
                    }
                    if (!headerSeen) {
                        // The version header must be the first non-blank line;
                        // later comment lines are tolerated like in the
                        // metadata state file, but a row without the header is
                        // malformed.
                        if (!STATE_HEADER.equals(line)) {
                            throw stateError(lineNumber, "expected header '" + STATE_HEADER + "'");
                        }
                        headerSeen = true;
                        continue;
                    }
                    if (line.startsWith("#")) {
                        continue;
                    }
                    String[] fields = line.split("\\t", -1);
                    if (fields.length != V1_FIELD_COUNT) {
                        throw stateError(lineNumber, "expected " + V1_FIELD_COUNT
                                + " tab-separated fields (repository, preset)");
                    }
                    String repository;
                    try {
                        repository = RepoManager.validateRepositoryName(fields[0]);
                    } catch (IllegalArgumentException e) {
                        throw stateError(lineNumber, "invalid repository name");
                    }
                    EntityPreset preset;
                    try {
                        preset = EntityPreset.parse(fields[1]);
                    } catch (IllegalArgumentException e) {
                        throw stateError(lineNumber, e.getMessage());
                    }
                    if (preset == EntityPreset.NONE) {
                        // A hand-edited explicit 'none' row is tolerated like
                        // the block store's empty id field, but it never
                        // round-trips: the default has no row.
                        continue;
                    }
                    if (newPresets.put(repository, preset) != null) {
                        throw stateError(lineNumber, "duplicate repository");
                    }
                }
            }
            presetsByRepository.clear();
            presetsByRepository.putAll(newPresets);
            loaded = true;
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read entity preset state " + stateFile, e);
        }
    }

    private IllegalStateException stateError(int line, String message) {
        return new IllegalStateException("Invalid entity preset state " + stateFile
                + " at line " + line + ": " + message);
    }

    private void persist() {
        if (stateFile == null) {
            return;
        }
        try {
            Path parent = stateFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path temporary = Files.createTempFile(parent, ".entity-presets-", ".tmp");
            try {
                try (BufferedWriter writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                    writer.write(STATE_HEADER);
                    writer.newLine();
                    // EnumMap iteration is declaration-ordered; the rows
                    // themselves are sorted by repository name so the
                    // persisted state is deterministic.
                    List<Map.Entry<String, EntityPreset>> rows = new ArrayList<>(
                            presetsByRepository.entrySet());
                    rows.sort(Comparator.comparing(Map.Entry::getKey));
                    for (Map.Entry<String, EntityPreset> row : rows) {
                        if (row.getValue() == EntityPreset.NONE) {
                            continue;
                        }
                        try {
                            writer.write(row.getKey());
                            writer.write('\t');
                            writer.write(row.getValue().settingName());
                            writer.newLine();
                        } catch (IOException e) {
                            throw new WriterException(e);
                        }
                    }
                } catch (WriterException e) {
                    throw e.ioException;
                }
                // Atomic-only replacement: a non-atomic fallback could copy
                // over the existing state file and fail partway, losing the
                // durable preset.  The IOException propagates instead (the
                // caller rolls back its in-memory entry), and the temporary
                // file is removed below.
                Files.move(temporary, stateFile, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } finally {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException ignored) {
                    // Best-effort cleanup only.
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Could not persist entity preset state " + stateFile, e);
        }
    }

    private static final class WriterException extends RuntimeException {
        private final IOException ioException;

        private WriterException(IOException ioException) {
            this.ioException = ioException;
        }
    }
}
