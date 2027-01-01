package com.sassobullo.git4mc.workspace;

import com.sassobullo.git4mc.Git4Mc;
import com.sassobullo.git4mc.PlayerSelectionSync;
import com.sassobullo.git4mc.repo.RepoManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;

/**
 * Server-side entry point for repository workspaces.
 *
 * <p>Commands should call these methods from the server thread.  The manager
 * deliberately does not schedule work onto another thread: silently returning
 * before a capture or restoration would make command results and snapshot
 * writes race with world access.</p>
 *
 * <p>Task 40: every live workspace content operation — capture, restore,
 * reset, and block placement — resolves exactly one {@link
 * WorkspaceDestination} per repository first: a present {@link
 * DimensionMetadata} assignment is authoritative and selects the
 * repository's pool dimension and bounds, and only a repository without a
 * pool assignment falls back to the legacy shared-workspace layout.  The
 * legacy shared region of a pool-assigned repository is never read or
 * written.  All safety guarantees (dimension identity, bounds, overflow, Y
 * range, world border, server thread) are validated during resolution.</p>
 */
public final class WorkspaceManager {
    public static final ResourceKey<Level> WORKSPACE_DIMENSION = WorkspaceLayout.WORKSPACE_DIMENSION;
    public static final ResourceKey<Level> WORKSPACE_LEVEL = WorkspaceLayout.WORKSPACE_LEVEL;

    private static final String ACTIVE_REPOSITORY_FILE = "active-repository";

    private final MinecraftServer server;
    private final RepoManager repositories;
    private final WorkspaceLayout layout;
    /**
     * Task 28: the dimension-pool metadata store backing per-player
     * select/teleport.  Nullable: the legacy constructors keep working for
     * server-global paths, but {@link #selectAndTeleport} fails explicitly
     * without a store.  {@code Git4McService} always wires the save-backed
     * store.
     */
    private final DimensionMetadata dimensionMetadata;
    /**
     * Task 30 (GitHub issue #1): the per-repository block ignore store which
     * capture consults.  Nullable like {@link #dimensionMetadata}: the legacy
     * constructors keep working, and a manager without a store simply captures
     * every block.  {@code Git4McService} always wires the save-backed store.
     */
    private final BlockIgnoreStore blockIgnores;
    /**
     * Task 48: the per-repository entity capture preset store which capture
     * consults.  Nullable like {@link #blockIgnores}: the legacy constructors
     * keep working, and a manager without a store captures every non-player
     * entity ({@link EntityPreset#NONE}).  {@code Git4McService} always wires
     * the save-backed store.
     */
    private final EntityPresetStore entityPresets;
    private final Path activeRepositoryFile;
    private final Object activeMutex = new Object();
    private volatile String activeRepository;

    public WorkspaceManager(MinecraftServer server, RepoManager repositories) {
        this(server, repositories, (DimensionMetadata) null);
    }

    /**
     * Task 28: constructs the manager with the dimension-pool metadata store
     * required by the per-player select/teleport API.
     */
    public WorkspaceManager(MinecraftServer server, RepoManager repositories,
            DimensionMetadata dimensionMetadata) {
        this(server, repositories, dimensionMetadata, (BlockIgnoreStore) null);
    }

    /**
     * Task 30 (GitHub issue #1): constructs the manager with the per-repository
     * block ignore store which capture consults.
     */
    public WorkspaceManager(MinecraftServer server, RepoManager repositories,
            DimensionMetadata dimensionMetadata, BlockIgnoreStore blockIgnores) {
        this(server, repositories, WorkspaceLayout.forRepositoryRoot(
                Objects.requireNonNull(repositories, "repositories").root()),
                dimensionMetadata, blockIgnores);
    }

    /**
     * Task 48: constructs the manager with the per-repository block ignore
     * store and the entity capture preset store which capture consults.
     */
    public WorkspaceManager(MinecraftServer server, RepoManager repositories,
            DimensionMetadata dimensionMetadata, BlockIgnoreStore blockIgnores,
            EntityPresetStore entityPresets) {
        this(server, repositories, WorkspaceLayout.forRepositoryRoot(
                Objects.requireNonNull(repositories, "repositories").root()),
                dimensionMetadata, blockIgnores, entityPresets);
    }

    public WorkspaceManager(RepoManager repositories, MinecraftServer server) {
        this(server, repositories);
    }

    public WorkspaceManager(MinecraftServer server, Path repositoryRoot) {
        this(server, new RepoManager(repositoryRoot));
    }

    public WorkspaceManager(
            MinecraftServer server, RepoManager repositories, WorkspaceLayout layout
    ) {
        this(server, repositories, layout, null);
    }

    public WorkspaceManager(
            MinecraftServer server, RepoManager repositories, WorkspaceLayout layout,
            DimensionMetadata dimensionMetadata
    ) {
        this(server, repositories, layout, dimensionMetadata, null);
    }

    public WorkspaceManager(
            MinecraftServer server, RepoManager repositories, WorkspaceLayout layout,
            DimensionMetadata dimensionMetadata, BlockIgnoreStore blockIgnores
    ) {
        this(server, repositories, layout, dimensionMetadata, blockIgnores, null);
    }

    /**
     * Task 48: constructs the manager with the per-repository entity capture
     * preset store which capture consults.
     */
    public WorkspaceManager(
            MinecraftServer server, RepoManager repositories, WorkspaceLayout layout,
            DimensionMetadata dimensionMetadata, BlockIgnoreStore blockIgnores,
            EntityPresetStore entityPresets
    ) {
        this.server = Objects.requireNonNull(server, "server");
        this.repositories = Objects.requireNonNull(repositories, "repositories");
        this.layout = Objects.requireNonNull(layout, "layout");
        this.dimensionMetadata = dimensionMetadata;
        this.blockIgnores = blockIgnores;
        this.entityPresets = entityPresets;
        Path stateFile = this.layout.stateFile().orElse(null);
        this.activeRepositoryFile = stateFile == null
                ? null
                : stateFile.resolveSibling(ACTIVE_REPOSITORY_FILE);
        this.activeRepository = loadActiveRepository();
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

    public WorkspaceLayout layout() {
        return layout;
    }

    /**
     * Returns the shared workspace level or throws an explicit error when the
     * data-pack dimension has not been loaded.
     */
    public ServerLevel workspaceLevel() {
        requireServerThread();
        ServerLevel level = server.getLevel(WorkspaceLayout.WORKSPACE_DIMENSION);
        if (level == null) {
            throw new IllegalStateException("Workspace dimension '" + WorkspaceLayout.DIMENSION_ID
                    + "' is not loaded; check data/git4mc/dimension/workspace.json and reload data packs");
        }
        int minY = level.dimensionType().minY();
        int height = level.dimensionType().height();
        if (minY != 0 || height != WorkspaceLayout.REGION_HEIGHT) {
            throw new IllegalStateException("Workspace dimension '" + WorkspaceLayout.DIMENSION_ID
                    + "' must have min_y=0 and height=256, but has min_y=" + minY
                    + " and height=" + height);
        }
        return level;
    }

    /** Alias for {@link #workspaceLevel()}. */
    public ServerLevel getWorkspaceLevel() {
        return workspaceLevel();
    }

    /**
     * Task 28: resolves one dimension-pool level ({@code
     * git4mc:workspace_00} … {@code git4mc:workspace_63}) by its metadata
     * identifier, mirroring {@link #workspaceLevel()} for an arbitrary pool
     * dimension.  Pool levels are created eagerly at startup (task 26), so a
     * null lookup means the data-pack dimension is missing or failed to
     * load.
     */
    public ServerLevel poolLevel(Identifier dimensionId) {
        requireServerThread();
        Objects.requireNonNull(dimensionId, "dimensionId");
        ServerLevel level = server.getLevel(ResourceKey.create(Registries.DIMENSION, dimensionId));
        if (level == null) {
            throw new IllegalStateException("Pool dimension '" + dimensionId
                    + "' is not loaded; check data/git4mc/dimension/"
                    + dimensionId.getPath() + ".json and reload data packs");
        }
        return level;
    }

    /**
     * Task 40: whether the repository has any workspace assignment — a
     * legacy layout slot or a dimension-pool metadata entry.  The service
     * status refresh uses this so a pool-only assignment is refreshed like
     * a legacy one; a repository without either assignment has no live
     * workspace to refresh.
     */
    public boolean isAssigned(String repository) {
        String validRepository = RepoManager.validateRepositoryName(repository);
        if (dimensionMetadata != null && dimensionMetadata.isAssigned(validRepository)) {
            return true;
        }
        return layout.isAssigned(validRepository);
    }

    /**
     * Task 40: resolves the single live workspace destination of a
     * repository — the exact {@link ServerLevel} and bounded region which
     * carry its content.
     *
     * <p>A present {@link DimensionMetadata} assignment is authoritative:
     * the repository's pool dimension and bounds are resolved and fully
     * validated (dimension identity, coordinate overflow, dimension Y
     * range, world border), and the legacy shared workspace region of a
     * pool-assigned repository is never read or written.  Only a repository
     * without a pool assignment falls back to the legacy shared-workspace
     * layout, and that fallback requires an explicit legacy slot assignment.
     * A missing pool level, invalid bounds, or an uninitialized repository
     * fails explicitly instead of guessing a destination.  A manager
     * constructed without a metadata store can never observe a pool
     * assignment, so the legacy path is the whole story there.</p>
     */
    private WorkspaceDestination resolveDestination(String repository) {
        String validRepository = RepoManager.validateRepositoryName(repository);
        if (dimensionMetadata != null) {
            Optional<DimensionMetadata.Entry> entry =
                    dimensionMetadata.entryIfPresent(validRepository);
            if (entry.isPresent()) {
                PoolDestination destination = PoolDestination.forEntry(entry.get(), false);
                ServerLevel level = poolLevel(destination.dimensionId());
                validatePoolRegion(level, destination);
                return WorkspaceDestination.pool(level, destination);
            }
        }
        WorkspaceLayout.Region region = existingRegion(validRepository);
        ServerLevel level = workspaceLevel();
        WorkspaceLayout.validateRegion(level, region);
        return WorkspaceDestination.legacy(level, region);
    }

    /**
     * Task 28: selects {@code repository} for {@code player} only and
     * teleports only that player into the repository's pool dimension.
     *
     * <p>Flow: validate the name and open the repository (selection never
     * creates repositories), assign the pool metadata on first use
     * (select-initializes pattern, persisted to the metadata state file),
     * resolve the pool level, initialize the region with the legacy safe
     * semantics (foundation of the configured material — default bedrock —
     * at the bounds origin level, never clearing existing blocks or entities,
     * refusing to lay a foundation over somebody else's build), load the
     * destination chunks so block checks are truthful, and teleport through the proven
     * {@code ServerPlayer.teleportTo} path to the deterministic safe spawn
     * preferred at the region centre.</p>
     *
     * <p>Consistency rule with task 27's sync: the runtime selection is
     * written <em>only after a successful teleport</em>.  A failed call
     * (missing level, failed assignment, unsafe destination, refused
     * initialization, teleport rejection) leaves the selection and the
     * player's location exactly as they were, so the store never claims the
     * player is in a repository they are not standing in.  On success the
     * explicit {@code select} agrees with (and is the final word after) the
     * {@code AFTER_PLAYER_CHANGE_LEVEL} sync, which re-resolves the selection
     * from the destination dimension inside the teleport call.</p>
     *
     * <p>All failures throw explicitly; this method never returns without
     * having teleported the player and selected the repository.</p>
     */
    public void selectAndTeleport(ServerPlayer player, String repository) {
        requireServerThread();
        Objects.requireNonNull(player, "player");
        String validRepository = RepoManager.validateRepositoryName(repository);
        DimensionMetadata metadata = requireDimensionMetadata();
        // Selecting never creates repositories; the legacy select path only
        // opens existing ones.
        repositories.openRepository(validRepository);
        boolean firstUse = metadata.entryIfPresent(validRepository).isEmpty();
        DimensionMetadata.Entry entry = metadata.assign(validRepository);
        PoolDestination destination = PoolDestination.forEntry(entry, firstUse);
        ServerLevel level;
        BlockPos spawn;
        boolean foundationLaid = false;
        try {
            level = poolLevel(destination.dimensionId());
            validatePoolRegion(level, destination);
            foundationLaid = initializePoolRegion(level, destination, entry.material());
            spawn = requireSafeSpawn(level, destination);
        } catch (RuntimeException | Error failure) {
            if (firstUse && !foundationLaid) {
                // Mirror the legacy releaseAssignment rollback: do not leave
                // a refused repository looking assigned on a later select.
                // Once the foundation landed it is never released, because a
                // cleared assignment would make the next first-use attempt
                // refuse the region as "not empty".
                try {
                    metadata.clear(validRepository);
                } catch (RuntimeException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
            }
            throw failure;
        }
        // The selection is deliberately untouched until here: every failure
        // above must leave selection and location consistent.
        boolean teleported = player.teleportTo(level,
                spawn.getX() + 0.5,
                spawn.getY(),
                spawn.getZ() + 0.5,
                Set.of(),
                player.getYRot(),
                player.getXRot(),
                true);
        if (!teleported) {
            throw new IllegalStateException("Could not teleport player "
                    + player.getName().getString() + " to repository '" + validRepository
                    + "' workspace dimension " + destination.dimensionId());
        }
        player.resetFallDistance();
        PlayerSelectionSync.selection().select(player.getUUID(), validRepository);
    }

    /**
     * Task 28: the defined no-selection destination — teleports {@code
     * player} to the overworld/display dimension at the border-adjusted
     * respawn position (the same safe fallback the legacy player relocation
     * uses) and ends with the selection cleared.
     *
     * <p>Consistency rule: arrival in the overworld resolves to no repository
     * in task 27's sync, so the explicit {@code clear} after a successful
     * teleport agrees with the sync outcome; it also covers a degraded sync
     * (a failing metadata lookup fails safe to a cleared selection, and this
     * write is the final word).  A failed teleport leaves the selection
     * untouched: the player has not moved, so their previous selection still
     * describes their location.</p>
     */
    public void teleportToDefaultDestination(ServerPlayer player) {
        requireServerThread();
        Objects.requireNonNull(player, "player");
        ServerLevel overworld = server.overworld();
        BlockPos destination = overworldRespawn();
        boolean teleported = player.teleportTo(overworld,
                destination.getX() + 0.5,
                destination.getY(),
                destination.getZ() + 0.5,
                Set.of(),
                player.getYRot(),
                player.getXRot(),
                true);
        if (!teleported) {
            throw new IllegalStateException("Could not teleport player "
                    + player.getName().getString() + " to the default overworld destination");
        }
        player.resetFallDistance();
        PlayerSelectionSync.selection().clear(player.getUUID());
    }

    /**
     * Task 38 (GitHub issue #10): permanently delete a repository and
     * everything git4mc persists for it.  Deletion is irreversible; the
     * command/GUI callers gate it (operator permission plus an explicit
     * confirmation) and run it on the server thread.
     *
     * <p>The removal is ordered so every failure before the final,
     * inherently partial step leaves the repository intact and the whole
     * operation retryable:</p>
     *
     * <ol>
     *   <li><b>Player safety.</b> No player may be inside any dimension the
     *       repository occupies — its pool dimension and/or the legacy shared
     *       workspace dimension.  Deletion blocks with an explicit
     *       &ldquo;exit first&rdquo; message instead of relocating players who
     *       never asked to move; the region clear below also refuses a region
     *       containing a player.</li>
     *   <li><b>Pool region.</b> A pool-assigned repository's region blocks are
     *       cleared so its pool slot becomes reusable.  Pool dimensions are
     *       bundled, always-loaded vanilla dimensions which cannot be unloaded
     *       while the server runs, so residual region chunks remain on disk;
     *       the logical deletion is authoritative.</li>
     *   <li><b>Logical state.</b> The metadata entry (pool index and display
     *       icon), the block ignore list and entity preset, the server-global active selection,
     *       and stale runtime per-player selections pointing at the deleted
     *       repository are cleared.  Each store persists atomically and rolls
     *       its in-memory state back when the persist fails, and every clear
     *       is idempotent, so a failed clear is retried by the next delete
     *       attempt without manual repair.</li>
     *   <li><b>Git data.</b> The repository directory — Git history, refs,
     *       releases, and the working-tree {@code build.snapshot} — is deleted
     *       last, via {@link RepoManager#deleteRepository(String)}.  A failed
     *       recursive delete is inherently partial: the error propagates and
     *       any residual directory below the repository root must be removed
     *       manually.</li>
     * </ol>
     *
     * <p>A legacy shared-workspace assignment is deliberately <em>not</em>
     * released and its region is deliberately <em>not</em> cleared: the shared
     * dimension serves every legacy repository, this release is intentionally
     * incompatible with old shared-workspace saves, and keeping the slot
     * mapping prevents the residual region from ever being reassigned over an
     * uncleared build.  The residual blocks are inert — no metadata maps them
     * to any repository — and the documented deletion contract for a legacy
     * repository is the git data plus the logical entries only.</p>
     *
     * @throws com.sassobullo.git4mc.repo.RepoException if the repository does
     *         not exist or the directory deletion fails
     * @throws IllegalStateException if a player is inside one of the
     *         repository's dimensions or its pool region cannot be cleared
     */
    public void deleteRepository(String repository) {
        requireServerThread();
        String validRepository = RepoManager.validateRepositoryName(repository);
        // Fail before any mutation when the repository does not exist.
        repositories.openRepository(validRepository);

        Optional<DimensionMetadata.Entry> entry = dimensionMetadata == null
                ? Optional.empty()
                : dimensionMetadata.entryIfPresent(validRepository);
        OptionalInt legacySlot = layout.slotIfAssigned(validRepository);

        // 1. Player safety: nobody may be inside a dimension this repository
        // occupies.  The check covers every online player, so an operator
        // deleting the repository they stand in is blocked exactly like a
        // delete targeting somebody else's occupied dimension.
        if (entry.isPresent()) {
            requireNoPlayersInDimension(validRepository, entry.get().dimensionId());
        }
        if (legacySlot.isPresent()) {
            requireNoPlayersInDimension(validRepository, WorkspaceLayout.DIMENSION_ID);
        }

        // 2. Clear the pool region so the pool slot becomes reusable.  The
        // clear loads the region chunks, refuses a region containing a player
        // (ruled out by the check above), and discards non-player entities.
        if (entry.isPresent()) {
            DimensionMetadata.Entry poolEntry = entry.get();
            ServerLevel level = poolLevel(poolEntry.dimensionId());
            BuildSnapshot.clearRegion(level, poolEntry.bounds().origin(), poolEntry.bounds().size());
        }

        // 3. Logical state.  Every clear is idempotent and rolls its
        // in-memory state back on a persist failure, so a failure here is
        // reported and the next delete attempt retries cleanly.
        if (dimensionMetadata != null) {
            dimensionMetadata.clear(validRepository);
        }
        if (blockIgnores != null) {
            blockIgnores.clear(validRepository);
        }
        if (entityPresets != null) {
            // Task 48: the entity preset is capture policy like the block
            // list; deleting the repository drops it with the rest.
            entityPresets.clear(validRepository);
        }
        if (validRepository.equals(activeRepository)) {
            // The server-global default must never keep pointing at a deleted
            // repository; console commands then require an explicit repository
            // until the next select.
            activateRepository(null);
        }
        // Runtime per-player selections pointing at the deleted repository are
        // stale by definition (the repository no longer exists); clearing them
        // keeps the task 27 invariant that a selection never claims a
        // repository which is gone.
        PlayerRepositorySelection selections = PlayerSelectionSync.selection();
        for (Map.Entry<UUID, String> selection : selections.snapshot().entrySet()) {
            if (validRepository.equals(selection.getValue())) {
                selections.clear(selection.getKey());
            }
        }

        // 4. Git data last: the irreversible step.  See the class contract
        // above — every failure before this point leaves the repository intact
        // and retryable.
        repositories.deleteRepository(validRepository);
    }

    /**
     * Task 38 (GitHub issue #10): the delete player-safety check.  Every
     * online player is compared against the repository's dimension ID; any
     * match aborts the delete with an explicit exit-first message naming the
     * player and the dimension instead of relocating players who never asked
     * to move.
     */
    private void requireNoPlayersInDimension(String repository, Identifier dimensionId) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            ServerLevel level = player.level();
            if (level != null && dimensionId.equals(level.dimension().identifier())) {
                throw new IllegalStateException("Cannot delete repository '" + repository
                        + "': player " + player.getName().getString() + " is inside its dimension "
                        + dimensionId + "; have them exit first (for example with /git4mc overworld)"
                        + " — deletion refuses to remove a dimension that still holds players");
            }
        }
    }

    private DimensionMetadata requireDimensionMetadata() {
        if (dimensionMetadata == null) {
            throw new IllegalStateException("Per-player workspace selection requires dimension"
                    + " metadata; construct the WorkspaceManager with a DimensionMetadata store"
                    + " (Git4McService wires the save-backed store)");
        }
        return dimensionMetadata;
    }

    /**
     * Validates a pool destination against its resolved level: the level must
     * be exactly the entry's pool dimension, the bounds must fit the
     * dimension Y range and world border, and the coordinates must not
     * overflow.  Mirrors {@link WorkspaceLayout#validateRegion} for the
     * legacy shared dimension, minus its fixed-dimension check.
     */
    private void validatePoolRegion(ServerLevel level, PoolDestination destination) {
        WorkspaceLayout.Region region = destination.region();
        Identifier actual = level.dimension().identifier();
        if (!destination.dimensionId().equals(actual)) {
            throw new IllegalStateException("Repository '" + destination.repository()
                    + "' workspace dimension mismatch: expected " + destination.dimensionId()
                    + " but resolved " + actual);
        }
        long maxX = (long) region.origin().getX() + region.size().getX() - 1L;
        long maxY = (long) region.origin().getY() + region.size().getY() - 1L;
        long maxZ = (long) region.origin().getZ() + region.size().getZ() - 1L;
        if (maxX > Integer.MAX_VALUE || maxY > Integer.MAX_VALUE || maxZ > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Pool workspace region '"
                    + destination.repository() + "' coordinates overflow");
        }
        int minY = level.dimensionType().minY();
        int maxLevelY = minY + level.dimensionType().height() - 1;
        if (region.origin().getY() < minY || maxY > maxLevelY) {
            throw new IllegalArgumentException("Pool workspace region '"
                    + destination.repository() + "' does not fit in dimension Y range "
                    + minY + ".." + maxLevelY);
        }
        WorkspaceLayout.validateWorldBorder(region, level.getWorldBorder());
    }

    /**
     * Initializes the pool region with the legacy safe semantics: a
     * foundation of the repository's configured material (default bedrock)
     * at the bounds origin level, never clearing existing blocks or entities.
     * A complete foundation is never rewritten (idempotent re-select).  On
     * first use the whole region must be empty — mirroring the legacy refusal
     * to lay a foundation over somebody else's build.  For a pre-existing
     * assignment whose foundation is incomplete (for example an entry
     * created by an icon assignment before any world visit), only air, the
     * configured material, or the legacy default bedrock may occupy the
     * foundation level; anything else is refused rather than overwritten.
     *
     * <p>Task 35: the completeness scan recognises the foundation layer by
     * the material actually placed — the configured material and the legacy
     * bedrock both count — so changing a repository's material keeps
     * re-initialization idempotent and never erases or rewrites the placed
     * layer.  The new material takes effect on the next explicit reset or
     * foundation laying.</p>
     *
     * <p>Task 35 design change (2027-01-01): the reserved {@link
     * DimensionMetadata#NO_PLATFORM_MATERIAL} sentinel lays NOTHING — the
     * flat pool generator leaves the region bottom as air.  First use still
     * requires an empty region (the pool slot must be clean, exactly like
     * the foundation path); an existing assignment is idempotent and its
     * region bottom is ordinary content, never scanned or rewritten.  A
     * repository which switches TO the sentinel keeps its existing layer
     * until an explicit reset, which then clears the region and lays
     * nothing.</p>
     *
     * @param foundationMaterial the repository's configured foundation
     *                            material identifier, {@code null} for the
     *                            default bedrock, or the no-platform sentinel
     * @return whether this call laid the foundation
     */
    private boolean initializePoolRegion(ServerLevel level, PoolDestination destination,
            String foundationMaterial) {
        WorkspaceLayout.Region region = destination.region();
        Block foundationBlock = resolveFoundationBlock(level, foundationMaterial);
        if (foundationBlock == null) {
            // No platform: nothing to lay and nothing to scan.  The
            // first-use empty check is the only guard left; it loads the
            // region chunks itself.
            if (destination.initializeNeeded() && !isRegionEmpty(level, region)) {
                throw new IllegalStateException("Refusing to initialize repository '"
                        + destination.repository() + "' because its pool workspace region is"
                        + " not empty");
            }
            return false;
        }
        // Block checks silently no-op or lie until the region chunks are
        // loaded; the legacy paths load them synchronously for the same
        // reason.  The resident player's own tickets keep the destination
        // chunks loaded after the teleport, exactly like the legacy path.
        BuildSnapshot.loadRegionChunks(level, region.origin(), region.size());
        BlockPos max = region.max();
        int foundationY = region.origin().getY();
        boolean foundationComplete = true;
        boolean foreignBlockAtFoundation = false;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int x = region.origin().getX(); x <= max.getX(); x++) {
            for (int z = region.origin().getZ(); z <= max.getZ(); z++) {
                cursor.set(x, foundationY, z);
                BlockState state = level.getBlockState(cursor);
                if (state.getBlock() == foundationBlock
                        || state.getBlock() == Blocks.BEDROCK) {
                    continue;
                }
                foundationComplete = false;
                if (!state.isAir()) {
                    foreignBlockAtFoundation = true;
                }
            }
        }
        if (foundationComplete) {
            return false;
        }
        if (destination.initializeNeeded()) {
            if (!isRegionEmpty(level, region)) {
                throw new IllegalStateException("Refusing to initialize repository '"
                        + destination.repository() + "' because its pool workspace region is"
                        + " not empty");
            }
        } else if (foreignBlockAtFoundation) {
            throw new IllegalStateException("Refusing to lay the foundation for repository '"
                    + destination.repository() + "' because blocks other than air, bedrock, or"
                    + " the repository's foundation material occupy its foundation level in "
                    + destination.dimensionId());
        }
        layFoundationBlocks(level, region, foundationBlock);
        return true;
    }

    /**
     * Validates the pool region, loads its chunks, and requires a safe
     * spawn.  Task 35 design change (2027-01-01): a no-platform repository
     * has no foundation to stand on — the flat pool region is air by
     * design — so when no safe spawn exists, the preferred centre position
     * ({@link WorkspaceLayout.Region#spawn()}) is the teleport destination
     * instead of an explicit failure; the player can place a block beneath
     * themselves there.  Repositories with a foundation material keep the
     * explicit failure.
     */
    private BlockPos requireSafeSpawn(ServerLevel level, PoolDestination destination) {
        WorkspaceLayout.Region region = destination.region();
        BuildSnapshot.loadRegionChunks(level, region.origin(), region.size());
        Optional<BlockPos> safeSpawn = findSafeSpawnInRegion(level, region);
        if (safeSpawn.isPresent()) {
            return safeSpawn.get();
        }
        if (isNoPlatformRepository(destination.repository())) {
            return region.spawn();
        }
        throw new IllegalStateException("No safe spawn position found in repository '"
                + destination.repository() + "' workspace dimension "
                + destination.dimensionId());
    }

    /**
     * Task 35 design change (2027-01-01): whether the repository's
     * configured foundation material is the reserved no-platform sentinel —
     * the configuration in which no foundation layer exists to stand on.
     */
    private boolean isNoPlatformRepository(String repository) {
        return dimensionMetadata != null
                && dimensionMetadata.entryIfPresent(repository)
                        .map(entry -> DimensionMetadata.isNoPlatform(entry.material()))
                        .orElse(false);
    }

    /**
     * Creates/opens a repository and initializes its region on first assignment.
     * Repeating initialization is idempotent and does not erase an existing build.
     *
     * <p>Task 40 reconciliation: with a dimension metadata store present the
     * pool is the only assignment path for a new repository — initialization
     * assigns the pool metadata and initializes the pool region, and never
     * creates a legacy layout slot, so a new repository can never accumulate
     * a legacy build and a separate pool build.  A repository which already
     * has a legacy assignment and no pool entry keeps the documented
     * legacy-only behavior, and a present pool entry is always
     * authoritative.</p>
     */
    public WorkspaceLayout.Region initializeWorkspace(String repository) {
        requireServerThread();
        String validRepository = RepoManager.validateRepositoryName(repository);
        repositories.createRepository(validRepository);
        return initializeOrAssignRepository(validRepository);
    }

    /**
     * Task 40: the shared assignment resolution behind {@link
     * #initializeWorkspace(String)} and {@link #selectWorkspace(String)} —
     * a present pool entry is authoritative, a repository without any
     * assignment is pool-assigned when a metadata store is present (never
     * both ways), and only a legacy-only repository keeps the legacy path.
     */
    private WorkspaceLayout.Region initializeOrAssignRepository(String repository) {
        if (dimensionMetadata != null) {
            Optional<DimensionMetadata.Entry> entry =
                    dimensionMetadata.entryIfPresent(repository);
            if (entry.isPresent()) {
                return initializePoolRepository(repository, entry.get());
            }
            if (!layout.isAssigned(repository)) {
                return initializePoolRepository(repository, null);
            }
            // A legacy-only repository (legacy assignment, no pool entry)
            // keeps the documented legacy behavior below.
        }
        return initializeAssignedRepository(repository, workspaceLevel());
    }

    /**
     * Task 40: the pool-side initialization shared by {@link
     * #initializeWorkspace(String)} and {@link #selectWorkspace(String)} —
     * the select-initializes pattern without the teleport: assign when
     * needed, resolve and validate the pool destination, initialize the
     * region with the task 28 safe semantics, and activate the repository.
     * A first-use failure with no foundation landed rolls the assignment
     * back, mirroring {@link #selectAndTeleport}.
     *
     * @param existingEntry the present metadata entry, or {@code null} when
     *                      this call creates the repository's assignment
     */
    private WorkspaceLayout.Region initializePoolRepository(
            String repository, DimensionMetadata.Entry existingEntry
    ) {
        DimensionMetadata metadata = requireDimensionMetadata();
        boolean firstUse = existingEntry == null;
        DimensionMetadata.Entry entry = firstUse ? metadata.assign(repository) : existingEntry;
        PoolDestination destination = PoolDestination.forEntry(entry, firstUse);
        boolean foundationLaid = false;
        try {
            ServerLevel level = poolLevel(destination.dimensionId());
            validatePoolRegion(level, destination);
            foundationLaid = initializePoolRegion(level, destination, entry.material());
        } catch (RuntimeException | Error failure) {
            if (firstUse && !foundationLaid) {
                // Mirror the selectAndTeleport rollback: do not leave a
                // refused repository looking assigned on a later attempt.
                try {
                    metadata.clear(repository);
                } catch (RuntimeException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
            }
            throw failure;
        }
        activateRepository(repository);
        return destination.region();
    }

    /** Alias for {@link #initializeWorkspace(String)}. */
    public WorkspaceLayout.Region initializeRepository(String repository) {
        return initializeWorkspace(repository);
    }

    /** Alias for {@link #initializeWorkspace(String)}. */
    public WorkspaceLayout.Region createWorkspace(String repository) {
        return initializeWorkspace(repository);
    }

    /** Alias for {@link #initializeWorkspace(String)}. */
    public WorkspaceLayout.Region initialize(String repository) {
        return initializeWorkspace(repository);
    }

    /**
     * Selects an existing repository, initializing its region if this is the
     * first time its assignment is being used.
     *
     * <p>Task 40: the assignment resolution matches {@link
     * #initializeWorkspace(String)} — a present pool entry is authoritative,
     * a repository without any assignment is pool-assigned when a metadata
     * store is present, and only a legacy-only repository keeps the legacy
     * shared-workspace path.</p>
     */
    public WorkspaceLayout.Region selectWorkspace(String repository) {
        requireServerThread();
        String validRepository = RepoManager.validateRepositoryName(repository);
        repositories.openRepository(validRepository);
        return initializeOrAssignRepository(validRepository);
    }

    /** Alias for {@link #selectWorkspace(String)}. */
    public WorkspaceLayout.Region selectRepository(String repository) {
        return selectWorkspace(repository);
    }

    /** Alias for {@link #selectWorkspace(String)}. */
    public WorkspaceLayout.Region setActiveRepository(String repository) {
        return selectWorkspace(repository);
    }

    private WorkspaceLayout.Region initializeAssignedRepository(
            String repository, ServerLevel level
    ) {
        boolean alreadyAssigned = layout.isAssigned(repository);
        WorkspaceLayout.Region region = layout.regionFor(repository);
        try {
            WorkspaceLayout.validateRegion(level, region);
            if (!alreadyAssigned) {
                // Assigning a repository must never erase somebody else's
                // build.  In particular, do not call clearRegion here: an
                // unassigned slot can already contain terrain or another
                // repository's build.
                if (!isRegionEmpty(level, region)) {
                    throw new IllegalStateException("Refusing to initialize repository '"
                            + repository + "' because its workspace region is not empty");
                }
                layFoundation(level, region);
            }
        } catch (RuntimeException | Error e) {
            if (!alreadyAssigned) {
                // Do not leave a refused repository looking initialized on a
                // later select/capture call.  If persistence of the release
                // fails, retain the original failure and report the release
                // failure as suppressed.
                try {
                    layout.releaseAssignment(repository, region.slot());
                } catch (RuntimeException releaseFailure) {
                    e.addSuppressed(releaseFailure);
                }
            }
            throw e;
        }
        activateRepository(repository);
        return region;
    }

    /** Returns the selected repository, or {@code null} when none is selected. */
    public String activeRepository() {
        return activeRepository;
    }

    /** JavaBean-style alias for {@link #activeRepository()}. */
    public String getActiveRepository() {
        return activeRepository;
    }

    public Optional<String> activeRepositoryOptional() {
        return Optional.ofNullable(activeRepository);
    }

    /** Returns the selected repository or fails with a command-friendly error. */
    public String requireActiveRepository() {
        String repository = activeRepository;
        if (repository == null) {
            throw new IllegalStateException("No git4mc workspace repository is selected");
        }
        return repository;
    }

    public void clearActiveRepository() {
        activateRepository(null);
    }

    /** Selects a repository only after its name has been durably saved. */
    private void activateRepository(String repository) {
        synchronized (activeMutex) {
            persistActiveRepository(repository);
            activeRepository = repository;
        }
    }

    private String loadActiveRepository() {
        if (activeRepositoryFile == null || !Files.exists(activeRepositoryFile)) {
            return null;
        }
        try {
            String value = Files.readString(activeRepositoryFile, StandardCharsets.UTF_8).trim();
            if (value.isEmpty()) {
                return null;
            }
            String repository = RepoManager.validateRepositoryName(value);
            // Task 40: a persisted selection is valid when the repository has
            // any workspace assignment — the console paths now pool-assign
            // new repositories, so a pool-only assignment must survive a
            // restart exactly like a legacy slot.
            if (!isAssigned(repository)) {
                throw new IllegalStateException("repository has no workspace assignment");
            }
            repositories.openRepository(repository);
            return repository;
        } catch (IOException | RuntimeException e) {
            // A stale selection must not prevent the server from starting.
            // The next explicit select operation replaces the bad file.
            Git4Mc.LOGGER.warn("Ignoring invalid active repository state {}: {}",
                    activeRepositoryFile, e.getMessage());
            return null;
        }
    }

    private void persistActiveRepository(String repository) {
        if (activeRepositoryFile == null) {
            return;
        }
        try {
            if (repository == null) {
                Files.deleteIfExists(activeRepositoryFile);
                return;
            }
            Path parent = activeRepositoryFile.getParent();
            if (parent == null) {
                parent = Path.of(".").toAbsolutePath().normalize();
            }
            Files.createDirectories(parent);
            Path temporary = Files.createTempFile(parent, ".active-repository-", ".tmp");
            try {
                Files.writeString(temporary, repository + "\n", StandardCharsets.UTF_8);
                // Atomic-only replacement: a non-atomic fallback could copy
                // over the existing selection and fail partway, losing it.
                // The IOException propagates instead (activateRepository then
                // keeps the previous in-memory selection), and the temporary
                // file is removed below.
                Files.move(temporary, activeRepositoryFile,
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException ignored) {
                    // Best-effort cleanup only.
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Could not save active git4mc repository to "
                    + activeRepositoryFile, e);
        }
    }

    /** Captures a region and writes the bytes to its working-tree build.snapshot. */
    public byte[] captureWorkspace(String repository) {
        requireServerThread();
        String validRepository = requireExistingRepository(repository);
        byte[] data = captureRegion(validRepository);
        repositories.writeSnapshot(validRepository, data);
        return data;
    }

    /** Alias for {@link #captureWorkspace(String)}. */
    public byte[] capture(String repository) {
        return captureWorkspace(repository);
    }

    /** Alias for {@link #captureWorkspace(String)}. */
    public byte[] captureBuild(String repository) {
        return captureWorkspace(repository);
    }

    public byte[] captureActiveWorkspace() {
        return captureWorkspace(requireActiveRepository());
    }

    /** Captures without changing the repository's working-tree snapshot file. */
    public byte[] captureRegion(String repository) {
        requireServerThread();
        String validRepository = requireExistingRepository(repository);
        // Task 40: the capture resolves the repository's single destination —
        // a pool assignment selects its pool dimension and bounds, and only
        // a repository without one falls back to the legacy shared region.
        WorkspaceDestination destination = resolveDestination(validRepository);
        // Task 30 (GitHub issue #1): the repository's ignored blocks join the
        // capture exclusion list, so new snapshots — and therefore commits,
        // releases, and workspace exports — omit them while the live world
        // keeps them.  Older snapshots still contain the ignored blocks and
        // restore normally: the filter applies to captures only.
        // Task 48: the repository's entity capture preset applies the same
        // capture-only policy to the entity records.
        return destination.capture(resolveIgnoredBlocks(destination.level(), validRepository),
                resolveEntityPreset(validRepository));
    }

    /**
     * Task 30 (GitHub issue #1): resolves the repository's ignored block
     * identifiers to registry blocks for the capture exclusion list.  An
     * identifier which no longer resolves (removed or renamed by a data pack
     * or mod change) is skipped with a warning instead of failing the capture:
     * the ignore list is capture policy, and one stale entry must not wedge
     * every commit of the repository.
     */
    private List<Block> resolveIgnoredBlocks(ServerLevel level, String repository) {
        if (blockIgnores == null) {
            return List.of();
        }
        List<String> ignoredIds = blockIgnores.ignoredBlocks(repository);
        if (ignoredIds.isEmpty()) {
            return List.of();
        }
        HolderGetter<Block> blocks = level.registryAccess()
                .lookupOrThrow(Registries.BLOCK);
        List<Block> resolved = new ArrayList<>(ignoredIds.size());
        for (String blockId : ignoredIds) {
            final Identifier identifier;
            try {
                identifier = Identifier.tryParse(blockId);
            } catch (RuntimeException e) {
                Git4Mc.LOGGER.warn("Repository '{}' ignores an unparseable block id '{}'; "
                        + "skipping it during capture", repository, blockId);
                continue;
            }
            Block block = identifier == null ? null : blocks
                    .get(ResourceKey.create(Registries.BLOCK, identifier))
                    .map(holder -> holder.value())
                    .orElse(null);
            if (block == null) {
                Git4Mc.LOGGER.warn("Repository '{}' ignores unresolvable block id '{}'; "
                        + "skipping it during capture", repository, blockId);
                continue;
            }
            resolved.add(block);
        }
        return List.copyOf(resolved);
    }

    /**
     * Task 48: resolves the repository's entity capture preset.  A manager
     * without a preset store (the legacy constructors) captures every
     * non-player entity, mirroring the block ignore store's null contract.
     */
    private EntityPreset resolveEntityPreset(String repository) {
        return entityPresets == null ? EntityPreset.NONE : entityPresets.preset(repository);
    }

    /**
     * Restores compressed vanilla structure bytes and keeps the working-tree
     * build.snapshot consistent with the world.
     *
     * <p>The transaction captures the previous working-snapshot bytes, writes
     * the new snapshot first with atomic replacement, and restores the world
     * second. A failed snapshot write therefore propagates before anything
     * changed, leaving both the world and the previous file untouched. If the
     * world restoration fails, the previous snapshot bytes are written back on
     * a best-effort basis; a rollback failure is attached as a suppressed
     * exception to the original failure, matching {@code CheckoutTransaction}'s
     * reporting style.</p>
     */
    public void restoreWorkspace(String repository, byte[] data) {
        requireServerThread();
        String validRepository = RepoManager.validateRepositoryName(repository);
        Objects.requireNonNull(data, "data");
        // Task 40: resolve the destination before the first snapshot read or
        // write, so a failed resolution (missing pool level, invalid bounds,
        // uninitialized repository) cannot leave its working file behind a
        // half-executed transaction.
        WorkspaceDestination destination = resolveDestination(validRepository);
        // Capture the pre-transaction file bytes before anything can fail, so
        // a failed world restoration can restore the exact previous state. A
        // capture failure aborts before the world or the file is touched.
        byte[] previousSnapshot =
                repositories.snapshotStore().readWorkingSnapshot(validRepository);
        // Write the new snapshot before touching the world: the atomic-only
        // replacement propagates any write failure, so the world is never
        // restored behind an unwritable snapshot file.
        repositories.writeSnapshot(validRepository, data);
        try {
            restoreInto(destination, data);
        } catch (RuntimeException | Error restoreFailure) {
            rollbackSnapshotWrite(validRepository, previousSnapshot, restoreFailure);
            throw restoreFailure;
        }
    }

    /**
     * Writes the pre-transaction snapshot bytes back after a failed world
     * restoration. Rollback is best effort: the original failure is preserved
     * and a rollback failure is reported as a suppressed exception rather than
     * hiding either side.
     */
    private void rollbackSnapshotWrite(
            String repository, byte[] previousSnapshot, Throwable restoreFailure
    ) {
        try {
            repositories.writeSnapshot(repository, previousSnapshot);
        } catch (RuntimeException | Error rollbackFailure) {
            restoreFailure.addSuppressed(rollbackFailure);
        }
    }

    /**
     * Restores blocks and entities without changing the repository's working
     * snapshot file. Checkout uses this to restore the target before updating
     * Git, and can put the old world back if the Git checkout fails.
     */
    public void restoreRegion(String repository, byte[] data) {
        requireServerThread();
        Objects.requireNonNull(data, "data");
        String validRepository = requireExistingRepository(repository);
        // Task 40: the public region restore resolves the repository's single
        // destination itself — a pool assignment restores into its pool
        // dimension and bounds, never into the legacy shared region.
        restoreInto(resolveDestination(validRepository), data);
    }

    /**
     * Task 40: the shared restore core over an already-resolved destination.
     * Task 35: the snapshot is validated at its RECORDED size — it no longer
     * has to match the destination region exactly, so older commits,
     * releases, and exports of any recorded size stay loadable — and the
     * recorded extent is validated against the level like the destination
     * region itself (coordinate overflow, dimension Y range, world border).
     * Intersecting players are relocated over the whole recorded extent and
     * the restore runs through the destination's dimension-agnostic overload
     * split ({@link WorkspaceDestination#restore}), which places the
     * snapshot at its recorded size at the region origin.
     */
    private void restoreInto(WorkspaceDestination destination, byte[] data) {
        ServerLevel level = destination.level();
        WorkspaceLayout.Region region = destination.region();
        // Parse and validate hostile input at its recorded size before
        // moving players or writing blocks. BuildSnapshot.restore repeats
        // this check at the write site.
        Vec3i recordedSize = BuildSnapshot.validateSnapshot(data, level, null);
        // The recorded extent starts at the region origin and may extend
        // beyond the current region within the ceilings; validate it like
        // the destination region — this path owns the level's border
        // resolution — and relocate players over the whole extent, so the
        // clear never meets a player it did not relocate.
        WorkspaceLayout.Region recordedRegion = new WorkspaceLayout.Region(
                region.repository(), region.slot(), region.origin(), recordedSize);
        validateRecordedExtent(level, region.repository(), recordedRegion);
        withPlayersRelocated(level, recordedRegion, () -> destination.restore(data));
    }

    /**
     * Task 35: validates a recorded snapshot extent against the resolved
     * level before the restore moves players or writes blocks: coordinate
     * overflow, dimension Y range, and world border.  Mirrors the extent
     * validation of {@link #validatePoolRegion} and
     * {@link WorkspaceLayout#validateRegion}; {@link BuildSnapshot#restore}
     * repeats the volume, overflow, and Y-range checks at the write site.
     */
    private void validateRecordedExtent(ServerLevel level, String repository,
            WorkspaceLayout.Region recordedRegion) {
        long maxX = (long) recordedRegion.origin().getX() + recordedRegion.size().getX() - 1L;
        long maxY = (long) recordedRegion.origin().getY() + recordedRegion.size().getY() - 1L;
        long maxZ = (long) recordedRegion.origin().getZ() + recordedRegion.size().getZ() - 1L;
        if (maxX > Integer.MAX_VALUE || maxY > Integer.MAX_VALUE || maxZ > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Snapshot extent for repository '"
                    + repository + "' coordinates overflow");
        }
        int minY = level.dimensionType().minY();
        int maxLevelY = minY + level.dimensionType().height() - 1;
        if (recordedRegion.origin().getY() < minY || maxY > maxLevelY) {
            throw new IllegalArgumentException("Snapshot extent for repository '"
                    + repository + "' does not fit in dimension Y range "
                    + minY + ".." + maxLevelY);
        }
        WorkspaceLayout.validateWorldBorder(recordedRegion, level.getWorldBorder());
    }

    /** Alias for {@link #restoreWorkspace(String, byte[])}. */
    public void restore(String repository, byte[] data) {
        restoreWorkspace(repository, data);
    }

    /** Alias for {@link #restoreWorkspace(String, byte[])}. */
    public void restoreSnapshot(String repository, byte[] data) {
        restoreWorkspace(repository, data);
    }

    /** Restores the snapshot stored at a commit, branch, tag, or tree ref. */
    public void restoreFromSnapshot(String repository, String ref) {
        requireServerThread();
        String validRepository = requireExistingRepository(repository);
        byte[] data = repositories.readSnapshot(validRepository, ref);
        restoreWorkspace(validRepository, data);
    }

    public void restoreActiveWorkspace(byte[] data) {
        restoreWorkspace(requireActiveRepository(), data);
    }

    /**
     * Explicitly resets a region and lays the repository's foundation — the
     * configured material (default bedrock) — at its origin level.  Task 35:
     * a reset re-lays the foundation with the CURRENT material, so changing a
     * repository's material and resetting replaces an existing foundation
     * layer; an idempotent re-initialization never does (see
     * {@link #initializePoolRegion}).  Task 35 design change (2027-01-01):
     * the no-platform sentinel lays nothing — a reset then clears the region
     * and leaves the bottom un-laid.
     */
    public WorkspaceLayout.Region resetWorkspace(String repository) {
        requireServerThread();
        String validRepository = requireExistingRepository(repository);
        // Task 40: resetting is a content operation on the repository's
        // single resolved destination — a pool assignment resets its pool
        // region, never the legacy shared region.
        WorkspaceDestination destination = resolveDestination(validRepository);
        resetRegion(destination, resolveFoundationMaterial(validRepository));
        activateRepository(validRepository);
        return destination.region();
    }

    private void resetRegion(WorkspaceDestination destination, String foundationMaterial) {
        ServerLevel level = destination.level();
        WorkspaceLayout.Region region = destination.region();
        Block foundationBlock = resolveFoundationBlock(level, foundationMaterial);
        withPlayersRelocated(level, region, () -> {
            BuildSnapshot.clearRegion(level, region.origin(), region.size());
            // The resolver already validated the destination against its
            // level (legacy region or pool region validation); the shared
            // foundation loop must not repeat the legacy-only dimension
            // check of WorkspaceLayout.validateRegion.
            if (foundationBlock != null) {
                layFoundationBlocks(level, region, foundationBlock);
            }
            // Task 35 design change (2027-01-01): the no-platform sentinel
            // lays nothing — the reset clears the region and leaves the
            // bottom un-laid (the flat generator's air).
        });
    }

    /**
     * Runs a destructive region operation with every intersecting player
     * temporarily moved to the overworld respawn. Players are returned to
     * their original position when it is safe, or to another verified safe
     * position in the region. If no safe destination exists they remain at
     * the overworld spawn rather than being dropped into the void.
     */
    private void withPlayersRelocated(
            ServerLevel level, WorkspaceLayout.Region region, Runnable operation
    ) {
        List<RelocatedPlayer> players = relocatePlayers(level, region);
        if (players.isEmpty()) {
            operation.run();
            return;
        }
        try {
            operation.run();
        } catch (RuntimeException | Error failure) {
            returnPlayers(level, region, players, failure);
            throw failure;
        }
        returnPlayers(level, region, players, null);
    }

    private List<RelocatedPlayer> relocatePlayers(
            ServerLevel level, WorkspaceLayout.Region region
    ) {
        AABB bounds = AABB.encapsulatingFullBlocks(region.origin(), region.max());
        List<Entity> entities = level.getEntities(
                (Entity) null, bounds, entity -> entity instanceof ServerPlayer);
        List<RelocatedPlayer> relocated = new ArrayList<>();
        BlockPos fallback = null;
        try {
            for (Entity entity : List.copyOf(entities)) {
                ServerPlayer player = (ServerPlayer) entity;
                if (player.isRemoved() || !player.isAlive()) {
                    continue;
                }
                if (fallback == null) {
                    fallback = overworldRespawn();
                }
                RelocatedPlayer previous = new RelocatedPlayer(
                        player, player.getX(), player.getY(), player.getZ(),
                        player.getYRot(), player.getXRot());
                relocated.add(previous);
                teleport(player, server.overworld(), fallback.getX() + 0.5,
                        fallback.getY(), fallback.getZ() + 0.5,
                        player.getYRot(), player.getXRot());
            }
            return relocated;
        } catch (RuntimeException | Error failure) {
            // No region write has happened yet, so the original positions are
            // still safe and can be used to undo a partial relocation.
            for (RelocatedPlayer previous : relocated) {
                try {
                    teleport(previous.player(), level, previous.x(), previous.y(), previous.z(),
                            previous.yaw(), previous.pitch());
                } catch (RuntimeException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
            }
            throw failure;
        }
    }

    private void returnPlayers(
            ServerLevel level, WorkspaceLayout.Region region,
            List<RelocatedPlayer> players, Throwable operationFailure
    ) {
        for (RelocatedPlayer previous : players) {
            ServerPlayer player = previous.player();
            if (player.isRemoved() || !player.isAlive()) {
                continue;
            }
            try {
                BlockPos original = new BlockPos(
                        (int) Math.floor(previous.x()),
                        (int) Math.floor(previous.y()),
                        (int) Math.floor(previous.z()));
                boolean originalIsSafe = region.contains(original)
                        ? isSafeSpawn(level, region, original)
                        : isSafePosition(level, original);
                BlockPos destination = originalIsSafe
                        ? original
                        : findSafeSpawn(level, region).orElse(null);
                if (destination == null) {
                    // The player is still at the safe overworld respawn.
                    Git4Mc.LOGGER.warn(
                            "No safe destination remains for player {} after workspace restoration; leaving them at the overworld spawn",
                            player.getName().getString());
                    continue;
                }
                double x = destination.equals(original)
                        ? previous.x() : destination.getX() + 0.5;
                double y = destination.equals(original)
                        ? previous.y() : destination.getY();
                double z = destination.equals(original)
                        ? previous.z() : destination.getZ() + 0.5;
                teleport(player, level, x, y, z, previous.yaw(), previous.pitch());
            } catch (RuntimeException returnFailure) {
                if (operationFailure != null) {
                    operationFailure.addSuppressed(returnFailure);
                } else {
                    Git4Mc.LOGGER.warn("Could not return player {} to a safe workspace position",
                            player.getName().getString(), returnFailure);
                }
            }
        }
    }

    private BlockPos overworldRespawn() {
        ServerLevel overworld = server.overworld();
        LevelData.RespawnData respawn = overworld.getWorldBorderAdjustedRespawnData(
                overworld.getRespawnData());
        if (!Level.OVERWORLD.equals(respawn.dimension())) {
            respawn = overworld.getWorldBorderAdjustedRespawnData(LevelData.RespawnData.DEFAULT);
        }
        return respawn.pos();
    }

    private static void teleport(
            ServerPlayer player, ServerLevel level, double x, double y, double z,
            float yaw, float pitch
    ) {
        boolean moved = player.teleportTo(level, x, y, z, Set.of(), yaw, pitch, true);
        if (!moved) {
            throw new IllegalStateException("Could not teleport player " + player.getName().getString());
        }
        player.resetFallDistance();
    }

    private record RelocatedPlayer(
            ServerPlayer player, double x, double y, double z, float yaw, float pitch
    ) {
    }

    /** Lays a foundation without clearing any existing blocks or entities. */
    private void layFoundation(ServerLevel level, WorkspaceLayout.Region region) {
        WorkspaceLayout.validateRegion(level, region);
        // The legacy shared-workspace path has no metadata entry and always
        // lays the legacy bedrock foundation (task 35).
        layFoundationBlocks(level, region, Blocks.BEDROCK);
    }

    /**
     * The foundation loop shared by the legacy dimension (after
     * {@link WorkspaceLayout#validateRegion}) and the task 28 pool path
     * (after {@link #validatePoolRegion}): a foundation layer of
     * {@code material} at the region origin level which never clears any
     * existing block.  Task 35: the legacy path always passes bedrock; the
     * pool path passes the repository's configured material (default
     * bedrock).
     */
    private void layFoundationBlocks(ServerLevel level, WorkspaceLayout.Region region,
            Block material) {
        int foundationY = region.origin().getY();
        BlockPos max = region.max();
        BlockState foundationState = material.defaultBlockState();
        List<BlockPos> placed = new ArrayList<>();
        try {
            for (int x = region.origin().getX(); x <= max.getX(); x++) {
                for (int z = region.origin().getZ(); z <= max.getZ(); z++) {
                    BlockPos pos = new BlockPos(x, foundationY, z);
                    if (!level.setBlock(pos, foundationState, 3)) {
                        throw new IllegalStateException("Could not lay workspace foundation at " + pos);
                    }
                    placed.add(pos);
                }
            }
        } catch (RuntimeException | Error e) {
            // Only undo writes which this call actually made.  If another
            // writer won a race, its block must not be cleared by rollback.
            for (int i = placed.size() - 1; i >= 0; i--) {
                try {
                    level.setBlock(placed.get(i), Blocks.AIR.defaultBlockState(), 3);
                } catch (RuntimeException rollbackFailure) {
                    e.addSuppressed(rollbackFailure);
                }
            }
            throw e;
        }
    }

    /**
     * Task 35: the repository's configured foundation material identifier, or
     * {@code null} when the repository has no metadata entry or uses the
     * default bedrock.  Only pool-assigned repositories carry a material;
     * the legacy shared-workspace path always lays bedrock.
     */
    private String resolveFoundationMaterial(String repository) {
        if (dimensionMetadata == null) {
            return null;
        }
        return dimensionMetadata.entryIfPresent(repository)
                .map(DimensionMetadata.Entry::material)
                .orElse(null);
    }

    /**
     * Task 35: resolves a foundation material identifier to a registry block.
     * A {@code null} material is the default bedrock and needs no registry
     * access.  The {@link DimensionMetadata#NO_PLATFORM_MATERIAL} sentinel
     * (task 35 design change, 2027-01-01) resolves to {@code null}: the
     * caller lays no foundation at all.  An identifier which no longer
     * resolves (removed or renamed by a data pack or mod change) falls back
     * to bedrock with a warning instead of failing the operation: one stale
     * material must not wedge initialization, reset, or teleport — exactly
     * like the capture ignore list.
     *
     * @return the registry block to lay, {@code null} for the no-platform
     *         sentinel, or the legacy bedrock default
     */
    private Block resolveFoundationBlock(ServerLevel level, String foundationMaterial) {
        if (foundationMaterial == null) {
            return Blocks.BEDROCK;
        }
        if (DimensionMetadata.isNoPlatform(foundationMaterial)) {
            return null;
        }
        final Identifier identifier;
        try {
            identifier = Identifier.tryParse(foundationMaterial);
        } catch (RuntimeException e) {
            Git4Mc.LOGGER.warn("Repository foundation material '{}' is unparseable; "
                    + "falling back to bedrock", foundationMaterial);
            return Blocks.BEDROCK;
        }
        Block block = identifier == null ? null : level.registryAccess()
                .lookupOrThrow(Registries.BLOCK)
                .get(ResourceKey.create(Registries.BLOCK, identifier))
                .map(holder -> holder.value())
                .orElse(null);
        if (block == null) {
            Git4Mc.LOGGER.warn("Repository foundation material '{}' is unresolvable; "
                    + "falling back to bedrock", foundationMaterial);
            return Blocks.BEDROCK;
        }
        return block;
    }

    /**
     * Returns whether a region has no blocks, block entities, or entities.
     *
     * <p>Only exact vanilla air counts as empty.  Cave air, void air, and
     * modded air-like states satisfy {@link BlockState#isAir()} but are real,
     * distinct blocks: treating them as empty would treat them as permission
     * to lay the foundation over existing content, and the foundation
     * rollback would then normalize them to vanilla air.  A freshly generated
     * workspace region is exact vanilla air, so this does not reject
     * initialization of an unused slot.</p>
     */
    private boolean isRegionEmpty(ServerLevel level, WorkspaceLayout.Region region) {
        BuildSnapshot.loadRegionChunks(level, region.origin(), region.size());
        BlockPos max = region.max();
        AABB bounds = AABB.encapsulatingFullBlocks(region.origin(), max);
        if (!level.getEntities((Entity) null, bounds, entity -> true).isEmpty()) {
            return false;
        }
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int x = region.origin().getX(); x <= max.getX(); x++) {
            for (int y = region.origin().getY(); y <= max.getY(); y++) {
                for (int z = region.origin().getZ(); z <= max.getZ(); z++) {
                    cursor.set(x, y, z);
                    if (!BuildSnapshot.isExactVanillaAir(level.getBlockState(cursor))
                            || level.getBlockEntity(cursor) != null) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /** Teleports a player to a safe position in a repository workspace. */
    public boolean teleportToWorkspace(ServerPlayer player, String repository) {
        requireServerThread();
        Objects.requireNonNull(player, "player");
        String validRepository = requireExistingRepository(repository);
        // Task 40: navigation follows the same single destination as the
        // content operations — a pool assignment teleports into the pool
        // region, never the legacy shared region.
        WorkspaceDestination destination = resolveDestination(validRepository);
        // Teleportation is navigation, not repository selection.  Selecting a
        // workspace is an explicit operation so merely visiting a region cannot
        // change which repository subsequent commands operate on.
        ServerLevel level = destination.level();
        WorkspaceLayout.Region region = destination.region();
        BlockPos destinationPos;
        if (destination.poolAssigned()) {
            // The resolver validated the pool destination; the spawn scan
            // itself is dimension-agnostic but requires loaded chunks.
            BuildSnapshot.loadRegionChunks(level, region.origin(), region.size());
            destinationPos = findSafeSpawnInRegion(level, region).orElse(null);
        } else {
            destinationPos = safeSpawn(level, region);
        }
        if (destinationPos == null) {
            return false;
        }
        boolean teleported = player.teleportTo(
                level,
                destinationPos.getX() + 0.5,
                destinationPos.getY(),
                destinationPos.getZ() + 0.5,
                Set.of(),
                player.getYRot(),
                player.getXRot(),
                true);
        if (teleported) {
            player.resetFallDistance();
        }
        return teleported;
    }

    /** Teleports to the currently selected repository workspace. */
    public boolean teleportToWorkspace(ServerPlayer player) {
        return teleportToWorkspace(player, requireActiveRepository());
    }

    /** Alias for {@link #teleportToWorkspace(ServerPlayer, String)}. */
    public boolean teleportToRepository(ServerPlayer player, String repository) {
        return teleportToWorkspace(player, repository);
    }

    /**
     * Teleports to a region if a safe two-air-block destination can be found.
     * Legacy shared-workspace helper: the region is validated against the
     * legacy dimension.  Pool destinations go through {@link
     * #teleportToWorkspace(ServerPlayer, String)}, which resolves the
     * repository's actual destination dimension.
     */
    public boolean teleportToRegion(ServerPlayer player, WorkspaceLayout.Region region) {
        requireServerThread();
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(region, "region");
        ServerLevel level = workspaceLevel();
        WorkspaceLayout.validateRegion(level, region);
        BlockPos destination = safeSpawn(level, region);
        if (destination == null) {
            return false;
        }
        boolean teleported = player.teleportTo(
                level,
                destination.getX() + 0.5,
                destination.getY(),
                destination.getZ() + 0.5,
                Set.of(),
                player.getYRot(),
                player.getXRot(),
                true);
        if (teleported) {
            player.resetFallDistance();
        }
        return teleported;
    }

    /**
     * Finds a deterministic safe spawn, preferring the region centre and then
     * scanning upwards.  A destination needs a sturdy block below and air in
     * both the destination and the block above it.
     */
    public Optional<BlockPos> findSafeSpawn(ServerLevel level, WorkspaceLayout.Region region) {
        requireServerThread();
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(region, "region");
        WorkspaceLayout.validateRegion(level, region);
        BuildSnapshot.loadRegionChunks(level, region.origin(), region.size());
        return findSafeSpawnInRegion(level, region);
    }

    /**
     * The centre-preferred safe-spawn scan shared by the legacy dimension
     * (after {@link WorkspaceLayout#validateRegion} and chunk loading) and
     * the task 28 pool path (after {@link #validatePoolRegion} and chunk
     * loading).  Requires loaded region chunks: block checks on unloaded
     * chunks are not truthful.
     */
    private Optional<BlockPos> findSafeSpawnInRegion(ServerLevel level, WorkspaceLayout.Region region) {
        BlockPos preferred = region.spawn();
        if (isSafeSpawn(level, region, preferred)) {
            return Optional.of(preferred);
        }
        BlockPos max = region.max();
        for (int y = region.origin().getY() + 1; y < max.getY(); y++) {
            for (int x = region.origin().getX(); x <= max.getX(); x++) {
                for (int z = region.origin().getZ(); z <= max.getZ(); z++) {
                    BlockPos candidate = new BlockPos(x, y, z);
                    if (isSafeSpawn(level, region, candidate)) {
                        return Optional.of(candidate);
                    }
                }
            }
        }
        return Optional.empty();
    }

    /** Returns a safe spawn or {@code null} when the region has no safe place. */
    public BlockPos safeSpawn(ServerLevel level, WorkspaceLayout.Region region) {
        return findSafeSpawn(level, region).orElse(null);
    }

    public boolean isSafeSpawn(ServerLevel level, WorkspaceLayout.Region region, BlockPos pos) {
        requireServerThread();
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(region, "region");
        Objects.requireNonNull(pos, "pos");
        if (!region.contains(pos) || !region.contains(pos.above()) || !region.contains(pos.below())) {
            return false;
        }
        return isSafePosition(level, pos);
    }

    private boolean isSafePosition(ServerLevel level, BlockPos pos) {
        BlockPos below = pos.below();
        return level.getBlockState(below).isFaceSturdy(level, below, Direction.UP)
                && level.getBlockState(pos).isAir()
                && level.getBlockState(pos.above()).isAir();
    }

    /**
     * Places a block directly below a player, restricted to the selected
     * repository's bounded workspace region.
     */
    public BlockPos placeBlockBeneath(ServerPlayer player, Block block) {
        Objects.requireNonNull(block, "block");
        return placeBlockBeneath(player, requireActiveRepository(), block.defaultBlockState());
    }

    public BlockPos placeBlockBeneath(ServerPlayer player, BlockState state) {
        Objects.requireNonNull(state, "state");
        return placeBlockBeneath(player, requireActiveRepository(), state);
    }

    public BlockPos placeBlockBeneath(ServerPlayer player, String repository, Block block) {
        Objects.requireNonNull(block, "block");
        return placeBlockBeneath(player, repository, block.defaultBlockState());
    }

    public BlockPos placeBlockBeneath(
            ServerPlayer player, String repository, BlockState state
    ) {
        requireServerThread();
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(state, "state");
        String validRepository = requireExistingRepository(repository);
        // Task 40: block placement is a content operation on the repository's
        // single resolved destination — a pool assignment places in its pool
        // dimension and bounds, never in the legacy shared region.
        WorkspaceDestination destination = resolveDestination(validRepository);
        ServerLevel playerLevel = player.level();
        if (playerLevel.dimension() != destination.level().dimension()) {
            throw new IllegalStateException("Player must be in workspace dimension "
                    + destination.level().dimension().identifier()
                    + " to place a workspace block");
        }
        WorkspaceLayout.Region region = destination.region();
        BlockPos playerPos = player.blockPosition();
        if (!region.contains(playerPos)) {
            throw new IllegalStateException("Player is outside repository '" + validRepository
                    + "' workspace region");
        }
        BlockPos target = playerPos.below();
        if (!region.contains(target)) {
            throw new IllegalStateException("Block beneath player is outside the workspace region");
        }
        if (playerLevel.getBlockState(target).equals(state)) {
            return target;
        }
        if (!playerLevel.setBlock(target, state, 3)) {
            throw new IllegalStateException("Could not place block beneath player at " + target);
        }
        return target;
    }

    /** Alias for {@link #placeBlockBeneath(ServerPlayer, Block)}. */
    public BlockPos placeBlockBelow(ServerPlayer player, Block block) {
        return placeBlockBeneath(player, block);
    }

    /** Alias for {@link #placeBlockBeneath(ServerPlayer, BlockState)}. */
    public BlockPos placeBlockBelow(ServerPlayer player, BlockState state) {
        return placeBlockBeneath(player, state);
    }

    /**
     * Whether the player is currently inside the repository's workspace.
     *
     * <p>Task 40: a present pool assignment is authoritative — the check
     * covers the repository's pool dimension and bounds only, and the legacy
     * shared region of a pool-assigned repository is never treated as its
     * workspace.  A repository without a pool entry keeps the legacy
     * dimension/slot check.</p>
     */
    public boolean isInWorkspace(ServerPlayer player, String repository) {
        Objects.requireNonNull(player, "player");
        String validRepository = RepoManager.validateRepositoryName(repository);
        if (dimensionMetadata != null) {
            Optional<DimensionMetadata.Entry> entry =
                    dimensionMetadata.entryIfPresent(validRepository);
            if (entry.isPresent()) {
                Identifier dimensionId = entry.get().dimensionId();
                ServerLevel playerLevel = player.level();
                if (playerLevel == null
                        || !dimensionId.equals(playerLevel.dimension().identifier())) {
                    return false;
                }
                return PoolDestination.forEntry(entry.get(), false).region()
                        .contains(player.blockPosition());
            }
        }
        if (!WorkspaceLayout.WORKSPACE_DIMENSION.equals(player.level().dimension())) {
            return false;
        }
        OptionalInt slot = layout.slotIfAssigned(validRepository);
        return slot.isPresent()
                && layout.regionForSlot(validRepository, slot.getAsInt()).contains(player.blockPosition());
    }

    /**
     * Finds an assigned region without allocating or otherwise changing the
     * layout.  This compatibility overload has no level from which to check a
     * dimension; use {@link #regionAt(Level, BlockPos)} for dimension-aware
     * queries.
     */
    public Optional<WorkspaceLayout.Region> regionAt(BlockPos pos) {
        Objects.requireNonNull(pos, "pos");
        return layout.regions().stream().filter(region -> region.contains(pos)).findFirst();
    }

    /**
     * Finds an assigned region only when {@code level} is a workspace
     * dimension.  Task 40: pool dimensions resolve through the metadata
     * assignment — a position inside a pool repository's bounds returns that
     * repository's pool region; the legacy dimension keeps its slot check;
     * every other dimension (and an unassigned pool dimension) returns empty.
     */
    public Optional<WorkspaceLayout.Region> regionAt(Level level, BlockPos pos) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(pos, "pos");
        Identifier dimensionId = level.dimension().identifier();
        if (WorkspaceLayout.DIMENSION_ID.equals(dimensionId)) {
            return regionAt(pos);
        }
        if (dimensionMetadata != null) {
            Optional<DimensionMetadata.Entry> entry = dimensionMetadata.entries().stream()
                    .filter(candidate -> candidate.dimensionId().equals(dimensionId))
                    .findFirst();
            if (entry.isPresent()) {
                WorkspaceLayout.Region region =
                        PoolDestination.forEntry(entry.get(), false).region();
                return region.contains(pos) ? Optional.of(region) : Optional.empty();
            }
        }
        return Optional.empty();
    }

    public java.util.List<WorkspaceLayout.Region> regions() {
        return layout.regions();
    }

    private String requireExistingRepository(String repository) {
        String validRepository = RepoManager.validateRepositoryName(repository);
        repositories.openRepository(validRepository);
        return validRepository;
    }

    private WorkspaceLayout.Region existingRegion(String repository) {
        String validRepository = RepoManager.validateRepositoryName(repository);
        OptionalInt slot = layout.slotIfAssigned(validRepository);
        if (slot.isEmpty()) {
            throw new IllegalStateException("Repository '" + validRepository
                    + "' has not been initialized; initialize its workspace before using it");
        }
        return layout.regionForSlot(validRepository, slot.getAsInt());
    }

    private void requireServerThread() {
        if (!server.isSameThread()) {
            throw new IllegalStateException("Workspace operations must happen on the server thread");
        }
    }
}
