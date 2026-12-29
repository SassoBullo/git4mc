package com.sassobullo.git4mc.workspace;

import com.sassobullo.git4mc.PlayerSelectionSync;
import com.sassobullo.git4mc.repo.RepoManager;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyFloat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

/**
 * Task 29: the content-operation guard.  Workspace content operations —
 * capture, restore, reset, and block placement — still run against the
 * legacy shared workspace dimension, so a repository with a dimension-pool
 * assignment must refuse them explicitly instead of silently operating on
 * the wrong place (old shared-workspace saves are deliberately unsupported
 * by this release).  These tests lock:
 *
 * <ul>
 *   <li>the exact refusal message for every guarded entry point, including
 *       that a refused {@code restoreWorkspace} leaves the working
 *       {@code build.snapshot} untouched (the guard runs before the first
 *       snapshot read or write);</li>
 *   <li>the guard skipping repositories without a pool assignment and
 *       legacy-only manager constructions (no metadata store);</li>
 *   <li>navigation (task 28 select/teleport) staying unaffected for
 *       pool-assigned repositories.</li>
 * </ul>
 *
 * <p>Mock strategy: the {@code PlayerSelectTeleportTest} pattern — mocked
 * server, {@code stubOnly} in-memory pool level, small pre-assigned bounds.
 * Git-only operations (log, release listing, committed-ref exports, release
 * creation) never reach the manager and stay unaffected by design.</p>
 */
class WorkspaceContentGuardTest {
    private static final UUID ALICE = UUID.nameUUIDFromBytes(
            "guard-alice".getBytes(StandardCharsets.UTF_8));
    /** A free pool index for the pre-assigned test row. */
    private static final int POOL_INDEX = 20;
    /** Small pre-assigned bounds for alpha: (0, 0, 0) with a 16 × 32 × 16 region. */
    private static final String ALPHA_ROW =
            POOL_INDEX + "\talpha\t0\t0\t0\t16\t32\t16\t";

    @TempDir
    Path tempDir;

    private MinecraftServer server;
    private RepoManager repositories;
    private DimensionMetadata metadata;
    private Path metadataFile;
    private WorkspaceManager manager;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach
    void setUp() throws IOException {
        // The selection store is static (task 27): reset around every test.
        clearSelections();
        server = mock(MinecraftServer.class);
        when(server.isSameThread()).thenReturn(true);
        repositories = new RepoManager(tempDir.resolve("repositories"));
        repositories.createRepository("alpha");
        repositories.createRepository("beta");
        metadataFile = tempDir.resolve("state").resolve("dimension-metadata.tsv");
        // Alpha is pool-assigned with small bounds; beta is not, so it keeps
        // the legacy path as the control case.
        Files.createDirectories(metadataFile.getParent());
        Files.writeString(metadataFile,
                "# git4mc dimension metadata v2\n" + ALPHA_ROW + "\n", StandardCharsets.UTF_8);
        metadata = new DimensionMetadata(metadataFile);
        manager = new WorkspaceManager(server, repositories, metadata);
    }

    @AfterEach
    void tearDown() {
        clearSelections();
    }

    // --- acceptance: every guarded entry point refuses pool assignments -------

    @Test
    void captureRefusesPoolAssignedRepositoriesWithTheExactMessage() {
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> manager.captureRegion("alpha"));
        assertEquals(expectedGuardMessage("alpha"), failure.getMessage());
    }

    @Test
    void restoreWorkspaceRefusesBeforeTouchingTheWorkingSnapshot() throws IOException {
        // A committed baseline so the refusal can be proven non-destructive.
        byte[] initial = {1, 2, 3};
        repositories.commitSnapshot("alpha", "initial", initial);
        assertArrayEquals(initial, repositories.snapshotStore().readWorkingSnapshot("alpha"));

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> manager.restoreWorkspace("alpha", new byte[] {9, 9}));
        assertEquals(expectedGuardMessage("alpha"), failure.getMessage());
        // The guard runs before the first snapshot read or write: the
        // working file keeps its exact committed bytes.
        assertArrayEquals(initial, repositories.snapshotStore().readWorkingSnapshot("alpha"));
    }

    @Test
    void restoreRegionResetAndBlockPlacementAlsoRefuse() {
        IllegalStateException restore = assertThrows(IllegalStateException.class,
                () -> manager.restoreRegion("alpha", new byte[] {1}));
        assertEquals(expectedGuardMessage("alpha"), restore.getMessage());

        IllegalStateException reset = assertThrows(IllegalStateException.class,
                () -> manager.resetWorkspace("alpha"));
        assertEquals(expectedGuardMessage("alpha"), reset.getMessage());

        ServerPlayer player = mock(ServerPlayer.class);
        when(player.getUUID()).thenReturn(ALICE);
        IllegalStateException placement = assertThrows(IllegalStateException.class,
                () -> manager.placeBlockBeneath(player, "alpha", Blocks.STONE.defaultBlockState()));
        assertEquals(expectedGuardMessage("alpha"), placement.getMessage());
    }

    // --- acceptance: the guard skips what it must not guard -------------------

    @Test
    void unassignedRepositoriesKeepTheLegacyPath() {
        // Beta has no pool assignment: the guard passes and the legacy path
        // reports its own (different) missing-initialization state.
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> manager.captureRegion("beta"));
        assertTrue(failure.getMessage().contains("has not been initialized"),
                "expected the legacy uninitialized-region error, got: " + failure.getMessage());
        assertFalse(failure.getMessage().contains("pool-assigned"));
    }

    @Test
    void legacyManagersWithoutAMetadataStoreAreNeverGuarded() {
        // A legacy-only construction can never observe a pool assignment, so
        // the legacy content path is the whole story there.
        WorkspaceManager legacy = new WorkspaceManager(server, repositories);
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> legacy.captureRegion("beta"));
        assertTrue(failure.getMessage().contains("has not been initialized"));
        assertFalse(failure.getMessage().contains("pool-assigned"));
    }

    // --- acceptance: navigation stays unaffected --------------------------------

    @Test
    void perPlayerSelectAndTeleportStillWorkForPoolAssignedRepositories() {
        // The guard covers content operations only: task 28's navigation is
        // the supported way into a pool-assigned repository's workspace.
        Map<BlockPos, BlockState> alphaBlocks = new HashMap<>();
        ServerLevel alphaLevel = stubPoolLevel(DimensionMetadata.dimensionId(POOL_INDEX),
                alphaBlocks, new AtomicInteger());
        ServerPlayer alice = mock(ServerPlayer.class);
        when(alice.getUUID()).thenReturn(ALICE);
        when(alice.getYRot()).thenReturn(0f);
        when(alice.getXRot()).thenReturn(0f);
        when(alice.getName()).thenReturn(Component.literal(ALICE.toString()));
        when(alice.teleportTo(any(ServerLevel.class), anyDouble(), anyDouble(), anyDouble(),
                any(), anyFloat(), anyFloat(), anyBoolean())).thenReturn(true);

        manager.selectAndTeleport(alice, "alpha");

        assertEquals(Optional.of("alpha"), PlayerSelectionSync.selection().repositoryFor(ALICE));
        // Bounds origin (0, 0, 0) + size (16, 32, 16): centre spawn (8, 1, 8).
        verify(alice).teleportTo(eq(alphaLevel), eq(8.5), eq(1.0), eq(8.5),
                any(), eq(0f), eq(0f), eq(true));
        // The foundation landed in the pool dimension, not the legacy one.
        assertEquals(Blocks.BEDROCK.defaultBlockState(), alphaBlocks.get(new BlockPos(0, 0, 0)));
    }

    // --- helpers ---------------------------------------------------------------

    /** The exact refusal message the guard produces for one repository. */
    private static String expectedGuardMessage(String repository) {
        return "Repository '" + repository + "' is assigned to pool dimension "
                + DimensionMetadata.dimensionId(POOL_INDEX)
                + "; workspace content operations (capture, restore, reset, and block"
                + " placement) still target the legacy shared workspace dimension and"
                + " refuse to run for pool-assigned repositories";
    }

    /** Emulates the task 27 server-stop reset through the public store API. */
    private static void clearSelections() {
        PlayerRepositorySelection store = PlayerSelectionSync.selection();
        for (UUID player : store.snapshot().keySet()) {
            store.clear(player);
        }
    }

    /**
     * An in-memory pool level for the navigation check (the
     * {@code PlayerSelectTeleportTest} pattern): stub-only, block reads hit
     * the map.
     */
    private ServerLevel stubPoolLevel(Identifier dimensionId, Map<BlockPos, BlockState> blocks,
            AtomicInteger writes) {
        ServerLevel level = mock(ServerLevel.class, withSettings().stubOnly());
        when(level.dimension()).thenReturn(ResourceKey.create(Registries.DIMENSION, dimensionId));
        when(level.getServer()).thenReturn(server);
        when(level.isClientSide()).thenReturn(false);
        DimensionType dimensionType = mock(DimensionType.class, withSettings().stubOnly());
        when(dimensionType.minY()).thenReturn(0);
        when(dimensionType.height()).thenReturn(256);
        when(level.dimensionType()).thenReturn(dimensionType);
        WorldBorder border = mock(WorldBorder.class, withSettings().stubOnly());
        when(border.isWithinBounds(any(AABB.class))).thenReturn(true);
        when(level.getWorldBorder()).thenReturn(border);
        LevelChunk chunk = mock(LevelChunk.class, withSettings().stubOnly());
        ServerChunkCache chunkSource = mock(ServerChunkCache.class, withSettings().stubOnly());
        when(chunkSource.getChunk(anyInt(), anyInt(), anyBoolean())).thenReturn(chunk);
        when(level.getChunkSource()).thenReturn(chunkSource);
        when(level.getBlockState(any(BlockPos.class))).thenAnswer(invocation -> {
            BlockState state = blocks.get(invocation.<BlockPos>getArgument(0).immutable());
            return state != null ? state : Blocks.AIR.defaultBlockState();
        });
        when(level.setBlock(any(BlockPos.class), any(BlockState.class), anyInt()))
                .thenAnswer(invocation -> {
                    writes.incrementAndGet();
                    blocks.put(invocation.<BlockPos>getArgument(0).immutable(),
                            invocation.getArgument(1));
                    return true;
                });
        when(level.setBlock(any(BlockPos.class), any(BlockState.class), anyInt(), anyInt()))
                .thenAnswer(invocation -> {
                    writes.incrementAndGet();
                    blocks.put(invocation.<BlockPos>getArgument(0).immutable(),
                            invocation.getArgument(1));
                    return true;
                });
        when(level.getEntities(nullable(net.minecraft.world.entity.Entity.class),
                any(AABB.class), any()))
                .thenReturn(java.util.List.of());
        when(server.getLevel(ResourceKey.create(Registries.DIMENSION, dimensionId)))
                .thenReturn(level);
        return level;
    }
}