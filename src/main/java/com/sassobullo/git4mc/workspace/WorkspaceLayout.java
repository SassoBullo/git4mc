package com.sassobullo.git4mc.workspace;

import com.sassobullo.git4mc.repo.RepoManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.phys.AABB;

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
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Assigns repository names to fixed, non-overlapping regions in the shared
 * workspace dimension.
 *
 * <p>The initial slot is derived from SHA-256 rather than from repository
 * iteration order.  A slot which is already occupied is probed forwards and
 * the resulting assignment is saved below the repository root.  Consequently
 * adding a repository can allocate a new region, but can never move a region
 * which has already been assigned.</p>
 *
 * <p>This class does not access a world.  World access and its thread checks
 * live in {@link BuildSnapshot} and {@link WorkspaceManager}.</p>
 */
public final class WorkspaceLayout {
    public static final String MOD_ID = "git4mc";
    public static final String WORKSPACE_PATH = "workspace";
    public static final Identifier DIMENSION_ID =
            Identifier.fromNamespaceAndPath(MOD_ID, WORKSPACE_PATH);

    /** The level registry key used by {@code MinecraftServer.getLevel}. */
    public static final ResourceKey<Level> WORKSPACE_DIMENSION =
            ResourceKey.create(Registries.DIMENSION, DIMENSION_ID);
    /** The level-stem registry key used by the data-pack dimension JSON. */
    public static final ResourceKey<LevelStem> WORKSPACE_LEVEL_STEM =
            ResourceKey.create(Registries.LEVEL_STEM, DIMENSION_ID);

    // Short aliases are useful to command integrations which think in terms of
    // a level rather than a level stem.
    public static final ResourceKey<Level> WORKSPACE_LEVEL = WORKSPACE_DIMENSION;
    public static final ResourceKey<LevelStem> WORKSPACE_STEM = WORKSPACE_LEVEL_STEM;

    public static final int REGION_WIDTH = 64;
    public static final int REGION_HEIGHT = 256;
    public static final int REGION_LENGTH = 64;
    public static final Vec3i REGION_SIZE =
            new Vec3i(REGION_WIDTH, REGION_HEIGHT, REGION_LENGTH);

    /** A gap between regions keeps entity bounding boxes from straddling neighbours. */
    public static final int REGION_STRIDE = 128;
    /** A power-of-two slot space makes hashing and probing inexpensive. */
    public static final int SLOT_COUNT = 1 << 16;
    public static final int MAX_SLOT = SLOT_COUNT - 1;
    /** Slots are arranged as a 256 by 256 grid in the horizontal plane. */
    public static final int GRID_COLUMNS = 256;
    public static final int GRID_ROWS = SLOT_COUNT / GRID_COLUMNS;

    private static final String STATE_FILE_NAME = "workspace-layout.tsv";
    private static final String STATE_HEADER = "# git4mc workspace layout v1";
    private static final long MAX_STATE_BYTES = 16L * 1024L * 1024L;
    private static final Map<Path, Object> STATE_LOCKS = new ConcurrentHashMap<>();

    private final Path stateFile;
    private final Object mutex;
    private final Map<String, Integer> slotsByRepository = new HashMap<>();
    private final Map<Integer, String> repositoriesBySlot = new HashMap<>();
    private boolean loaded;

    /** Creates an in-memory layout, primarily for deterministic layout tools and tests. */
    public WorkspaceLayout() {
        this.stateFile = null;
        this.mutex = new Object();
    }

    /**
     * Creates a layout backed by a state file.  If {@code stateFile} is an
     * existing directory, the conventional state file below it is used.
     */
    public WorkspaceLayout(Path stateFile) {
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

    /** Returns a persistent layout stored in the server-save repository root. */
    public static WorkspaceLayout forRepositoryRoot(Path repositoryRoot) {
        Objects.requireNonNull(repositoryRoot, "repositoryRoot");
        Path root = repositoryRoot.toAbsolutePath().normalize();
        return new WorkspaceLayout(root.resolve(".git4mc").resolve(STATE_FILE_NAME));
    }

    /** Alias for {@link #forRepositoryRoot(Path)}. */
    public static WorkspaceLayout atRepositoryRoot(Path repositoryRoot) {
        return forRepositoryRoot(repositoryRoot);
    }

    public Optional<Path> stateFile() {
        return Optional.ofNullable(stateFile);
    }

    /**
     * Returns the stable region for a repository, allocating and persisting a
     * slot on first use.
     */
    public Region regionFor(String repository) {
        String validRepository = RepoManager.validateRepositoryName(repository);
        synchronized (mutex) {
            reloadIfPresent();
            Integer existing = slotsByRepository.get(validRepository);
            if (existing != null) {
                return regionForSlot(validRepository, existing);
            }

            int slot = hashSlot(validRepository);
            while (repositoriesBySlot.containsKey(slot)) {
                slot = (slot + 1) % SLOT_COUNT;
                if (slot == hashSlot(validRepository)) {
                    throw new IllegalStateException("Workspace region slot space is full");
                }
            }

            slotsByRepository.put(validRepository, slot);
            repositoriesBySlot.put(slot, validRepository);
            try {
                persist();
            } catch (RuntimeException e) {
                // Do not leave an in-memory assignment which was not durable.
                slotsByRepository.remove(validRepository);
                repositoriesBySlot.remove(slot);
                throw e;
            }
            return regionForSlot(validRepository, slot);
        }
    }

    /** Alias for {@link #regionFor(String)}. */
    public Region assign(String repository) {
        return regionFor(repository);
    }

    /** Returns a repository's slot without allocating a new assignment. */
    public OptionalInt slotIfAssigned(String repository) {
        String validRepository = RepoManager.validateRepositoryName(repository);
        synchronized (mutex) {
            reloadIfPresent();
            Integer slot = slotsByRepository.get(validRepository);
            return slot == null ? OptionalInt.empty() : OptionalInt.of(slot);
        }
    }

    public boolean isAssigned(String repository) {
        return slotIfAssigned(repository).isPresent();
    }

    /**
     * Releases a newly-created assignment after an initialization attempt
     * fails.  This is package-private so world initialization can be
     * transactional without making assignment mutation part of the public API.
     */
    void releaseAssignment(String repository, int slot) {
        String validRepository = RepoManager.validateRepositoryName(repository);
        synchronized (mutex) {
            reloadIfPresent();
            if (!Integer.valueOf(slot).equals(slotsByRepository.get(validRepository))
                    || !validRepository.equals(repositoriesBySlot.get(slot))) {
                return;
            }
            slotsByRepository.remove(validRepository);
            repositoriesBySlot.remove(slot);
            try {
                persist();
            } catch (RuntimeException e) {
                // Keep the in-memory state consistent with the durable state
                // when releasing the assignment could not be saved.
                slotsByRepository.put(validRepository, slot);
                repositoriesBySlot.put(slot, validRepository);
                throw e;
            }
        }
    }

    /** Returns all current assignments in deterministic repository-name order. */
    public List<Region> regions() {
        synchronized (mutex) {
            reloadIfPresent();
            List<Region> result = new ArrayList<>();
            slotsByRepository.forEach((repository, slot) ->
                    result.add(regionForSlot(repository, slot)));
            result.sort(Comparator.comparing(Region::repository));
            return List.copyOf(result);
        }
    }

    /** Constructs a region for an explicitly selected slot. */
    public static Region regionForSlot(String repository, int slot) {
        String validRepository = RepoManager.validateRepositoryName(repository);
        if (slot < 0 || slot >= SLOT_COUNT) {
            throw new IllegalArgumentException("Workspace slot out of range: " + slot);
        }
        int column = slot % GRID_COLUMNS;
        int row = slot / GRID_COLUMNS;
        final int x;
        final int z;
        try {
            x = Math.multiplyExact(column, REGION_STRIDE);
            z = Math.multiplyExact(row, REGION_STRIDE);
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("Workspace slot is too large: " + slot, e);
        }
        return new Region(validRepository, slot, new BlockPos(x, 0, z), REGION_SIZE);
    }

    /** Returns the uncollided SHA-256 slot for a repository name. */
    public static int hashSlot(String repository) {
        String validRepository = RepoManager.validateRepositoryName(repository);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(validRepository.getBytes(StandardCharsets.UTF_8));
            // SLOT_COUNT is a power of two, so the low sixteen bits provide
            // the slot without depending on the grid's row/column mapping.
            int value = ((hash[0] & 0xff) << 8) | (hash[1] & 0xff);
            return value & MAX_SLOT;
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError("SHA-256 is required by the Java platform", e);
        }
    }

    /** Validates that a region lies wholly inside the shared workspace level. */
    public static void validateRegion(Level level, Region region) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(region, "region");
        if (!WORKSPACE_DIMENSION.equals(level.dimension())) {
            throw new IllegalArgumentException("Region '" + region.repository()
                    + "' does not belong to workspace dimension " + DIMENSION_ID);
        }
        long maxX = (long) region.origin().getX() + region.size().getX() - 1L;
        long maxY = (long) region.origin().getY() + region.size().getY() - 1L;
        long maxZ = (long) region.origin().getZ() + region.size().getZ() - 1L;
        if (maxX > Integer.MAX_VALUE || maxY > Integer.MAX_VALUE || maxZ > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Workspace region '" + region.repository()
                    + "' coordinates overflow");
        }
        int minY = level.dimensionType().minY();
        int maxLevelY = minY + level.dimensionType().height() - 1;
        if (region.origin().getY() < minY || maxY > maxLevelY) {
            throw new IllegalArgumentException("Workspace region '" + region.repository()
                    + "' does not fit in dimension Y range " + minY + ".." + maxLevelY);
        }

        // A Level does not expose its border directly, but a server-backed
        // level can resolve the corresponding ServerLevel.  Checking both
        // corners is sufficient because a world border is rectangular.  Do
        // not silently accept a region when that border cannot be resolved:
        // callers must not turn an unavailable safety check into permission.
        ServerLevel serverLevel = level instanceof ServerLevel server
                ? server
                : level.getServer() == null
                        ? null
                        : level.getServer().getLevel(level.dimension());
        if (serverLevel == null) {
            throw new IllegalStateException("Cannot resolve the workspace world border for region '"
                    + region.repository() + "'");
        }
        validateWorldBorder(region, serverLevel.getWorldBorder());
    }

    /** Checks the full horizontal block volume against an already-resolved border. */
    static void validateWorldBorder(Region region, WorldBorder border) {
        Objects.requireNonNull(region, "region");
        if (border == null) {
            throw new IllegalStateException("Workspace world border is unavailable for region '"
                    + region.repository() + "'");
        }
        BlockPos max = region.max();
        // BlockPos checks alone would accept a fractional border which cuts
        // through the maximum block.  The AABB includes the full block volume.
        AABB bounds = AABB.encapsulatingFullBlocks(region.origin(), max);
        if (!border.isWithinBounds(bounds)) {
            throw new IllegalArgumentException("Workspace region '" + region.repository()
                    + "' does not fit inside the workspace world border");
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
            throw new IllegalStateException("Workspace layout state is not a regular file: " + stateFile);
        }

        try {
            if (Files.size(stateFile) > MAX_STATE_BYTES) {
                throw new IllegalStateException("Workspace layout state is too large: " + stateFile);
            }
            Map<String, Integer> newSlots = new HashMap<>();
            Map<Integer, String> newRepositories = new HashMap<>();
            try (BufferedReader reader = Files.newBufferedReader(stateFile, StandardCharsets.UTF_8)) {
                String line;
                int lineNumber = 0;
                while ((line = reader.readLine()) != null) {
                    lineNumber++;
                    if (line.isBlank() || line.startsWith("#")) {
                        continue;
                    }
                    String[] fields = line.split("\\t", -1);
                    if (fields.length != 2) {
                        throw stateError(lineNumber, "expected slot and repository separated by a tab");
                    }
                    final int slot;
                    try {
                        slot = Integer.parseInt(fields[0]);
                    } catch (NumberFormatException e) {
                        throw stateError(lineNumber, "invalid slot '" + fields[0] + "'");
                    }
                    if (slot < 0 || slot >= SLOT_COUNT) {
                        throw stateError(lineNumber, "slot out of range");
                    }
                    String repository;
                    try {
                        repository = RepoManager.validateRepositoryName(fields[1]);
                    } catch (IllegalArgumentException e) {
                        throw stateError(lineNumber, "invalid repository name");
                    }
                    if (newSlots.containsKey(repository) || newRepositories.containsKey(slot)) {
                        throw stateError(lineNumber, "duplicate repository or slot assignment");
                    }
                    newSlots.put(repository, slot);
                    newRepositories.put(slot, repository);
                }
            }
            slotsByRepository.clear();
            slotsByRepository.putAll(newSlots);
            repositoriesBySlot.clear();
            repositoriesBySlot.putAll(newRepositories);
            loaded = true;
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read workspace layout state " + stateFile, e);
        }
    }

    private IllegalStateException stateError(int line, String message) {
        return new IllegalStateException("Invalid workspace layout state " + stateFile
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
            Path temporary = Files.createTempFile(parent, ".workspace-layout-", ".tmp");
            try {
                try (BufferedWriter writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                    writer.write(STATE_HEADER);
                    writer.newLine();
                    slotsByRepository.entrySet().stream()
                            .sorted(Map.Entry.comparingByKey())
                            .forEach(entry -> {
                                try {
                                    writer.write(Integer.toString(entry.getValue()));
                                    writer.write('\t');
                                    writer.write(entry.getKey());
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
            throw new UncheckedIOException("Could not persist workspace layout state " + stateFile, e);
        }
    }

    /** A bounded axis-aligned workspace region. */
    public record Region(String repository, int slot, BlockPos origin, Vec3i size) {
        public Region {
            RepoManager.validateRepositoryName(repository);
            Objects.requireNonNull(origin, "origin");
            Objects.requireNonNull(size, "size");
            if (slot < 0 || slot >= SLOT_COUNT) {
                throw new IllegalArgumentException("Workspace slot out of range: " + slot);
            }
            if (size.getX() <= 0 || size.getY() <= 0 || size.getZ() <= 0) {
                throw new IllegalArgumentException("Workspace region dimensions must be positive");
            }
        }

        /** Inclusive maximum corner. */
        public BlockPos max() {
            return offsetExact(size.getX() - 1, size.getY() - 1, size.getZ() - 1);
        }

        /** Exclusive maximum corner, useful for chunk and bounds calculations. */
        public BlockPos end() {
            return offsetExact(size.getX(), size.getY(), size.getZ());
        }

        public boolean contains(BlockPos pos) {
            Objects.requireNonNull(pos, "pos");
            return pos.getX() >= origin.getX()
                    && (long) pos.getX() <= (long) origin.getX() + size.getX() - 1L
                    && pos.getY() >= origin.getY()
                    && (long) pos.getY() <= (long) origin.getY() + size.getY() - 1L
                    && pos.getZ() >= origin.getZ()
                    && (long) pos.getZ() <= (long) origin.getZ() + size.getZ() - 1L;
        }

        public boolean contains(double x, double y, double z) {
            return x >= origin.getX() && x < (double) origin.getX() + size.getX()
                    && y >= origin.getY() && y < (double) origin.getY() + size.getY()
                    && z >= origin.getZ() && z < (double) origin.getZ() + size.getZ();
        }

        /** The preferred player destination, one block above the foundation. */
        public BlockPos spawn() {
            return offsetExact(size.getX() / 2, Math.min(1, size.getY() - 1), size.getZ() / 2);
        }

        private BlockPos offsetExact(int x, int y, int z) {
            return new BlockPos(
                    Math.addExact(origin.getX(), x),
                    Math.addExact(origin.getY(), y),
                    Math.addExact(origin.getZ(), z));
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
