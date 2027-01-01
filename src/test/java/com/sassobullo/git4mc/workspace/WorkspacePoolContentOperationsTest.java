package com.sassobullo.git4mc.workspace;

import com.sassobullo.git4mc.PlayerSelectionSync;
import com.sassobullo.git4mc.repo.RepoManager;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.blockscan.BoxBlockMatcher;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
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
import java.util.List;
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
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

/**
 * Task 40: workspace content operations against resolved destinations.
 * This class replaces the task 29 {@code WorkspaceContentGuardTest}: the
 * guard which refused content operations for pool-assigned repositories is
 * retired, and every live content operation now resolves the repository's
 * single destination — a present {@link DimensionMetadata} assignment is
 * authoritative and targets the exact pool dimension and bounds, while only
 * a repository without one falls back to the legacy shared workspace.
 *
 * <p>These tests lock the task 40 acceptance criteria at the manager
 * boundary:</p>
 *
 * <ul>
 *   <li>capture, restore, reset, and block placement scan and write the pool
 *       region only — the legacy shared dimension is never consulted for a
 *       pool-assigned repository (asserted with {@code never()} on the
 *       server's legacy level lookup);</li>
 *   <li>the legacy-only behavior survives for unassigned repositories and
 *       legacy manager constructions, and an explicitly legacy-assigned
 *       repository still uses the shared region;</li>
 *   <li>a missing pool level, invalid bounds, or an uninitialized repository
 *       fails explicitly instead of guessing a destination — including
 *       {@code restoreWorkspace}, which resolves before the first snapshot
 *       read or write;</li>
 *   <li>the dimension-sensitive helpers {@code isInWorkspace} and
 *       {@code regionAt(Level, BlockPos)} follow the pool assignment, and
 *       task 28's select/teleport navigation is unaffected.</li>
 * </ul>
 *
 * <p>Mock strategy: the {@code PlayerSelectTeleportTest} pattern — mocked
 * server, {@code stubOnly} in-memory levels with the
 * {@code BuildSnapshotTest} {@code RestoreTestWorld} scan plumbing
 * (chunk sections plus {@code findBlocksIn}), small pre-assigned bounds, and
 * write counters instead of {@code verify} on the level mocks. Service-level
 * pool flows (status, checkout, release load, live export) are covered by
 * {@code PoolWorkspaceFlowTest}.</p>
 */
class WorkspacePoolContentOperationsTest {
    private static final UUID ALICE = UUID.nameUUIDFromBytes(
            "pool-content-alice".getBytes(StandardCharsets.UTF_8));
    /** A free pool index for the pre-assigned alpha row. */
    private static final int POOL_INDEX = 20;
    /** A second free pool index for the invalid-bounds gamma row. */
    private static final int GAMMA_INDEX = 21;
    /** Small pre-assigned bounds for alpha: (0, 0, 0) with a 16 × 32 × 16 region. */
    private static final String ALPHA_ROW =
            POOL_INDEX + "\talpha\t0\t0\t0\t16\t32\t16\t";
    /** Gamma bounds starting below the dimension floor: origin y = -10. */
    private static final String GAMMA_BELOW_FLOOR_ROW =
            GAMMA_INDEX + "\tgamma\t0\t-10\t0\t16\t32\t16\t";
    private static final String METADATA_HEADER = "# git4mc dimension metadata v2\n";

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
        repositories.createRepository("gamma");
        metadataFile = tempDir.resolve("state").resolve("dimension-metadata.tsv");
        // Alpha is pool-assigned with small bounds; beta and gamma start
        // without a pool entry so the fallback cases stay observable.
        Files.createDirectories(metadataFile.getParent());
        Files.writeString(metadataFile, METADATA_HEADER + ALPHA_ROW, StandardCharsets.UTF_8);
        metadata = new DimensionMetadata(metadataFile);
        manager = new WorkspaceManager(server, repositories, metadata);
    }

    @AfterEach
    void tearDown() {
        clearSelections();
    }

    // --- acceptance: pool-assigned content operations -------------------------

    @Test
    void captureScansThePoolRegionAndNeverTouchesTheLegacyDimension() {
        Map<BlockPos, BlockState> blocks = new HashMap<>();
        AtomicInteger writes = new AtomicInteger();
        stubPoolLevel(POOL_INDEX, blocks, writes);
        blocks.put(new BlockPos(3, 4, 5), Blocks.STONE.defaultBlockState());

        byte[] captured = manager.captureRegion("alpha");

        // The sparse capture records exactly the one non-air block; exact
        // vanilla air is omitted, and capture writes nothing.
        ListTag records = BuildSnapshot.readTag(captured).getList("blocks").orElseThrow();
        assertEquals(1, records.size(), "the pool capture must record exactly the stone");
        StructureTemplate template = BuildSnapshot.decode(captured, BuiltInRegistries.BLOCK);
        assertEquals(new Vec3i(16, 32, 16), template.getSize());
        assertEquals(0, writes.get(), "capture must not write to the region");
        // The pool-assigned repository never consults the legacy shared
        // dimension: the resolver resolved the pool level only.
        verify(server, never()).getLevel(WorkspaceLayout.WORKSPACE_DIMENSION);
    }

    @Test
    void restoreWorkspaceWritesThePoolWorldAndTheWorkingSnapshot() {
        Map<BlockPos, BlockState> blocks = new HashMap<>();
        AtomicInteger writes = new AtomicInteger();
        stubPoolLevel(POOL_INDEX, blocks, writes);
        // A committed baseline so the transaction can be proven against the
        // exact working-file bytes.
        byte[] initial = {1, 2, 3};
        repositories.commitSnapshot("alpha", "initial", initial);
        assertArrayEquals(initial, repositories.snapshotStore().readWorkingSnapshot("alpha"));

        blocks.put(new BlockPos(3, 4, 5), Blocks.STONE.defaultBlockState());
        byte[] build = manager.captureRegion("alpha");
        // Mutate the world, then restore the captured build.
        blocks.put(new BlockPos(3, 4, 5), Blocks.DIRT.defaultBlockState());

        manager.restoreWorkspace("alpha", build);

        assertEquals(Blocks.STONE.defaultBlockState(), blocks.get(new BlockPos(3, 4, 5)),
                "the restore must land in the pool region");
        assertArrayEquals(build, repositories.snapshotStore().readWorkingSnapshot("alpha"),
                "the working snapshot must keep the world consistent");
        verify(server, never()).getLevel(WorkspaceLayout.WORKSPACE_DIMENSION);
    }

    @Test
    void restoreRegionTargetsThePoolDimensionWithoutTouchingTheWorkingSnapshot() {
        Map<BlockPos, BlockState> blocks = new HashMap<>();
        AtomicInteger writes = new AtomicInteger();
        stubPoolLevel(POOL_INDEX, blocks, writes);
        byte[] initial = {1, 2, 3};
        repositories.commitSnapshot("alpha", "initial", initial);

        blocks.put(new BlockPos(3, 4, 5), Blocks.STONE.defaultBlockState());
        byte[] build = manager.captureRegion("alpha");
        blocks.put(new BlockPos(3, 4, 5), Blocks.DIRT.defaultBlockState());

        manager.restoreRegion("alpha", build);

        assertEquals(Blocks.STONE.defaultBlockState(), blocks.get(new BlockPos(3, 4, 5)),
                "the region restore must land in the pool region");
        assertArrayEquals(initial, repositories.snapshotStore().readWorkingSnapshot("alpha"),
                "restoreRegion must not change the working snapshot file");
        verify(server, never()).getLevel(WorkspaceLayout.WORKSPACE_DIMENSION);
    }

    @Test
    void resetWorkspaceClearsThePoolRegionAndRelaysTheFoundation() {
        Map<BlockPos, BlockState> blocks = new HashMap<>();
        AtomicInteger writes = new AtomicInteger();
        stubPoolLevel(POOL_INDEX, blocks, writes);
        blocks.put(new BlockPos(3, 4, 5), Blocks.STONE.defaultBlockState());

        WorkspaceLayout.Region region = manager.resetWorkspace("alpha");

        assertEquals(new BlockPos(0, 0, 0), region.origin(), "the reset targets the pool bounds");
        assertEquals(Blocks.AIR.defaultBlockState(), blocks.get(new BlockPos(3, 4, 5)),
                "the reset must clear the pool region build");
        assertEquals(Blocks.BEDROCK.defaultBlockState(), blocks.get(new BlockPos(5, 0, 5)),
                "the reset must relay the bedrock foundation at the origin level");
        assertEquals("alpha", manager.activeRepository(),
                "a successful reset activates the repository");
        verify(server, never()).getLevel(WorkspaceLayout.WORKSPACE_DIMENSION);
    }

    @Test
    void materialChangeKeepsReInitializationIdempotentAndResetRelaysTheCurrentMaterial() {
        Map<BlockPos, BlockState> blocks = new HashMap<>();
        AtomicInteger writes = new AtomicInteger();
        stubPoolLevel(POOL_INDEX, blocks, writes);

        // The first initialization with the default material lays the legacy
        // bedrock foundation.
        manager.initializeWorkspace("alpha");
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                assertEquals(Blocks.BEDROCK.defaultBlockState(),
                        blocks.get(new BlockPos(x, 0, z)),
                        "the default foundation is bedrock");
            }
        }
        int writesAfterFirstInit = writes.get();

        // Task 35: changing the material does not rewrite the existing
        // foundation — the completeness scan recognises the legacy bedrock
        // as well as the configured material, so re-initialization stays
        // idempotent and never erases or rewrites the placed layer.
        metadata.setFoundationMaterial("alpha", "minecraft:polished_andesite");
        manager.initializeWorkspace("alpha");
        assertEquals(writesAfterFirstInit, writes.get(),
                "a material change must not rewrite an existing foundation");
        assertEquals(Blocks.BEDROCK.defaultBlockState(), blocks.get(new BlockPos(5, 0, 5)),
                "the legacy bedrock foundation stays until an explicit reset");

        // The new material takes effect on the next explicit reset: the
        // reset clears the region and re-lays the foundation with the
        // CURRENT material.
        blocks.put(new BlockPos(3, 4, 5), Blocks.STONE.defaultBlockState());
        manager.resetWorkspace("alpha");
        assertEquals(Blocks.AIR.defaultBlockState(), blocks.get(new BlockPos(3, 4, 5)),
                "the reset must clear the pool region build");
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                assertEquals(Blocks.POLISHED_ANDESITE.defaultBlockState(),
                        blocks.get(new BlockPos(x, 0, z)),
                        "the reset must re-lay the foundation with the current material");
            }
        }
        assertFalse(blocks.containsValue(Blocks.BEDROCK.defaultBlockState()),
                "the reset replaces the legacy bedrock layer with the current material");

        // Re-initialization after the reset stays idempotent: the scan
        // recognises the configured material as the foundation.
        int writesAfterReset = writes.get();
        manager.initializeWorkspace("alpha");
        assertEquals(writesAfterReset, writes.get(),
                "an idempotent re-initialization must not rewrite the foundation");
    }

    @Test
    void unresolvableFoundationMaterialFallsBackToBedrock() {
        Map<BlockPos, BlockState> blocks = new HashMap<>();
        AtomicInteger writes = new AtomicInteger();
        stubPoolLevel(POOL_INDEX, blocks, writes);

        // Task 35: one stale material must not wedge initialization, reset,
        // or teleport — an identifier which no longer resolves falls back to
        // the default bedrock foundation instead of failing the operation.
        metadata.setFoundationMaterial("alpha", "git4mc:not_a_block");
        manager.initializeWorkspace("alpha");
        assertEquals(Blocks.BEDROCK.defaultBlockState(), blocks.get(new BlockPos(5, 0, 5)),
                "an unresolvable material must fall back to bedrock");

        // The same fallback applies to the explicit reset path.
        manager.resetWorkspace("alpha");
        assertEquals(Blocks.BEDROCK.defaultBlockState(), blocks.get(new BlockPos(5, 0, 5)),
                "the reset must fall back to bedrock for an unresolvable material");
    }

    @Test
    void noPlatformLaysNothingAndKeepsInitializationIdempotent() {
        Map<BlockPos, BlockState> blocks = new HashMap<>();
        AtomicInteger writes = new AtomicInteger();
        stubPoolLevel(POOL_INDEX, blocks, writes);

        // Task 35 design change (2027-01-01): the reserved no-platform
        // sentinel lays NOTHING — the flat pool generator leaves the region
        // bottom as air.
        metadata.setFoundationMaterial("alpha", DimensionMetadata.NO_PLATFORM_MATERIAL);
        manager.initializeWorkspace("alpha");
        assertEquals(0, writes.get(), "no platform must lay nothing");
        assertTrue(blocks.isEmpty(), "no platform must not write any block");

        // Re-initialization stays idempotent: there is still nothing to lay.
        manager.initializeWorkspace("alpha");
        assertEquals(0, writes.get(), "an idempotent re-initialization must not lay anything");
    }

    @Test
    void switchingToNoPlatformKeepsTheExistingFoundationUntilReset() {
        Map<BlockPos, BlockState> blocks = new HashMap<>();
        AtomicInteger writes = new AtomicInteger();
        stubPoolLevel(POOL_INDEX, blocks, writes);

        // The default initialization lays the legacy bedrock foundation.
        manager.initializeWorkspace("alpha");
        assertEquals(Blocks.BEDROCK.defaultBlockState(), blocks.get(new BlockPos(5, 0, 5)));
        int writesAfterInit = writes.get();

        // Switching TO the sentinel never erases or rewrites the existing
        // layer: the change takes effect on the next explicit reset, never
        // by itself.
        metadata.setFoundationMaterial("alpha", DimensionMetadata.NO_PLATFORM_MATERIAL);
        manager.initializeWorkspace("alpha");
        assertEquals(writesAfterInit, writes.get(),
                "the switch must not rewrite an existing foundation");
        assertEquals(Blocks.BEDROCK.defaultBlockState(), blocks.get(new BlockPos(5, 0, 5)),
                "the existing bedrock stays until an explicit reset");

        // The sentinel takes effect on the next explicit reset: the reset
        // clears the region and lays NOTHING.
        blocks.put(new BlockPos(3, 4, 5), Blocks.STONE.defaultBlockState());
        manager.resetWorkspace("alpha");
        assertEquals(Blocks.AIR.defaultBlockState(), blocks.get(new BlockPos(3, 4, 5)),
                "the reset must clear the pool region build");
        assertEquals(Blocks.AIR.defaultBlockState(), blocks.get(new BlockPos(5, 0, 5)),
                "no platform must leave the region bottom un-laid");
        assertFalse(blocks.containsValue(Blocks.BEDROCK.defaultBlockState()),
                "the reset replaces the legacy bedrock layer with nothing");

        // Re-initialization after the reset lays nothing either.
        int writesAfterReset = writes.get();
        manager.initializeWorkspace("alpha");
        assertEquals(writesAfterReset, writes.get(), "no platform must lay nothing on re-init");
    }

    @Test
    void noPlatformTreatsTheRegionBottomAsOrdinaryContent() {
        Map<BlockPos, BlockState> blocks = new HashMap<>();
        AtomicInteger writes = new AtomicInteger();
        stubPoolLevel(POOL_INDEX, blocks, writes);

        // An existing no-platform repository never scans its region bottom:
        // foreign blocks there are ordinary content, not a refusal (the
        // foundation path refuses them, the sentinel path does not).
        metadata.setFoundationMaterial("alpha", DimensionMetadata.NO_PLATFORM_MATERIAL);
        blocks.put(new BlockPos(5, 0, 5), Blocks.DIRT.defaultBlockState());
        blocks.put(new BlockPos(3, 4, 5), Blocks.STONE.defaultBlockState());

        manager.initializeWorkspace("alpha");
        assertEquals(0, writes.get(), "no platform must not scan or rewrite the bottom");
        assertEquals(Blocks.DIRT.defaultBlockState(), blocks.get(new BlockPos(5, 0, 5)),
                "the region bottom is ordinary content under no platform");
    }

    @Test
    void placeBlockBeneathIsRestrictedToThePoolDimensionAndBounds() {
        Map<BlockPos, BlockState> blocks = new HashMap<>();
        AtomicInteger writes = new AtomicInteger();
        ServerLevel poolLevel = stubPoolLevel(POOL_INDEX, blocks, writes);
        ResourceKey<Level> poolDimension = ResourceKey.create(Registries.DIMENSION,
                DimensionMetadata.dimensionId(POOL_INDEX));

        // (a) Inside the pool region: the block lands beneath the player.
        // The placement reads and writes through the player's own level, so
        // the player must stand in the stubbed pool level instance (on a real
        // server the dimension identity check below guarantees it is exactly
        // the resolved destination level).
        ServerPlayer inside = playerInLevel(poolLevel, new BlockPos(5, 5, 5));
        BlockPos placed = manager.placeBlockBeneath(inside, "alpha",
                Blocks.STONE.defaultBlockState());
        assertEquals(new BlockPos(5, 4, 5), placed);
        assertEquals(Blocks.STONE.defaultBlockState(), blocks.get(new BlockPos(5, 4, 5)));
        int writesAfterFirst = writes.get();
        // An identical block beneath the player is a no-op, not a rewrite.
        assertEquals(new BlockPos(5, 4, 5), manager.placeBlockBeneath(inside, "alpha",
                Blocks.STONE.defaultBlockState()));
        assertEquals(writesAfterFirst, writes.get());

        // (b) Another dimension: explicit refusal naming the pool dimension.
        ServerPlayer elsewhere = playerStub(Level.OVERWORLD, new BlockPos(5, 65, 5));
        IllegalStateException wrongDimension = assertThrows(IllegalStateException.class,
                () -> manager.placeBlockBeneath(elsewhere, "alpha",
                        Blocks.DIRT.defaultBlockState()));
        assertTrue(wrongDimension.getMessage().contains(
                        DimensionMetadata.dimensionId(POOL_INDEX).toString()),
                "the refusal must name the pool dimension: " + wrongDimension.getMessage());

        // (c) Outside the region bounds.
        ServerPlayer outside = playerStub(poolDimension, new BlockPos(100, 5, 5));
        IllegalStateException outsideRegion = assertThrows(IllegalStateException.class,
                () -> manager.placeBlockBeneath(outside, "alpha",
                        Blocks.DIRT.defaultBlockState()));
        assertTrue(outsideRegion.getMessage().contains("outside repository 'alpha' workspace region"),
                outsideRegion.getMessage());

        // (d) On the region floor edge: the target beneath leaves the region.
        ServerPlayer edge = playerStub(poolDimension, new BlockPos(5, 0, 5));
        IllegalStateException beneathOutside = assertThrows(IllegalStateException.class,
                () -> manager.placeBlockBeneath(edge, "alpha", Blocks.DIRT.defaultBlockState()));
        assertTrue(beneathOutside.getMessage().contains(
                        "Block beneath player is outside the workspace region"),
                beneathOutside.getMessage());
    }

    // --- acceptance: explicit failures, no silent fallback ---------------------

    @Test
    void missingPoolLevelFailsExplicitlyWithoutLegacyFallback() {
        // Alpha is assigned but its pool dimension is not loaded (no stub).
        byte[] initial = {1, 2, 3};
        repositories.commitSnapshot("alpha", "initial", initial);

        IllegalStateException captureFailure = assertThrows(IllegalStateException.class,
                () -> manager.captureRegion("alpha"));
        assertTrue(captureFailure.getMessage().contains("Pool dimension"),
                captureFailure.getMessage());
        assertTrue(captureFailure.getMessage().contains(
                        DimensionMetadata.dimensionId(POOL_INDEX).toString()),
                captureFailure.getMessage());

        // restoreWorkspace resolves the destination before the first snapshot
        // read or write: the working file keeps its exact committed bytes.
        assertThrows(IllegalStateException.class,
                () -> manager.restoreWorkspace("alpha", new byte[] {9, 9}));
        assertArrayEquals(initial, repositories.snapshotStore().readWorkingSnapshot("alpha"));

        // No silent fallback: the legacy shared dimension was never consulted.
        verify(server, never()).getLevel(WorkspaceLayout.WORKSPACE_DIMENSION);
    }

    @Test
    void invalidPoolBoundsFailExplicitly() throws IOException {
        // Gamma: bounds whose origin sits below the dimension floor. The row
        // parses (the bounds are positive), so the failure must come from the
        // destination validation, not the metadata store.
        Files.writeString(metadataFile,
                METADATA_HEADER + ALPHA_ROW + "\n" + GAMMA_BELOW_FLOOR_ROW, StandardCharsets.UTF_8);
        stubPoolLevel(GAMMA_INDEX, new HashMap<>(), new AtomicInteger());

        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> manager.captureRegion("gamma"));
        assertTrue(failure.getMessage().contains("does not fit in dimension Y range 0..255"),
                failure.getMessage());
    }

    // --- acceptance: the documented legacy-only behavior -----------------------

    @Test
    void unassignedRepositoriesKeepTheLegacyPath() {
        // Beta has no pool assignment and no legacy slot: the content
        // operation reports the legacy uninitialized state, never a pool
        // destination.
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> manager.captureRegion("beta"));
        assertTrue(failure.getMessage().contains("has not been initialized"),
                "expected the legacy uninitialized-region error, got: " + failure.getMessage());
        assertFalse(failure.getMessage().contains("pool"),
                "the legacy error must not mention the pool: " + failure.getMessage());

        // A legacy-only construction (no metadata store) can never observe a
        // pool assignment, so the legacy path is the whole story there.
        WorkspaceManager legacy = new WorkspaceManager(server, repositories);
        IllegalStateException legacyFailure = assertThrows(IllegalStateException.class,
                () -> legacy.captureRegion("beta"));
        assertTrue(legacyFailure.getMessage().contains("has not been initialized"));
    }

    @Test
    void legacyAssignedRepositoryStillUsesTheSharedRegion() {
        Map<BlockPos, BlockState> shared = new HashMap<>();
        AtomicInteger sharedWrites = new AtomicInteger();
        stubLegacyLevel(shared, sharedWrites);
        // An explicit legacy slot assignment (the documented legacy-only
        // state: legacy slot, no pool entry) keeps the shared-region path.
        manager.layout().assign("beta");
        WorkspaceLayout.Region betaRegion = manager.layout().regionFor("beta");
        shared.put(betaRegion.origin().offset(3, 4, 5), Blocks.STONE.defaultBlockState());

        byte[] captured = manager.captureRegion("beta");

        ListTag records = BuildSnapshot.readTag(captured).getList("blocks").orElseThrow();
        assertEquals(1, records.size(), "the legacy capture must see the shared-region stone");
        // Cross-repository isolation: a legacy repository never consults the
        // pool dimension of another repository's assignment.
        verify(server, never()).getLevel(ResourceKey.create(Registries.DIMENSION,
                DimensionMetadata.dimensionId(POOL_INDEX)));
    }

    // --- acceptance: dimension-sensitive helpers -------------------------------

    @Test
    void isInWorkspaceFollowsThePoolAssignment() {
        stubPoolLevel(POOL_INDEX, new HashMap<>(), new AtomicInteger());
        ResourceKey<Level> poolDimension = ResourceKey.create(Registries.DIMENSION,
                DimensionMetadata.dimensionId(POOL_INDEX));

        // Inside the pool dimension and bounds.
        assertTrue(manager.isInWorkspace(
                playerStub(poolDimension, new BlockPos(5, 5, 5)), "alpha"));
        // The same dimension outside the bounds is not the workspace.
        assertFalse(manager.isInWorkspace(
                playerStub(poolDimension, new BlockPos(100, 5, 5)), "alpha"));
        // The legacy shared dimension is never a pool-assigned repository's
        // workspace while the pool entry is authoritative.
        assertFalse(manager.isInWorkspace(playerStub(
                WorkspaceLayout.WORKSPACE_DIMENSION, new BlockPos(5, 5, 5)), "alpha"));
        // Any other dimension, and an unassigned repository, are false.
        assertFalse(manager.isInWorkspace(playerStub(Level.OVERWORLD, BlockPos.ZERO), "alpha"));
        assertFalse(manager.isInWorkspace(
                playerStub(poolDimension, new BlockPos(5, 5, 5)), "beta"));

        // A legacy-assigned repository keeps the legacy dimension/slot check.
        manager.layout().assign("beta");
        WorkspaceLayout.Region betaRegion = manager.layout().regionFor("beta");
        assertTrue(manager.isInWorkspace(playerStub(WorkspaceLayout.WORKSPACE_DIMENSION,
                betaRegion.origin().offset(2, 2, 2)), "beta"));
        assertFalse(manager.isInWorkspace(playerStub(WorkspaceLayout.WORKSPACE_DIMENSION,
                betaRegion.origin().offset(64, 2, 2)), "beta"));
    }

    @Test
    void regionAtResolvesPoolAndLegacyRegionsDimensionAware() {
        ServerLevel pool = stubPoolLevel(POOL_INDEX, new HashMap<>(), new AtomicInteger());

        // A position inside the pool bounds resolves alpha's pool region.
        Optional<WorkspaceLayout.Region> inside = manager.regionAt(pool, new BlockPos(5, 5, 5));
        assertTrue(inside.isPresent());
        assertEquals("alpha", inside.get().repository());
        assertEquals(new BlockPos(0, 0, 0), inside.get().origin());
        // Outside the bounds, and in foreign dimensions, nothing resolves.
        assertTrue(manager.regionAt(pool, new BlockPos(100, 5, 5)).isEmpty());
        ServerLevel overworld = mock(ServerLevel.class, withSettings().stubOnly());
        when(overworld.dimension()).thenReturn(Level.OVERWORLD);
        assertTrue(manager.regionAt(overworld, BlockPos.ZERO).isEmpty());
        // An unassigned pool dimension resolves nothing either.
        ServerLevel unassignedPool = mock(ServerLevel.class, withSettings().stubOnly());
        when(unassignedPool.dimension()).thenReturn(ResourceKey.create(Registries.DIMENSION,
                DimensionMetadata.dimensionId(63)));
        assertTrue(manager.regionAt(unassignedPool, new BlockPos(5, 5, 5)).isEmpty());

        // The legacy dimension keeps its slot check.
        manager.layout().assign("beta");
        WorkspaceLayout.Region betaRegion = manager.layout().regionFor("beta");
        ServerLevel legacy = stubLegacyLevel(new HashMap<>(), new AtomicInteger());
        Optional<WorkspaceLayout.Region> beta = manager.regionAt(
                legacy, betaRegion.origin().offset(1, 1, 1));
        assertTrue(beta.isPresent());
        assertEquals("beta", beta.get().repository());
    }

    // --- acceptance: navigation stays unaffected --------------------------------

    @Test
    void selectAndTeleportStillLaysTheFoundationInThePoolDimension() {
        // Task 28's navigation is the supported way into a pool-assigned
        // repository's workspace and must stay untouched by the rewiring.
        Map<BlockPos, BlockState> alphaBlocks = new HashMap<>();
        ServerLevel alphaLevel = stubPoolLevel(POOL_INDEX, alphaBlocks, new AtomicInteger());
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

    /** Emulates the task 27 server-stop reset through the public store API. */
    private static void clearSelections() {
        PlayerRepositorySelection store = PlayerSelectionSync.selection();
        for (UUID player : store.snapshot().keySet()) {
            store.clear(player);
        }
    }

    private static boolean writeBlock(Map<BlockPos, BlockState> blocks, AtomicInteger writes,
            org.mockito.invocation.InvocationOnMock invocation) {
        blocks.put(invocation.<BlockPos>getArgument(0).immutable(), invocation.getArgument(1));
        writes.incrementAndGet();
        return true;
    }

    private ServerLevel stubPoolLevel(int poolIndex, Map<BlockPos, BlockState> blocks,
            AtomicInteger writes) {
        return stubWorkspaceLevel(ResourceKey.create(Registries.DIMENSION,
                DimensionMetadata.dimensionId(poolIndex)), blocks, writes);
    }

    private ServerLevel stubLegacyLevel(Map<BlockPos, BlockState> blocks, AtomicInteger writes) {
        return stubWorkspaceLevel(WorkspaceLayout.WORKSPACE_DIMENSION, blocks, writes);
    }

    /**
     * An in-memory workspace level (pool or legacy dimension) for the
     * {@code PlayerSelectTeleportTest} pattern: stub-only, block reads hit
     * the map, and the capture scan plumbing matches the
     * {@code BuildSnapshotTest} {@code RestoreTestWorld} — chunk sections
     * plus {@code findBlocksIn} feed the in-memory map to vanilla's block
     * scanner, and {@code registryAccess} backs snapshot parse/serialize.
     */
    private ServerLevel stubWorkspaceLevel(ResourceKey<Level> dimensionKey,
            Map<BlockPos, BlockState> blocks, AtomicInteger writes) {
        ServerLevel level = mock(ServerLevel.class, withSettings().stubOnly());
        when(level.dimension()).thenReturn(dimensionKey);
        when(level.getServer()).thenReturn(server);
        when(level.isClientSide()).thenReturn(false);
        when(level.registryAccess()).thenReturn(
                RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
        DimensionType dimensionType = mock(DimensionType.class, withSettings().stubOnly());
        when(dimensionType.minY()).thenReturn(0);
        when(dimensionType.height()).thenReturn(256);
        when(level.dimensionType()).thenReturn(dimensionType);
        WorldBorder border = mock(WorldBorder.class, withSettings().stubOnly());
        when(border.isWithinBounds(any(AABB.class))).thenReturn(true);
        when(level.getWorldBorder()).thenReturn(border);
        ServerChunkCache chunkSource = mock(ServerChunkCache.class, withSettings().stubOnly());
        // Vanilla's block scanner asks each chunk for section-LOCAL states, so
        // the chunk stub must translate by its own coordinates: a region at a
        // non-origin slot (the legacy layout's 128-stride) would otherwise
        // read the wrong positions.  A fresh stub per getChunk call mirrors
        // the scanner's per-chunk iteration.
        when(chunkSource.getChunk(anyInt(), anyInt(), anyBoolean())).thenAnswer(invocation ->
                stubbedChunk(invocation.getArgument(0), invocation.getArgument(1), blocks));
        when(level.getChunkSource()).thenReturn(chunkSource);
        when(level.getMinSectionY()).thenReturn(0);
        when(level.getMaxSectionY()).thenReturn(15);
        when(level.getChunk(anyInt(), anyInt())).thenAnswer(invocation ->
                stubbedChunk(invocation.getArgument(0), invocation.getArgument(1), blocks));
        when(level.findBlocksIn(any(BlockPos.class), any(BlockPos.class)))
                .thenAnswer(invocation -> new BoxBlockMatcher(
                        level, invocation.getArgument(0), invocation.getArgument(1)));
        when(level.getBlockState(any(BlockPos.class))).thenAnswer(invocation -> {
            BlockState state = blocks.get(invocation.<BlockPos>getArgument(0).immutable());
            return state != null ? state : Blocks.AIR.defaultBlockState();
        });
        when(level.setBlock(any(BlockPos.class), any(BlockState.class), anyInt()))
                .thenAnswer(invocation -> writeBlock(blocks, writes, invocation));
        when(level.setBlock(any(BlockPos.class), any(BlockState.class), anyInt(), anyInt()))
                .thenAnswer(invocation -> writeBlock(blocks, writes, invocation));
        when(level.getEntities(nullable(Entity.class), any(AABB.class), any()))
                .thenReturn(List.of());
        when(server.getLevel(dimensionKey)).thenReturn(level);
        return level;
    }

    /**
     * A chunk stub at the given chunk coordinates whose section reads convert
     * chunk-local coordinates to absolute block positions, matching vanilla's
     * {@code BlockScanUtils} section scan (see the scanner's per-chunk
     * iteration in {@code stubWorkspaceLevel}).
     */
    private static LevelChunk stubbedChunk(int chunkX, int chunkZ,
            Map<BlockPos, BlockState> blocks) {
        LevelChunk chunk = mock(LevelChunk.class, withSettings().stubOnly());
        when(chunk.getMinY()).thenReturn(0);
        // Inherited default interface methods are intercepted on mocks and
        // answer with the type default unless stubbed, so the section-index
        // translation must be stubbed explicitly to match the stubbed
        // dimension (minY 0 makes the translation the identity).
        when(chunk.getSectionIndexFromSectionY(anyInt()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(chunk.getSection(anyInt())).thenAnswer(invocation -> {
            int sectionY = invocation.getArgument(0);
            LevelChunkSection section = mock(LevelChunkSection.class, withSettings().stubOnly());
            when(section.maybeHas(any())).thenReturn(true);
            when(section.getBlockState(anyInt(), anyInt(), anyInt())).thenAnswer(state ->
                    blocks.getOrDefault(new BlockPos(
                            chunkX * 16 + state.<Integer>getArgument(0),
                            sectionY * 16 + state.<Integer>getArgument(1),
                            chunkZ * 16 + state.<Integer>getArgument(2)),
                            Blocks.AIR.defaultBlockState()));
            return section;
        });
        return chunk;
    }

    /** A player mock standing at {@code pos} in the given dimension. */
    private ServerPlayer playerStub(ResourceKey<Level> dimension, BlockPos pos) {
        ServerPlayer player = mock(ServerPlayer.class);
        ServerLevel level = mock(ServerLevel.class, withSettings().stubOnly());
        when(level.dimension()).thenReturn(dimension);
        when(player.level()).thenReturn(level);
        when(player.blockPosition()).thenReturn(pos);
        return player;
    }

    /** A player mock standing at {@code pos} in an existing level instance. */
    private ServerPlayer playerInLevel(ServerLevel level, BlockPos pos) {
        ServerPlayer player = mock(ServerPlayer.class);
        when(player.level()).thenReturn(level);
        when(player.blockPosition()).thenReturn(pos);
        return player;
    }
}