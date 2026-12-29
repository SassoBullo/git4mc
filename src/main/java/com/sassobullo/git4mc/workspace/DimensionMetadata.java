package com.sassobullo.git4mc.workspace;

import com.sassobullo.git4mc.repo.RepoManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.Identifier;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Save-backed metadata for the future per-repository dimension pool.
 *
 * <p>Every repository receives a stable pool index in {@code 0..63} which
 * determines its dimension ID {@code git4mc:workspace_00} …
 * {@code git4mc:workspace_63} and its initial workspace bounds.  The index is
 * derived from a SHA-256 hash of the repository name with forward probing, so
 * the first assignment of a repository is deterministic and never moves once
 * assigned.  When the pool is exhausted, assignment fails explicitly instead
 * of falling back to the shared workspace dimension.</p>
 *
 * <p>The pool itself (64 bundled datapack dimensions) is deliberately not
 * shipped with this metadata model; registering the pool levels is the job of
 * the later dimension-lifecycle task.  This class never accesses a world: it
 * only reads and writes its metadata file below the server save's
 * {@code data/git4mc/} area, using the same atomic-only replacement as
 * {@link WorkspaceLayout}.</p>
 *
 * <p>Since task 24 each entry may also carry a per-repository display icon:
 * a normalized block registry identifier rendered by the repository list.
 * The state header was therefore bumped to v2, which appends one icon field
 * per entry.  Existing v1 files remain readable; their entries have no icon
 * and use the default representation, and the first persist rewrites the
 * state in v2 form.</p>
 *
 * <p>The legacy {@code workspace-layout.tsv} slot assignments remain readable
 * migration input only.  This metadata is the future authoritative
 * repository-to-dimension mapping; the old layout file is never rewritten or
 * deleted here.</p>
 */
public final class DimensionMetadata {
    public static final String POOL_NAMESPACE = "git4mc";
    public static final String POOL_NAME_PREFIX = "workspace_";
    /** The planned pool size; dimension names are zero-padded to two digits. */
    public static final int POOL_SIZE = 64;
    /** POOL_SIZE is a power of two, so probing can mask instead of modulo. */
    private static final int POOL_INDEX_MASK = POOL_SIZE - 1;

    /** Initial bounds: origin (0, 0, 0) and the legacy 64 × 256 × 64 region. */
    public static final BlockPos DEFAULT_BOUNDS_ORIGIN = new BlockPos(0, 0, 0);
    /** Matches the shared-workspace region size ({@code WorkspaceLayout.REGION_SIZE}). */
    public static final Vec3i DEFAULT_BOUNDS_SIZE = new Vec3i(64, 256, 64);

    private static final String STATE_FILE_NAME = "dimension-metadata.tsv";
    /** Current header; v2 rows append the display-icon field to the v1 shape. */
    private static final String STATE_HEADER = "# git4mc dimension metadata v2";
    /** Legacy header; v1 rows stay readable and carry no icon field. */
    private static final String LEGACY_STATE_HEADER = "# git4mc dimension metadata v1";
    /** Number of fields in a v2 row: pool index, repository, origin xyz, size xyz, icon. */
    private static final int V2_FIELD_COUNT = 9;
    /** Number of fields in a legacy v1 row (no icon). */
    private static final int V1_FIELD_COUNT = 8;
    /** Storage bound for an icon identifier; block registry IDs are far shorter. */
    static final int MAX_ICON_LENGTH = 128;
    private static final long MAX_STATE_BYTES = 16L * 1024L * 1024L;
    private static final Map<Path, Object> STATE_LOCKS = new ConcurrentHashMap<>();

    private final Path stateFile;
    private final Object mutex;
    private final Map<String, Entry> entriesByRepository = new HashMap<>();
    private final Map<Integer, String> repositoriesByIndex = new HashMap<>();
    private boolean loaded;

    /** Creates an in-memory metadata store, primarily for tools and tests. */
    public DimensionMetadata() {
        this.stateFile = null;
        this.mutex = new Object();
    }

    /**
     * Creates a metadata store backed by a state file.  If {@code stateFile}
     * is an existing directory, the conventional state file below it is used.
     */
    public DimensionMetadata(Path stateFile) {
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
     * Returns a metadata store whose state file lives directly below the
     * server save's {@code data/git4mc/} state directory.
     */
    public static DimensionMetadata forStateDirectory(Path stateDirectory) {
        Objects.requireNonNull(stateDirectory, "stateDirectory");
        Path normalized = stateDirectory.toAbsolutePath().normalize();
        return new DimensionMetadata(normalized.resolve(STATE_FILE_NAME));
    }

    public Optional<Path> stateFile() {
        return Optional.ofNullable(stateFile);
    }

    /**
     * Returns the metadata entry for a repository, assigning and persisting a
     * deterministic pool index on first use.  Reassigning an already assigned
     * repository is idempotent and returns the existing entry without moving
     * or copying any world data.
     *
     * @throws IllegalStateException if the dimension pool is full
     */
    public Entry assign(String repository) {
        String validRepository = RepoManager.validateRepositoryName(repository);
        synchronized (mutex) {
            reloadIfPresent();
            Entry existing = entriesByRepository.get(validRepository);
            if (existing != null) {
                return existing;
            }

            int poolIndex = findFreePoolIndex(validRepository);
            Entry entry = new Entry(validRepository, poolIndex, Bounds.defaultBounds());
            entriesByRepository.put(validRepository, entry);
            repositoriesByIndex.put(poolIndex, validRepository);
            try {
                persist();
            } catch (RuntimeException e) {
                // Do not leave an in-memory assignment which was not durable.
                entriesByRepository.remove(validRepository);
                repositoriesByIndex.remove(poolIndex);
                throw e;
            }
            return entry;
        }
    }

    /** Returns the metadata entry for a repository without assigning one. */
    public Optional<Entry> entryIfPresent(String repository) {
        String validRepository = RepoManager.validateRepositoryName(repository);
        synchronized (mutex) {
            reloadIfPresent();
            return Optional.ofNullable(entriesByRepository.get(validRepository));
        }
    }

    public boolean isAssigned(String repository) {
        return entryIfPresent(repository).isPresent();
    }

    /** Returns all entries in deterministic repository-name order. */
    public List<Entry> entries() {
        synchronized (mutex) {
            reloadIfPresent();
            List<Entry> result = new ArrayList<>(entriesByRepository.values());
            result.sort(Comparator.comparing(Entry::repository));
            return List.copyOf(result);
        }
    }

    /**
     * Removes a repository's metadata entry and persists the result.  Clearing
     * a repository without an entry is a no-op.  This never touches any world
     * data; it only releases the pool index for reuse.
     */
    public void clear(String repository) {
        String validRepository = RepoManager.validateRepositoryName(repository);
        synchronized (mutex) {
            reloadIfPresent();
            Entry existing = entriesByRepository.remove(validRepository);
            if (existing == null) {
                return;
            }
            repositoriesByIndex.remove(existing.poolIndex());
            try {
                persist();
            } catch (RuntimeException e) {
                // Keep the in-memory state consistent with the durable state
                // when clearing could not be saved.
                entriesByRepository.put(validRepository, existing);
                repositoriesByIndex.put(existing.poolIndex(), validRepository);
                throw e;
            }
        }
    }

    /**
     * Sets the repository's display icon and persists the result atomically.
     * A repository without a metadata entry receives its deterministic pool
     * assignment first, with the same probing and pool-full semantics as
     * {@link #assign}.  Invalid icon identifiers are rejected before any
     * state changes; a failed persist rolls the in-memory entry back.
     *
     * @throws IllegalArgumentException if {@code icon} violates the storage
     *         constraints (see {@link #validateIcon(String)})
     * @throws IllegalStateException if the pool is full and the repository is
     *         not assigned yet
     */
    public Entry setIcon(String repository, String icon) {
        Objects.requireNonNull(icon, "icon");
        String validRepository = RepoManager.validateRepositoryName(repository);
        // Validate before any mutation so a rejected icon cannot change state.
        validateIcon(icon);
        synchronized (mutex) {
            reloadIfPresent();
            Entry existing = entriesByRepository.get(validRepository);
            Entry updated;
            boolean assignedHere = existing == null;
            if (existing != null) {
                updated = existing.withIcon(icon);
            } else {
                updated = new Entry(validRepository, findFreePoolIndex(validRepository),
                        Bounds.defaultBounds(), icon);
            }
            entriesByRepository.put(validRepository, updated);
            if (assignedHere) {
                repositoriesByIndex.put(updated.poolIndex(), validRepository);
            }
            try {
                persist();
            } catch (RuntimeException e) {
                // Keep the in-memory state consistent with the durable state
                // when the icon change could not be saved.
                if (assignedHere) {
                    entriesByRepository.remove(validRepository);
                    repositoriesByIndex.remove(updated.poolIndex());
                } else {
                    entriesByRepository.put(validRepository, existing);
                }
                throw e;
            }
            return updated;
        }
    }

    /**
     * Resets the repository's display icon to the default representation and
     * persists the result.  Clearing a repository without an entry — or an
     * entry that already uses the default icon — is a no-op that never
     * rewrites the state file.  A failed persist rolls the in-memory entry
     * back.
     */
    public void clearIcon(String repository) {
        String validRepository = RepoManager.validateRepositoryName(repository);
        synchronized (mutex) {
            reloadIfPresent();
            Entry existing = entriesByRepository.get(validRepository);
            if (existing == null || existing.icon() == null) {
                return;
            }
            Entry cleared = existing.withIcon(null);
            entriesByRepository.put(validRepository, cleared);
            try {
                persist();
            } catch (RuntimeException e) {
                entriesByRepository.put(validRepository, existing);
                throw e;
            }
        }
    }

    /**
     * Returns the first free pool slot for a repository: its SHA-256 hash
     * index with forward probing over the pool.
     *
     * @throws IllegalStateException if every pool slot is taken
     */
    private int findFreePoolIndex(String repository) {
        int hashIndex = hashPoolIndex(repository);
        int poolIndex = hashIndex;
        while (repositoriesByIndex.containsKey(poolIndex)) {
            poolIndex = (poolIndex + 1) & POOL_INDEX_MASK;
            if (poolIndex == hashIndex) {
                // An explicit overflow error is preferred over silently
                // falling back to the shared workspace dimension.
                throw new IllegalStateException("Dimension pool is full: all " + POOL_SIZE
                        + " workspace dimensions are assigned");
            }
        }
        return poolIndex;
    }

    /**
     * Validates the basic storage constraints of a display icon identifier.
     * This store deliberately never accesses the block registry: whether the
     * identifier resolves to a real block is checked at the GUI/service
     * boundary before persisting, and an unresolvable stored icon falls back
     * to the default representation when the repository list renders it.
     */
    static void validateIcon(String icon) {
        if (icon == null) {
            // A missing icon means the default representation.
            return;
        }
        if (icon.isEmpty() || icon.length() > MAX_ICON_LENGTH) {
            throw new IllegalArgumentException("Icon identifier must be 1 to "
                    + MAX_ICON_LENGTH + " characters long");
        }
        for (int i = 0; i < icon.length(); i++) {
            char character = icon.charAt(i);
            if (Character.isWhitespace(character) || character < 0x20 || character == 0x7F) {
                throw new IllegalArgumentException(
                        "Icon identifier must not contain whitespace or control characters");
            }
        }
    }

    /**
     * Returns the pool dimension ID for an index: {@code git4mc:workspace_00}
     * for index 0 through {@code git4mc:workspace_63} for index 63.
     */
    public static Identifier dimensionId(int poolIndex) {
        validatePoolIndex(poolIndex);
        return Identifier.fromNamespaceAndPath(POOL_NAMESPACE,
                POOL_NAME_PREFIX + String.format(Locale.ROOT, "%02d", poolIndex));
    }

    /** Returns the uncollided SHA-256 pool index for a repository name. */
    public static int hashPoolIndex(String repository) {
        String validRepository = RepoManager.validateRepositoryName(repository);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(validRepository.getBytes(StandardCharsets.UTF_8));
            // POOL_SIZE is a power of two, so the low bits provide the index
            // without depending on the name's content beyond the hash.
            int value = ((hash[0] & 0xff) << 8) | (hash[1] & 0xff);
            return value & POOL_INDEX_MASK;
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError("SHA-256 is required by the Java platform", e);
        }
    }

    static void validatePoolIndex(int poolIndex) {
        if (poolIndex < 0 || poolIndex >= POOL_SIZE) {
            throw new IllegalArgumentException("Dimension pool index out of range: " + poolIndex);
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
            throw new IllegalStateException("Dimension metadata state is not a regular file: "
                    + stateFile);
        }

        try {
            if (Files.size(stateFile) > MAX_STATE_BYTES) {
                throw new IllegalStateException("Dimension metadata state is too large: " + stateFile);
            }
            Map<String, Entry> newEntries = new HashMap<>();
            Map<Integer, String> newRepositories = new HashMap<>();
            try (BufferedReader reader = Files.newBufferedReader(stateFile, StandardCharsets.UTF_8)) {
                String line;
                int lineNumber = 0;
                boolean headerSeen = false;
                // The header version selects the expected row shape, so a row
                // can never be misread across versions: v1 rows carry eight
                // fields, v2 rows append the display-icon field.
                int expectedFields = -1;
                while ((line = reader.readLine()) != null) {
                    lineNumber++;
                    if (line.isBlank()) {
                        continue;
                    }
                    if (!headerSeen) {
                        // The version header must be the first non-blank line;
                        // later comment lines are tolerated like in the layout
                        // file, but an entry without the header is malformed.
                        if (STATE_HEADER.equals(line)) {
                            expectedFields = V2_FIELD_COUNT;
                        } else if (LEGACY_STATE_HEADER.equals(line)) {
                            expectedFields = V1_FIELD_COUNT;
                        } else {
                            throw stateError(lineNumber, "expected header '" + STATE_HEADER
                                    + "' or legacy header '" + LEGACY_STATE_HEADER + "'");
                        }
                        headerSeen = true;
                        continue;
                    }
                    if (line.startsWith("#")) {
                        continue;
                    }
                    String[] fields = line.split("\\t", -1);
                    if (fields.length != expectedFields) {
                        throw stateError(lineNumber, "expected " + expectedFields
                                + " tab-separated fields (pool index, repository, origin,"
                                + " size" + (expectedFields == V2_FIELD_COUNT ? ", icon" : "")
                                + ")");
                    }
                    final int poolIndex;
                    try {
                        poolIndex = Integer.parseInt(fields[0]);
                    } catch (NumberFormatException e) {
                        throw stateError(lineNumber, "invalid pool index '" + fields[0] + "'");
                    }
                    if (poolIndex < 0 || poolIndex >= POOL_SIZE) {
                        throw stateError(lineNumber, "pool index out of range");
                    }
                    String repository;
                    try {
                        repository = RepoManager.validateRepositoryName(fields[1]);
                    } catch (IllegalArgumentException e) {
                        throw stateError(lineNumber, "invalid repository name");
                    }
                    final int[] components = new int[6];
                    for (int i = 0; i < components.length; i++) {
                        try {
                            components[i] = Integer.parseInt(fields[2 + i]);
                        } catch (NumberFormatException e) {
                            throw stateError(lineNumber,
                                    "invalid bound component '" + fields[2 + i] + "'");
                        }
                    }
                    final Bounds bounds;
                    try {
                        bounds = new Bounds(
                                new BlockPos(components[0], components[1], components[2]),
                                new Vec3i(components[3], components[4], components[5]));
                    } catch (IllegalArgumentException e) {
                        throw stateError(lineNumber, "non-positive bounds: " + e.getMessage());
                    }
                    // Legacy v1 rows have no icon field; an empty v2 icon
                    // field is the default representation.
                    String icon = expectedFields == V2_FIELD_COUNT ? fields[V2_FIELD_COUNT - 1] : null;
                    if (icon != null && icon.isEmpty()) {
                        icon = null;
                    }
                    try {
                        validateIcon(icon);
                    } catch (IllegalArgumentException e) {
                        throw stateError(lineNumber, "invalid icon: " + e.getMessage());
                    }
                    if (newEntries.containsKey(repository) || newRepositories.containsKey(poolIndex)) {
                        throw stateError(lineNumber, "duplicate repository or pool index assignment");
                    }
                    Entry entry = new Entry(repository, poolIndex, bounds, icon);
                    newEntries.put(repository, entry);
                    newRepositories.put(poolIndex, repository);
                }
            }
            entriesByRepository.clear();
            entriesByRepository.putAll(newEntries);
            repositoriesByIndex.clear();
            repositoriesByIndex.putAll(newRepositories);
            loaded = true;
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read dimension metadata state " + stateFile, e);
        }
    }

    private IllegalStateException stateError(int line, String message) {
        return new IllegalStateException("Invalid dimension metadata state " + stateFile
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
            Path temporary = Files.createTempFile(parent, ".dimension-metadata-", ".tmp");
            try {
                try (BufferedWriter writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                    writer.write(STATE_HEADER);
                    writer.newLine();
                    entriesByRepository.values().stream()
                            .sorted(Comparator.comparing(Entry::repository))
                            .forEach(entry -> {
                                try {
                                    writer.write(Integer.toString(entry.poolIndex()));
                                    writer.write('\t');
                                    writer.write(entry.repository());
                                    writer.write('\t');
                                    writer.write(Integer.toString(entry.bounds().origin().getX()));
                                    writer.write('\t');
                                    writer.write(Integer.toString(entry.bounds().origin().getY()));
                                    writer.write('\t');
                                    writer.write(Integer.toString(entry.bounds().origin().getZ()));
                                    writer.write('\t');
                                    writer.write(Integer.toString(entry.bounds().size().getX()));
                                    writer.write('\t');
                                    writer.write(Integer.toString(entry.bounds().size().getY()));
                                    writer.write('\t');
                                    writer.write(Integer.toString(entry.bounds().size().getZ()));
                                    writer.write('\t');
                                    // An unset icon is persisted as an empty
                                    // field, which loads back as the default.
                                    writer.write(entry.icon() == null ? "" : entry.icon());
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
                // durable assignment. The IOException propagates instead (the
                // caller rolls back its in-memory assignment), and the
                // temporary file is removed below.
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
            throw new UncheckedIOException("Could not persist dimension metadata state " + stateFile, e);
        }
    }

    /**
     * One repository's stable pool identity, initial workspace bounds, and
     * optional display icon.  A {@code null} icon means the repository uses
     * the default representation.
     */
    public record Entry(String repository, int poolIndex, Bounds bounds, String icon) {
        /** Creates an entry without a display icon (the default). */
        public Entry(String repository, int poolIndex, Bounds bounds) {
            this(repository, poolIndex, bounds, null);
        }

        public Entry {
            RepoManager.validateRepositoryName(repository);
            validatePoolIndex(poolIndex);
            Objects.requireNonNull(bounds, "bounds");
            validateIcon(icon);
        }

        /** Returns a copy of this entry whose display icon is {@code newIcon}. */
        public Entry withIcon(String newIcon) {
            return new Entry(repository, poolIndex, bounds, newIcon);
        }

        /** The pool dimension ID derived from this entry's pool index. */
        public Identifier dimensionId() {
            return DimensionMetadata.dimensionId(poolIndex);
        }
    }

    /** An axis-aligned workspace region: an inclusive origin plus a positive size. */
    public record Bounds(BlockPos origin, Vec3i size) {
        public Bounds {
            Objects.requireNonNull(origin, "origin");
            Objects.requireNonNull(size, "size");
            if (size.getX() <= 0 || size.getY() <= 0 || size.getZ() <= 0) {
                throw new IllegalArgumentException("Dimension metadata bounds must be positive");
            }
        }

        /** The initial bounds every new assignment receives: (0, 0, 0) with 64 × 256 × 64. */
        public static Bounds defaultBounds() {
            // BlockPos and Vec3i are immutable value types, so the constants
            // can be shared without risking aliasing.
            return new Bounds(DEFAULT_BOUNDS_ORIGIN, DEFAULT_BOUNDS_SIZE);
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