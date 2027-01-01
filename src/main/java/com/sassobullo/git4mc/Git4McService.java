package com.sassobullo.git4mc;

import com.sassobullo.git4mc.download.SchematicHttpConfig;
import com.sassobullo.git4mc.download.SchematicHttpServer;
import com.sassobullo.git4mc.repo.CommitInfo;
import com.sassobullo.git4mc.repo.RepoManager;
import com.sassobullo.git4mc.repo.ReleaseInfo;
import com.sassobullo.git4mc.repo.StatusInfo;
import com.sassobullo.git4mc.workspace.BlockIgnoreStore;
import com.sassobullo.git4mc.workspace.BuildSnapshot;
import com.sassobullo.git4mc.workspace.DimensionMetadata;
import com.sassobullo.git4mc.workspace.EntityPreset;
import com.sassobullo.git4mc.workspace.EntityPresetStore;
import com.sassobullo.git4mc.workspace.WorkspaceManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;

/**
 * The server-save backed state used by commands and chest menus.
 *
 * <p>All world access is performed by {@link WorkspaceManager} on the server
 * thread. Git operations and schematic files live below the save's {@code data}
 * directory, so they survive restarts and are not stored in the mod jar.</p>
 */
public final class Git4McService implements AutoCloseable {
    private static final String STATE_DIRECTORY = "git4mc";
    private static final String HTTP_CONFIG_FILE = "http.properties";

    private final MinecraftServer server;
    private final Path stateDirectory;
    private final RepoManager repositories;
    private final WorkspaceManager workspaces;
    private final DimensionMetadata dimensionMetadata;
    /** Task 30 (GitHub issue #1): the per-repository block ignore store. */
    private final BlockIgnoreStore blockIgnores;
    /** Task 48: the per-repository entity capture preset store. */
    private final EntityPresetStore entityPresets;
    private final Path exportDirectory;
    private final Path httpConfigFile;

    private SchematicHttpConfig httpConfig;
    private SchematicHttpServer httpServer;

    public Git4McService(MinecraftServer server) {
        this.server = Objects.requireNonNull(server, "server");
        this.stateDirectory = server.getWorldPath(LevelResource.DATA)
                .resolve(STATE_DIRECTORY).toAbsolutePath().normalize();
        this.repositories = new RepoManager(stateDirectory.resolve("repositories"));
        // Task 18's metadata model, wired in by task 24 for the per-repository
        // display icon.  Like the other state it lives below data/git4mc/ and
        // never touches a world; malformed state fails explicitly here instead
        // of silently resetting the metadata.  Built before the workspace
        // manager because task 28's per-player select/teleport API consumes
        // it through the manager's constructor.
        this.dimensionMetadata = DimensionMetadata.forStateDirectory(stateDirectory);
        // Task 30 (GitHub issue #1): the per-repository block ignore list is
        // pure capture policy below the same state directory.  It is wired
        // into the workspace manager so every capture path — commits,
        // releases, exports, and status — consults it, and into the service
        // so commands and GUIs configure it.
        this.blockIgnores = BlockIgnoreStore.forStateDirectory(stateDirectory);
        // Task 48: the entity capture preset store is the versioned companion
        // of the block ignore list below the same state directory; existing
        // installations have no preset file and default to none.
        this.entityPresets = EntityPresetStore.forStateDirectory(stateDirectory);
        this.workspaces = new WorkspaceManager(server, repositories, dimensionMetadata,
                blockIgnores, entityPresets);
        this.exportDirectory = stateDirectory.resolve("schematics");
        this.httpConfigFile = stateDirectory.resolve(HTTP_CONFIG_FILE);
        this.httpConfig = loadHttpConfig();
        this.httpServer = new SchematicHttpServer(exportDirectory, httpConfig);
        if (httpConfig.enabled()) {
            try {
                httpServer.start();
            } catch (IOException e) {
                // A bad optional listener must not prevent the server from
                // starting. The status command can report/retry it later.
                Git4Mc.LOGGER.warn("Could not start the schematic HTTP listener: {}", e.getMessage());
            }
        }
    }

    public MinecraftServer server() {
        return server;
    }

    public RepoManager repositories() {
        return repositories;
    }

    public RepoManager repoManager() {
        return repositories;
    }

    public WorkspaceManager workspaces() {
        return workspaces;
    }

    public WorkspaceManager workspaceManager() {
        return workspaces;
    }

    /**
     * Task 28: per-player repository selection and teleport through the
     * dimension pool — selecting {@code repository} affects only {@code
     * player} (selection and teleport target that player's UUID alone) and
     * fails explicitly without leaving selection and location inconsistent.
     * See {@link WorkspaceManager#selectAndTeleport} for the full contract;
     * task 29 wires commands and GUIs to this method.
     */
    public void selectAndTeleport(ServerPlayer player, String repository) {
        workspaces.selectAndTeleport(player, repository);
    }

    /**
     * Task 28: the defined no-selection destination — sends {@code player} to
     * the overworld/display dimension at the border-adjusted respawn position
     * and ends with the player's selection cleared.  See
     * {@link WorkspaceManager#teleportToDefaultDestination}.
     */
    public void teleportToDefaultDestination(ServerPlayer player) {
        workspaces.teleportToDefaultDestination(player);
    }

    /**
     * Task 38 (GitHub issue #10): permanently delete a repository — its Git
     * data (history, refs, releases, and working-tree snapshot), pool region
     * and metadata entry (pool index and display icon), block ignore list,
     * active-repository selection, and stale per-player selections — through
     * the workspace manager's ordered, player-safe removal.  Callers gate the
     * operation (operator permission plus explicit confirmation) and run it on
     * the server thread.
     */
    public void deleteRepository(String repository) {
        workspaces.deleteRepository(repository);
    }

    public Path stateDirectory() {
        return stateDirectory;
    }

    /** Returns the save-backed dimension metadata store (task 18 model). */
    public DimensionMetadata dimensionMetadata() {
        return dimensionMetadata;
    }

    /**
     * Returns the persisted display-icon block identifier for a repository,
     * or empty when the repository uses the default chest representation
     * (task 24).  The identifier is resolved to an item by the GUI, which
     * falls back to the default for unresolvable values.
     */
    public Optional<String> repositoryIcon(String repository) {
        return dimensionMetadata.entryIfPresent(repository)
                .map(DimensionMetadata.Entry::icon);
    }

    /**
     * Persists {@code blockIdentifier} as the repository's display icon.
     * Callers must validate the identifier against the block registry first;
     * the metadata store enforces only basic storage constraints.
     */
    public void setRepositoryIcon(String repository, String blockIdentifier) {
        dimensionMetadata.setIcon(repository, blockIdentifier);
    }

    // Task 44: the reset/clear facade (clearRepositoryIcon) was removed
    // together with DimensionMetadata.clearIcon.  Setting an icon remains the
    // only icon mutation; repositories without one use the default chest.

    /**
     * Task 35 (GitHub issue #7): returns the persisted foundation material
     * block identifier for a repository, or empty when the repository uses
     * the default bedrock foundation.  The identifier is resolved to a
     * registry block when the foundation is laid, which falls back to
     * bedrock for unresolvable values; the metadata store enforces only the
     * basic storage constraints (same contract as the display icon).  Task
     * 35 design change (2027-01-01): the reserved {@link
     * DimensionMetadata#NO_PLATFORM_MATERIAL} sentinel is a valid persisted
     * value — the repository has no foundation layer and nothing is laid.
     */
    public Optional<String> foundationMaterial(String repository) {
        return dimensionMetadata.entryIfPresent(repository)
                .map(DimensionMetadata.Entry::material);
    }

    /**
     * Task 35: persists {@code material} as the repository's foundation
     * material.  Callers must validate the identifier against the block
     * registry first (or accept the reserved {@link
     * DimensionMetadata#NO_PLATFORM_MATERIAL} no-platform sentinel, which
     * the registry does not define); the metadata store enforces only the
     * basic storage constraints.  The change takes effect on the next
     * explicit reset or foundation laying — an existing complete foundation
     * is never rewritten by the change alone.
     */
    public void setFoundationMaterial(String repository, String material) {
        dimensionMetadata.setFoundationMaterial(repository, material);
    }

    /**
     * Task 35: the combined base configuration of a repository — its
     * workspace bounds, whose origin Y is the foundation/platform level and
     * whose size carries the platform height and the footprint dimensions —
     * or empty when the repository has no pool assignment yet.  An
     * unassigned repository operates with
     * {@link DimensionMetadata.Bounds#defaultBounds()} and the default
     * bedrock foundation.
     */
    public Optional<DimensionMetadata.Bounds> workspaceBounds(String repository) {
        return dimensionMetadata.entryIfPresent(repository)
                .map(DimensionMetadata.Entry::bounds);
    }

    /**
     * Task 35: sets the repository's full workspace bounds (origin plus
     * size) and persists the result.  The bounds are validated before any
     * state changes — the origin stays within the workspace dimension's Y
     * range, every size component is positive, the footprint stays within
     * the maximum footprint, and the block volume stays within the maximum
     * block volume.  The new bounds take effect on the next workspace
     * operation; an existing foundation or build is never moved, resized,
     * or erased by a bounds change alone.
     */
    public void setWorkspaceBounds(String repository, DimensionMetadata.Bounds bounds) {
        dimensionMetadata.setBounds(repository, bounds);
    }

    /**
     * Task 35: moves only the foundation/platform Y level — the bounds
     * origin Y — keeping the current X/Z origin and size.  An unassigned
     * repository is measured against
     * {@link DimensionMetadata.Bounds#defaultBounds()}.  Validation happens
     * as in {@link #setWorkspaceBounds}.
     */
    public void setFoundationYLevel(String repository, int foundationYLevel) {
        DimensionMetadata.Bounds current = currentBounds(repository);
        dimensionMetadata.setBounds(repository, new DimensionMetadata.Bounds(
                new BlockPos(current.origin().getX(), foundationYLevel,
                        current.origin().getZ()),
                current.size()));
    }

    /**
     * Task 35: changes only the base size — the bounds size (platform
     * height and footprint dimensions) — keeping the current origin.  An
     * unassigned repository is measured against
     * {@link DimensionMetadata.Bounds#defaultBounds()}.  Validation happens
     * as in {@link #setWorkspaceBounds}.
     */
    public void setBaseSize(String repository, Vec3i size) {
        DimensionMetadata.Bounds current = currentBounds(repository);
        dimensionMetadata.setBounds(repository,
                new DimensionMetadata.Bounds(current.origin(), size));
    }

    /** The repository's persisted bounds, or the defaults it would receive. */
    private DimensionMetadata.Bounds currentBounds(String repository) {
        return dimensionMetadata.entryIfPresent(repository)
                .map(DimensionMetadata.Entry::bounds)
                .orElse(DimensionMetadata.Bounds.defaultBounds());
    }

    /**
     * Task 30 (GitHub issue #1): returns the persisted block ignore store
     * below the save's state directory.  Capture consults it through the
     * workspace manager; commands and GUIs configure it through the methods
     * below.
     */
    public BlockIgnoreStore blockIgnores() {
        return blockIgnores;
    }

    /**
     * Returns the repository's ignored block identifiers in sorted order, or
     * an empty list when the repository ignores nothing.
     */
    public List<String> ignoredBlocks(String repository) {
        return blockIgnores.ignoredBlocks(repository);
    }

    /**
     * Adds {@code blockId} to the repository's ignore list: new captures omit
     * the block, existing snapshots keep it. Callers must validate the
     * identifier against the block registry first; the store enforces only
     * basic storage constraints (same contract as the display icon).
     */
    public void addIgnoredBlock(String repository, String blockId) {
        blockIgnores.add(repository, blockId);
    }

    /**
     * Removes {@code blockId} from the repository's ignore list so new
     * captures include the block again. Removing an identifier the repository
     * does not ignore is an idempotent no-op.
     */
    public void removeIgnoredBlock(String repository, String blockId) {
        blockIgnores.remove(repository, blockId);
    }

    /**
     * Clears the repository's entire ignore list; new captures include every
     * block again. Clearing a repository without a list is an idempotent
     * no-op.
     */
    public void clearIgnoredBlocks(String repository) {
        blockIgnores.clear(repository);
    }

    /**
     * Task 48: returns the persisted entity preset store below the save's
     * state directory.  Capture consults it through the workspace manager;
     * commands and GUIs configure it through the methods below.
     */
    public EntityPresetStore entityPresets() {
        return entityPresets;
    }

    /**
     * Task 48: returns the repository's entity capture preset, or
     * {@link EntityPreset#NONE} when the repository has not chosen one.
     */
    public EntityPreset entityPreset(String repository) {
        return entityPresets.preset(repository);
    }

    /**
     * Task 48: selects {@code preset} for the repository, replacing the
     * previous selection: new captures omit preset-matching entities,
     * existing snapshots keep them.  Players are never captured under any
     * preset.
     */
    public void setEntityPreset(String repository, EntityPreset preset) {
        entityPresets.set(repository, preset);
    }

    public Path exportDirectory() {
        return exportDirectory;
    }

    public SchematicHttpConfig httpConfig() {
        return httpConfig;
    }

    public boolean httpRunning() {
        return httpServer.isRunning();
    }

    public List<com.sassobullo.git4mc.repo.RepoInfo> listRepositories() {
        return repositories.listRepositories();
    }

    public List<CommitInfo> log(String repository) {
        return repositories.log(repository);
    }

    /**
     * Task 34: the current HEAD commit of a repository, used to mark it in
     * the {@code log} command output and the GUI commit log. Empty for a
     * repository with no commits — no HEAD exists there, and that is not an
     * error.
     */
    public Optional<CommitInfo> headCommit(String repository) {
        return repositories.headCommit(repository);
    }

    public StatusInfo status(String repository) {
        String validRepository = RepoManager.validateRepositoryName(repository);
        repositories.openRepository(validRepository);
        // The world is the source of truth for uncommitted edits.  Refresh the
        // working file before asking Git for status; otherwise a block placed
        // after the last commit is incorrectly reported as a clean tree.
        // Task 40: the refresh covers pool-only assignments too — the capture
        // resolves the repository's single destination (its pool dimension
        // when assigned, the legacy shared region otherwise).
        if (workspaces.isAssigned(validRepository)) {
            workspaces.captureWorkspace(validRepository);
        }
        return repositories.status(validRepository);
    }

    public List<ReleaseInfo> listReleases(String repository) {
        return repositories.listReleases(repository);
    }

    /**
     * Captures and commits the selected workspace. Task 32: with no acting
     * player this records the server identity (git config with the
     * {@code git4mc} fallback), like a console commit.
     */
    public CommitInfo commitActive(String message) {
        String repository = workspaces.requireActiveRepository();
        byte[] snapshot = workspaces.captureWorkspace(repository);
        return repositories.commitSnapshot(repository, message, snapshot);
    }

    /** Checks out a revision and restores the resulting working-tree snapshot. */
    public CommitInfo checkoutActive(String ref) {
        return checkoutRepository(workspaces.requireActiveRepository(), ref);
    }

    /**
     * Checks out a revision without leaving Git and the world in different
     * states when restoration or checkout fails. After Git succeeds, the actual
     * working-tree snapshot is restored into the world so uncommitted changes
     * are preserved. A failed world restoration puts the previous world back
     * on a best-effort basis and rolls Git back to its exact prior state. A
     * Git failure before the callback leaves the world untouched.
     */
    public CommitInfo checkoutRepository(String repository, String ref) {
        String validRepository = RepoManager.validateRepositoryName(repository);
        // Persist the live region before Git evaluates the checkout.  JGit can
        // then either preserve the dirty snapshot or reject a conflicting
        // checkout, rather than silently checking out stale file bytes over
        // uncommitted world edits.
        byte[] previousWorld = workspaces.captureWorkspace(validRepository);
        return CheckoutTransaction.run(
                previousWorld,
                data -> workspaces.restoreRegion(validRepository, data),
                postCheckout -> repositories.checkout(validRepository, ref, postCheckout));
    }

    /**
     * Restores a local release without changing the current HEAD.
     *
     * <p>Loading is transactional between the live workspace and its
     * working-tree build.snapshot: the new snapshot is written first with
     * atomic replacement, so a failed snapshot write leaves the world
     * untouched, and a failed world restoration writes the previous snapshot
     * bytes back. A rollback failure is reported as a suppressed exception on
     * the original failure.</p>
     */
    public void loadRelease(String repository, String releaseName) {
        String validRepository = RepoManager.validateRepositoryName(repository);
        byte[] data = repositories.readReleaseSnapshot(validRepository, releaseName);
        workspaces.restoreWorkspace(validRepository, data);
    }

    public ReleaseInfo createRelease(String repository, String releaseName, String notes) {
        return repositories.createRelease(repository, releaseName, notes);
    }

    /**
     * Writes a compressed vanilla structure snapshot to the schematic export
     * directory. A blank ref means capture the current workspace; otherwise the
     * snapshot is read from that commit, branch, tag, or tree.
     */
    public Path exportSchematic(String repository, String ref) {
        Objects.requireNonNull(repository, "repository");
        repositories.openRepository(repository);
        final byte[] data;
        final String revision;
        if (ref == null || ref.isBlank()) {
            data = workspaces.captureWorkspace(repository);
            revision = "workspace";
        } else {
            revision = ref.trim();
            data = repositories.readSnapshot(repository, revision);
        }
        String revisionKey = ref == null || ref.isBlank() ? "workspace" : "ref:" + revision;
        return writeSchematic(repository, revision, revisionKey, data);
    }

    private Path writeSchematic(
            String repository, String revision, String revisionKey, byte[] data
    ) {
        try {
            Files.createDirectories(exportDirectory);
            byte[] exportData = BuildSnapshot.exportSchematic(data);
            String fileName = fileName(repository, revision, revisionKey, exportData);
            Path output = exportDirectory.resolve(fileName).normalize();
            if (!output.getParent().equals(exportDirectory)) {
                throw new IOException("Schematic output escapes the export directory");
            }
            Path temporary = Files.createTempFile(exportDirectory, ".schematic-", ".tmp");
            try {
                Files.write(temporary, exportData);
                // Atomic-only replacement: a non-atomic fallback could copy
                // over the existing export and fail partway, losing it. The
                // IOException propagates instead and the temporary file is
                // removed below, so existing state stays untouched.
                Files.move(temporary, output,
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException ignored) {
                    // Best-effort cleanup only.
                }
            }
            return output;
        } catch (IOException e) {
            throw new IllegalStateException("Could not write schematic export", e);
        }
    }

    /** Exports exactly the tagged snapshot, even if a branch has the same name. */
    public Path exportReleaseSchematic(String repository, String releaseName) {
        String validRepository = RepoManager.validateRepositoryName(repository);
        repositories.openRepository(validRepository);
        byte[] data = repositories.readReleaseSnapshot(validRepository, releaseName);
        return writeSchematic(validRepository, releaseName, "release:" + releaseName, data);
    }

    public Path exportActiveSchematic(String ref) {
        return exportSchematic(workspaces.requireActiveRepository(), ref);
    }

    /** Returns a clickable URL when the optional listener is running. */
    public Optional<URI> downloadUri(Path file) {
        if (!httpServer.isRunning()) {
            return Optional.empty();
        }
        Path absolute = file.toAbsolutePath().normalize();
        if (!absolute.startsWith(exportDirectory)) {
            return Optional.empty();
        }
        String relative = exportDirectory.relativize(absolute).toString().replace('\\', '/');
        return Optional.of(httpServer.downloadUri(relative));
    }

    /** Enables or disables the HTTP listener and persists its configuration. */
    public void configureHttp(SchematicHttpConfig config) {
        Objects.requireNonNull(config, "config");
        SchematicHttpServer replacement = new SchematicHttpServer(exportDirectory, config);
        try {
            // A disabled replacement is intentionally a no-op.  Starting it
            // unconditionally would make "disable" open a new listener.
            if (config.enabled()) {
                replacement.start();
            }
            // Save before swapping so an I/O failure leaves the old listener
            // and the old on-disk configuration untouched.
            saveHttpConfig(config);
        } catch (IOException e) {
            replacement.close();
            throw new IllegalStateException("Could not start schematic HTTP server on "
                    + config.host() + ":" + config.port(), e);
        } catch (RuntimeException e) {
            replacement.close();
            throw e;
        }
        SchematicHttpServer previous = httpServer;
        httpServer = replacement;
        httpConfig = config;
        previous.close();
    }

    public void enableHttp(int port) {
        configureHttp(new SchematicHttpConfig(true, SchematicHttpConfig.DEFAULT_HOST, port));
    }

    public void disableHttp() {
        configureHttp(new SchematicHttpConfig(false, httpConfig.host(), httpConfig.port()));
    }

    @Override
    public void close() {
        httpServer.close();
    }

    private SchematicHttpConfig loadHttpConfig() {
        if (!Files.isRegularFile(httpConfigFile)) {
            return SchematicHttpConfig.disabled();
        }
        Properties properties = new Properties();
        try (InputStream input = Files.newInputStream(httpConfigFile)) {
            properties.load(input);
            boolean enabled = Boolean.parseBoolean(properties.getProperty("enabled", "false"));
            String host = properties.getProperty("host", SchematicHttpConfig.DEFAULT_HOST);
            int port = Integer.parseInt(properties.getProperty("port",
                    Integer.toString(SchematicHttpConfig.DEFAULT_PORT)));
            return new SchematicHttpConfig(enabled, host, port);
        } catch (IOException | RuntimeException e) {
            Git4Mc.LOGGER.warn("Ignoring invalid git4mc HTTP configuration {}: {}",
                    httpConfigFile, e.getMessage());
            return SchematicHttpConfig.disabled();
        }
    }

    private void saveHttpConfig(SchematicHttpConfig config) {
        Properties properties = new Properties();
        properties.setProperty("enabled", Boolean.toString(config.enabled()));
        properties.setProperty("host", config.host());
        properties.setProperty("port", Integer.toString(config.port()));
        try {
            Files.createDirectories(stateDirectory);
            Path temporary = Files.createTempFile(stateDirectory, ".http-", ".tmp");
            try {
                try (OutputStream output = Files.newOutputStream(temporary)) {
                    properties.store(output, "git4mc schematic HTTP configuration");
                }
                // Atomic-only replacement: a non-atomic fallback could copy
                // over the existing configuration and fail partway, losing
                // it. The IOException propagates instead (configureHttp then
                // keeps the previous listener and configuration), and the
                // temporary file is removed below.
                Files.move(temporary, httpConfigFile,
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException ignored) {
                    // Best-effort cleanup only.
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Could not save git4mc HTTP configuration", e);
        }
    }

    /**
     * Deterministic export filename: a readable {@code <repository>-<revision>}
     * prefix plus a SHA-256 hash over the repository name, the revision key
     * ({@code workspace}, {@code ref:<ref>}, or {@code release:<name>}), and
     * the exported bytes.  Package-private so the task 11 regression tests can
     * assert the hash inputs directly; all production callers go through
     * {@link #writeSchematic}.
     */
    static String fileName(
            String repository, String revision, String revisionKey, byte[] data
    ) {
        String repo = readablePart(repository, 40);
        String rev = readablePart(revision, 60);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(repository.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(revisionKey.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(data);
            String hash = HexFormat.of().formatHex(digest.digest());
            return repo + "-" + rev + "-" + hash + ".nbt";
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError("SHA-256 is required by the Java platform", e);
        }
    }

    private static String readablePart(String value, int maximumLength) {
        String readable = value.replaceAll("[^A-Za-z0-9._-]", "_");
        if (readable.isBlank()) {
            readable = "revision";
        }
        return readable.length() <= maximumLength
                ? readable : readable.substring(0, maximumLength);
    }
}
