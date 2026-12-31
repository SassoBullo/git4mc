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
 * Task 30 (GitHub issue #1): the per-repository block ignore list.
 *
 * <p>Each repository may list block registry identifiers which capture must
 * omit: the listed blocks stay in the live world and in already committed
 * snapshots, but new captures (and therefore commits, releases, and schematic
 * exports of the live workspace) leave them out — the {@code .gitignore}
 * behavior the source issue asked for.  The list is deliberately a separate
 * store below {@code data/git4mc/} instead of a field of
 * {@link DimensionMetadata}: the metadata store owns dimension-pool identity,
 * bounds, and display icons and assigns a pool slot on first use (which the
 * task 29 content guard then refuses), while the ignore list is pure capture
 * policy that must work for every repository shape without side effects.</p>
 *
 * <p>State format v1: a version header followed by one tab-separated row per
 * repository with a non-empty list — the repository name and the block
 * identifiers joined with {@code ';'}.  Identifiers are stored sorted so the
 * persisted state is deterministic.  A structurally malformed state fails
 * explicitly instead of silently resetting, mirroring the task 18 metadata
 * contract.  Like {@link DimensionMetadata}, this store never accesses the
 * block registry: whether an identifier resolves to a real block is checked
 * at the command/GUI boundary before persisting, and an identifier which no
 * longer resolves is skipped with a warning when capture resolves the list.</p>
 *
 * <p>All writes are atomic-only replacements (temporary file plus
 * {@code ATOMIC_MOVE}) with in-memory rollback when the persist fails, and
 * no-op mutations never rewrite the state file.</p>
 */
public final class BlockIgnoreStore {
    /** Conventional state file name below the save's state directory. */
    public static final String STATE_FILE_NAME = "block-ignores.tsv";
    /** Current header; the version selects the expected row shape. */
    private static final String STATE_HEADER = "# git4mc block ignore rules v1";
    /** Number of fields in a v1 row: repository, semicolon-joined ids. */
    private static final int V1_FIELD_COUNT = 2;
    /** Separator between block identifiers inside one row's second field. */
    private static final String ID_SEPARATOR = ";";
    /** Storage bound for one block identifier; registry IDs are far shorter. */
    static final int MAX_ID_LENGTH = 128;
    private static final long MAX_STATE_BYTES = 16L * 1024L * 1024L;
    private static final Map<Path, Object> STATE_LOCKS = new ConcurrentHashMap<>();

    private final Path stateFile;
    private final Object mutex;
    private final Map<String, List<String>> ignoresByRepository = new HashMap<>();
    private boolean loaded;

    /** Creates an in-memory ignore store, primarily for tools and tests. */
    public BlockIgnoreStore() {
        this.stateFile = null;
        this.mutex = new Object();
    }

    /**
     * Creates an ignore store backed by a state file.  If {@code stateFile}
     * is an existing directory, the conventional state file below it is used.
     */
    public BlockIgnoreStore(Path stateFile) {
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
     * Returns an ignore store whose state file lives directly below the
     * server save's {@code data/git4mc/} state directory.
     */
    public static BlockIgnoreStore forStateDirectory(Path stateDirectory) {
        Objects.requireNonNull(stateDirectory, "stateDirectory");
        Path normalized = stateDirectory.toAbsolutePath().normalize();
        return new BlockIgnoreStore(normalized.resolve(STATE_FILE_NAME));
    }

    public Optional<Path> stateFile() {
        return Optional.ofNullable(stateFile);
    }

    /**
     * Returns the repository's ignored block identifiers in sorted order, or
     * an empty list when the repository ignores nothing.
     */
    public List<String> ignoredBlocks(String repository) {
        String validRepository = RepoManager.validateRepositoryName(repository);
        synchronized (mutex) {
            reloadIfPresent();
            return List.copyOf(ignoresByRepository.getOrDefault(validRepository, List.of()));
        }
    }

    /**
     * Returns whether the repository ignores {@code blockId}.  A {@code null}
     * identifier is simply not ignored; queries stay lenient because a stored
     * identifier could never have the malformed shape a strict check rejects.
     */
    public boolean isIgnored(String repository, String blockId) {
        if (blockId == null) {
            return false;
        }
        String validRepository = RepoManager.validateRepositoryName(repository);
        synchronized (mutex) {
            reloadIfPresent();
            return ignoresByRepository.getOrDefault(validRepository, List.of()).contains(blockId);
        }
    }

    /**
     * Adds {@code blockId} to the repository's ignore list and persists the
     * result.  Adding an already ignored identifier is an idempotent no-op
     * that never rewrites the state file.  Invalid identifiers are rejected
     * before any state changes; a failed persist rolls the in-memory entry
     * back.
     *
     * @throws IllegalArgumentException if {@code blockId} violates the storage
     *         constraints (see {@link #validateBlockId(String)})
     */
    public void add(String repository, String blockId) {
        Objects.requireNonNull(blockId, "blockId");
        String validRepository = RepoManager.validateRepositoryName(repository);
        // Validate before any mutation so a rejected identifier cannot change state.
        validateBlockId(blockId);
        synchronized (mutex) {
            reloadIfPresent();
            List<String> existing = ignoresByRepository.get(validRepository);
            if (existing != null && existing.contains(blockId)) {
                return;
            }
            List<String> updated = new ArrayList<>(existing == null ? List.of() : existing);
            updated.add(blockId);
            updated.sort(Comparator.naturalOrder());
            ignoresByRepository.put(validRepository, List.copyOf(updated));
            try {
                persist();
            } catch (RuntimeException e) {
                // Keep the in-memory state consistent with the durable state
                // when the change could not be saved.
                if (existing == null) {
                    ignoresByRepository.remove(validRepository);
                } else {
                    ignoresByRepository.put(validRepository, existing);
                }
                throw e;
            }
        }
    }

    /**
     * Removes {@code blockId} from the repository's ignore list and persists
     * the result.  Removing an identifier the repository does not ignore — or
     * clearing a repository without a list — is an idempotent no-op that never
     * rewrites the state file.  Removing the last identifier drops the row
     * entirely.  A failed persist rolls the in-memory entry back.
     */
    public void remove(String repository, String blockId) {
        Objects.requireNonNull(blockId, "blockId");
        String validRepository = RepoManager.validateRepositoryName(repository);
        // An identifier that could never be stored cannot be removed either;
        // validate the shape so a typo surfaces instead of silently no-oping.
        validateBlockId(blockId);
        synchronized (mutex) {
            reloadIfPresent();
            List<String> existing = ignoresByRepository.get(validRepository);
            if (existing == null || !existing.contains(blockId)) {
                return;
            }
            List<String> updated = new ArrayList<>(existing);
            updated.remove(blockId);
            if (updated.isEmpty()) {
                ignoresByRepository.remove(validRepository);
            } else {
                ignoresByRepository.put(validRepository, List.copyOf(updated));
            }
            try {
                persist();
            } catch (RuntimeException e) {
                ignoresByRepository.put(validRepository, existing);
                throw e;
            }
        }
    }

    /**
     * Clears the repository's entire ignore list and persists the result.
     * Clearing a repository without a list is an idempotent no-op that never
     * rewrites the state file.  A failed persist rolls the in-memory entry
     * back.
     */
    public void clear(String repository) {
        String validRepository = RepoManager.validateRepositoryName(repository);
        synchronized (mutex) {
            reloadIfPresent();
            List<String> existing = ignoresByRepository.remove(validRepository);
            if (existing == null) {
                return;
            }
            try {
                persist();
            } catch (RuntimeException e) {
                ignoresByRepository.put(validRepository, existing);
                throw e;
            }
        }
    }

    /**
     * Validates the basic storage constraints of one block identifier.  Like
     * the metadata store's icon validation this never consults the block
     * registry: resolution happens at the command/GUI boundary before
     * persisting, and capture skips identifiers which no longer resolve.
     */
    static void validateBlockId(String blockId) {
        if (blockId == null) {
            throw new IllegalArgumentException("Ignored block id must not be null");
        }
        if (blockId.isEmpty() || blockId.length() > MAX_ID_LENGTH) {
            throw new IllegalArgumentException("Ignored block id must be 1 to "
                    + MAX_ID_LENGTH + " characters long");
        }
        for (int i = 0; i < blockId.length(); i++) {
            char character = blockId.charAt(i);
            if (Character.isWhitespace(character) || character < 0x20 || character == 0x7F
                    || character == ';') {
                throw new IllegalArgumentException(
                        "Ignored block id must not contain whitespace, control characters,"
                        + " or the ';' list separator");
            }
        }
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
            throw new IllegalStateException("Block ignore state is not a regular file: "
                    + stateFile);
        }

        try {
            if (Files.size(stateFile) > MAX_STATE_BYTES) {
                throw new IllegalStateException("Block ignore state is too large: " + stateFile);
            }
            Map<String, List<String>> newIgnores = new HashMap<>();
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
                                + " tab-separated fields (repository, semicolon-joined ids)");
                    }
                    String repository;
                    try {
                        repository = RepoManager.validateRepositoryName(fields[0]);
                    } catch (IllegalArgumentException e) {
                        throw stateError(lineNumber, "invalid repository name");
                    }
                    List<String> ids = parseIds(fields[1], lineNumber);
                    if (newIgnores.put(repository, ids) != null) {
                        throw stateError(lineNumber, "duplicate repository");
                    }
                }
            }
            ignoresByRepository.clear();
            // Only repositories with a non-empty list are kept: an empty id
            // field means "ignores nothing" and never round-trips as a row.
            ignoresByRepository.entrySet().removeIf(entry -> entry.getValue().isEmpty());
            ignoresByRepository.putAll(newIgnores);
            loaded = true;
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read block ignore state " + stateFile, e);
        }
    }

    private List<String> parseIds(String field, int lineNumber) {
        if (field.isEmpty()) {
            return List.of();
        }
        List<String> ids = new ArrayList<>();
        for (String id : field.split(ID_SEPARATOR, -1)) {
            try {
                validateBlockId(id);
            } catch (IllegalArgumentException e) {
                throw stateError(lineNumber, "invalid block id '" + id + "': " + e.getMessage());
            }
            if (ids.contains(id)) {
                throw stateError(lineNumber, "duplicate block id '" + id + "'");
            }
            ids.add(id);
        }
        ids.sort(Comparator.naturalOrder());
        return List.copyOf(ids);
    }

    private IllegalStateException stateError(int line, String message) {
        return new IllegalStateException("Invalid block ignore state " + stateFile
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
            Path temporary = Files.createTempFile(parent, ".block-ignores-", ".tmp");
            try {
                try (BufferedWriter writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                    writer.write(STATE_HEADER);
                    writer.newLine();
                    ignoresByRepository.entrySet().stream()
                            .filter(entry -> !entry.getValue().isEmpty())
                            .sorted(Comparator.comparing(Map.Entry::getKey))
                            .forEach(entry -> {
                                try {
                                    writer.write(entry.getKey());
                                    writer.write('\t');
                                    writer.write(String.join(ID_SEPARATOR, entry.getValue()));
                                    writer.newLine();
                                } catch (IOException e) {
                                    throw new WriterException(e);
                                }
                            });
                } catch (WriterException e) {
                    throw e.ioException;
                }
                // Atomic-only replacement: a non-atomic fallback could copy
                // over the existing state file and fail partway, losing the
                // durable list.  The IOException propagates instead (the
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
            throw new UncheckedIOException("Could not persist block ignore state " + stateFile, e);
        }
    }

    private static final class WriterException extends RuntimeException {
        private final IOException ioException;

        private WriterException(IOException ioException) {
            super(ioException);
            this.ioException = ioException;
        }
    }
}
