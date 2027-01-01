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
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.storage.LevelData;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

/**
 * Task 28: the per-player select+teleport service API and the defined
 * no-selection destination.  These tests cover the acceptance criteria with
 * mocked servers/levels/players (the {@code BuildSnapshotTest} /
 * {@code PlayerSelectionSyncTest} pattern): player isolation, metadata-bound
 * destinations, first-use assignment and idempotent re-select, the explicit
 * failure cases (missing level, failed assignment, unsafe destination,
 * thread violation, invalid inputs), and the selection-vs-teleport
 * consistency rule — the selection is written only after a successful
 * teleport, so no failure can leave the store claiming a repository the
 * player is not standing in.
 *
 * <p>Mock strategy: pool levels are {@code stubOnly} mocks whose block
 * reads/writes hit an in-memory map.  A plain mock would retain one stack
 * trace per invocation, and the first-use region scan performs millions of
 * block reads — enough to exhaust the test heap (verified empirically).
 * Stub-only mocks do not record invocations, so world writes are tracked
 * with explicit counters instead of {@code verify} on the level mocks.
 * Only the dedicated first-use test pays for the full 64 × 256 × 64
 * empty-region scan; the isolation and consistency cases use small
 * pre-assigned bounds so the suite stays fast.</p>
 */
class PlayerSelectTeleportTest {
    private static final UUID ALICE = UUID.nameUUIDFromBytes(
            "player-alice".getBytes(StandardCharsets.UTF_8));
    private static final UUID BOB = UUID.nameUUIDFromBytes(
            "player-bob".getBytes(StandardCharsets.UTF_8));
    /** A free pool index for entries pre-assigned by the cheap tests. */
    private static final int PRE_ASSIGNED_POOL_INDEX = 20;
    /** Small pre-assigned bounds: (0, 0, 0) with a 16 × 32 × 16 region. */
    private static final String PRE_ASSIGNED_ROW =
            PRE_ASSIGNED_POOL_INDEX + "\talpha\t0\t0\t0\t16\t32\t16\t";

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
    void setUp() {
        // The selection store is static (task 27): reset around every test so
        // cases never observe leaked selections.
        clearSelections();
        server = mock(MinecraftServer.class);
        when(server.isSameThread()).thenReturn(true);
        repositories = new RepoManager(tempDir.resolve("repositories"));
        repositories.createRepository("alpha");
        repositories.createRepository("beta");
        metadataFile = tempDir.resolve("state").resolve("dimension-metadata.tsv");
        metadata = new DimensionMetadata(metadataFile);
        manager = new WorkspaceManager(server, repositories, metadata);
    }

    @AfterEach
    void tearDown() {
        clearSelections();
    }

    // --- helpers ---------------------------------------------------------

    /** Emulates the task 27 server-stop reset through the public store API. */
    private static void clearSelections() {
        PlayerRepositorySelection store = PlayerSelectionSync.selection();
        for (UUID player : store.snapshot().keySet()) {
            store.clear(player);
        }
    }

    /** The deterministic first-use pool dimension for an unassigned store. */
    private static Identifier firstUseDimension(String repository) {
        return DimensionMetadata.dimensionId(DimensionMetadata.hashPoolIndex(repository));
    }

    /**
     * An in-memory pool level faithful enough for the task 28 path: block
     * reads/writes hit a map (writes counted in {@code writes}), chunk
     * loading and the world border satisfy the loading/validation checks,
     * and entity queries are always empty.  Stub-only: never verify this
     * mock; use the counters and the block map instead.
     */
    private ServerLevel newPoolLevel(Identifier dimensionId, Map<BlockPos, BlockState> blocks,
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
        // LevelWriter's three-argument setBlock is an inherited default which
        // the mock intercepts; stub it alongside the four-argument override
        // exactly like BuildSnapshotTest, counting every write.
        when(level.setBlock(any(BlockPos.class), any(BlockState.class), anyInt()))
                .thenAnswer(invocation -> {
                    writes.incrementAndGet();
                    return writeBlock(blocks, invocation);
                });
        when(level.setBlock(any(BlockPos.class), any(BlockState.class), anyInt(), anyInt()))
                .thenAnswer(invocation -> {
                    writes.incrementAndGet();
                    return writeBlock(blocks, invocation);
                });
        when(level.getEntities(nullable(Entity.class), any(AABB.class), any()))
                .thenReturn(List.of());
        return level;
    }

    private static boolean writeBlock(Map<BlockPos, BlockState> blocks,
            org.mockito.invocation.InvocationOnMock invocation) {
        blocks.put(invocation.<BlockPos>getArgument(0).immutable(), invocation.getArgument(1));
        return true;
    }

    /** Stubs {@code server.getLevel} so only this pool dimension resolves. */
    private ServerLevel stubPoolLevel(Identifier dimensionId, Map<BlockPos, BlockState> blocks,
            AtomicInteger writes) {
        ServerLevel level = newPoolLevel(dimensionId, blocks, writes);
        when(server.getLevel(ResourceKey.create(Registries.DIMENSION, dimensionId)))
                .thenReturn(level);
        return level;
    }

    /** Stubs the overworld with a known border-adjusted respawn position. */
    private ServerLevel stubOverworld(BlockPos respawnPos) {
        ServerLevel overworld = mock(ServerLevel.class);
        when(overworld.getRespawnData()).thenReturn(LevelData.RespawnData.DEFAULT);
        when(overworld.getWorldBorderAdjustedRespawnData(any(LevelData.RespawnData.class)))
                .thenReturn(LevelData.RespawnData.of(Level.OVERWORLD, respawnPos, 0f, 0f));
        when(server.overworld()).thenReturn(overworld);
        return overworld;
    }

    private ServerPlayer newPlayer(UUID uuid) {
        ServerPlayer player = mock(ServerPlayer.class);
        when(player.getUUID()).thenReturn(uuid);
        when(player.getYRot()).thenReturn(0f);
        when(player.getXRot()).thenReturn(0f);
        when(player.getName()).thenReturn(Component.literal(uuid.toString()));
        when(player.teleportTo(any(ServerLevel.class), anyDouble(), anyDouble(), anyDouble(),
                any(), anyFloat(), anyFloat(), anyBoolean())).thenReturn(true);
        return player;
    }

    /** Writes a v2 metadata state row (pool index, repository, origin, size, icon). */
    private void writeMetadataRow(String row) throws IOException {
        Files.createDirectories(metadataFile.getParent());
        Files.writeString(metadataFile,
                "# git4mc dimension metadata v2\n" + row + "\n", StandardCharsets.UTF_8);
    }

    /**
     * Writes a v3 metadata state row (pool index, repository, origin, size,
     * icon, material) — task 35's shape, carrying the foundation material
     * (e.g. the no-platform sentinel).
     */
    private void writeMetadataRowV3(String row) throws IOException {
        Files.createDirectories(metadataFile.getParent());
        Files.writeString(metadataFile,
                "# git4mc dimension metadata v3\n" + row + "\n", StandardCharsets.UTF_8);
    }

    private static void verifyNeverTeleported(ServerPlayer player) {
        verify(player, never()).teleportTo(any(ServerLevel.class), anyDouble(), anyDouble(),
                anyDouble(), any(), anyFloat(), anyFloat(), anyBoolean());
    }

    // --- acceptance: per-player isolation ---------------------------------

    @Test
    void selectingForOnePlayerTeleportsOnlyThatPlayer() throws IOException {
        // Alpha is pre-assigned with small bounds so this isolation check
        // does not pay for the full first-use region scan (which has its
        // own dedicated test); the selection path is identical either way.
        writeMetadataRow(PRE_ASSIGNED_ROW);
        Identifier alphaDimension = DimensionMetadata.dimensionId(PRE_ASSIGNED_POOL_INDEX);
        Map<BlockPos, BlockState> alphaBlocks = new HashMap<>();
        ServerLevel alphaLevel = stubPoolLevel(alphaDimension, alphaBlocks, new AtomicInteger());
        ServerPlayer alice = newPlayer(ALICE);
        ServerPlayer bob = newPlayer(BOB);
        // Bob already carries his own selection from an earlier sync.
        PlayerSelectionSync.selection().select(BOB, "beta");

        manager.selectAndTeleport(alice, "alpha");

        // Only alice's selection changed; bob keeps his own.
        assertEquals(Optional.of("alpha"), PlayerSelectionSync.selection().repositoryFor(ALICE));
        assertEquals(Optional.of("beta"), PlayerSelectionSync.selection().repositoryFor(BOB));
        // Alice teleported to alpha's pool dimension at the deterministic
        // centre spawn above the fresh foundation: bounds origin (0, 0, 0)
        // plus size (16, 32, 16) gives the centre (8, 1, 8).
        verify(alice).teleportTo(eq(alphaLevel), eq(8.5), eq(1.0), eq(8.5),
                any(), eq(0f), eq(0f), eq(true));
        // Bob was never touched.
        verifyNeverTeleported(bob);
        // The foundation landed at the bounds origin level without clearing.
        assertEquals(Blocks.BEDROCK.defaultBlockState(), alphaBlocks.get(new BlockPos(0, 0, 0)));
        assertEquals(Blocks.BEDROCK.defaultBlockState(), alphaBlocks.get(new BlockPos(15, 0, 15)));
        // The pre-existing assignment is unchanged.
        DimensionMetadata.Entry entry = metadata.entryIfPresent("alpha").orElseThrow();
        assertEquals(alphaDimension, entry.dimensionId());
        assertEquals(PRE_ASSIGNED_POOL_INDEX, entry.poolIndex());
    }

    @Test
    void destinationDimensionAndSpawnFollowTheMetadataBounds() throws IOException {
        // A pre-existing entry with custom bounds, exactly as a save stores
        // it: the state file row drives dimension, foundation, and spawn.
        writeMetadataRow("12\tgamma\t16\t8\t-32\t32\t64\t32\t");
        repositories.createRepository("gamma");
        Map<BlockPos, BlockState> gammaBlocks = new HashMap<>();
        ServerLevel gammaLevel = stubPoolLevel(DimensionMetadata.dimensionId(12), gammaBlocks,
                new AtomicInteger());
        ServerPlayer alice = newPlayer(ALICE);

        manager.selectAndTeleport(alice, "gamma");

        // origin (16, 8, -32) + size (32, 64, 32): spawn (32, 9, -16).
        verify(alice).teleportTo(eq(gammaLevel), eq(32.5), eq(9.0), eq(-15.5),
                any(), eq(0f), eq(0f), eq(true));
        // Foundation at the bounds origin level (x 16..47, z -32..-1, y 8).
        assertEquals(Blocks.BEDROCK.defaultBlockState(), gammaBlocks.get(new BlockPos(16, 8, -32)));
        assertEquals(Blocks.BEDROCK.defaultBlockState(), gammaBlocks.get(new BlockPos(47, 8, -1)));
        assertEquals(Optional.of("gamma"), PlayerSelectionSync.selection().repositoryFor(ALICE));
        // The stored assignment is unchanged.
        DimensionMetadata.Entry entry = metadata.entryIfPresent("gamma").orElseThrow();
        assertEquals(12, entry.poolIndex());
        assertEquals(new BlockPos(16, 8, -32), entry.bounds().origin());
    }

    // --- acceptance: first use and idempotent re-select --------------------

    @Test
    void firstUseAssignmentPersistsAndReSelectIsIdempotent() throws IOException {
        Identifier alphaDimension = firstUseDimension("alpha");
        Map<BlockPos, BlockState> alphaBlocks = new HashMap<>();
        AtomicInteger alphaWrites = new AtomicInteger();
        ServerLevel alphaLevel = stubPoolLevel(alphaDimension, alphaBlocks, alphaWrites);
        ServerPlayer alice = newPlayer(ALICE);

        manager.selectAndTeleport(alice, "alpha");

        // The first-use assignment initialized and persisted.
        assertTrue(metadata.entryIfPresent("alpha").isPresent());
        assertTrue(Files.readString(metadataFile).contains("alpha"));
        // The whole 64 × 256 × 64 region was scanned and the 64 × 64
        // foundation landed exactly once.  This is the only test paying for
        // the full scan; see the class javadoc.
        assertEquals(64 * 64, alphaBlocks.size());
        assertEquals(64 * 64, alphaWrites.get());
        assertEquals(Optional.of("alpha"), PlayerSelectionSync.selection().repositoryFor(ALICE));

        // Re-select is idempotent: no further world writes, the teleport and
        // the selection repeat, and the foundation is never rewritten.
        manager.selectAndTeleport(alice, "alpha");
        assertEquals(64 * 64, alphaWrites.get());
        verify(alice, times(2)).teleportTo(eq(alphaLevel), eq(32.5), eq(1.0), eq(32.5),
                any(), eq(0f), eq(0f), eq(true));
        assertEquals(Optional.of("alpha"), PlayerSelectionSync.selection().repositoryFor(ALICE));
        assertEquals(64 * 64, alphaBlocks.size());
    }

    // --- acceptance: explicit failure behavior -----------------------------

    @Test
    void missingPoolLevelFailsExplicitlyAndRollsBackFirstUseAssignment() {
        // No level is stubbed for alpha's dimension: the lookup misses.
        Identifier alphaDimension = firstUseDimension("alpha");
        ServerPlayer alice = newPlayer(ALICE);

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> manager.selectAndTeleport(alice, "alpha"));
        assertTrue(failure.getMessage().contains(alphaDimension.toString()));

        // Selection and location untouched; the refused first-use assignment
        // was released so a later attempt starts clean.
        assertEquals(Optional.empty(), PlayerSelectionSync.selection().repositoryFor(ALICE));
        assertTrue(metadata.entryIfPresent("alpha").isEmpty());
        verifyNeverTeleported(alice);
    }

    @Test
    void fullPoolFailsExplicitlyWithoutPartialState() {
        for (int i = 0; i < DimensionMetadata.POOL_SIZE; i++) {
            metadata.assign("filler" + i);
        }
        repositories.createRepository("overflow");
        ServerPlayer alice = newPlayer(ALICE);

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> manager.selectAndTeleport(alice, "overflow"));
        assertTrue(failure.getMessage().contains("pool is full"));
        assertEquals(Optional.empty(), PlayerSelectionSync.selection().repositoryFor(ALICE));
        verifyNeverTeleported(alice);
    }

    @Test
    void failedAssignmentLeavesConsistentState() throws IOException {
        // Corrupt metadata state: the assignment attempt fails explicitly.
        writeMetadataRow("this is not a valid metadata state row");
        ServerPlayer alice = newPlayer(ALICE);

        assertThrows(IllegalStateException.class,
                () -> manager.selectAndTeleport(alice, "alpha"));
        assertEquals(Optional.empty(), PlayerSelectionSync.selection().repositoryFor(ALICE));
        verifyNeverTeleported(alice);
    }

    @Test
    void unsafeDestinationFailsExplicitlyWithoutPartialState() throws IOException {
        // An existing small-bounds entry whose foundation is complete but
        // whose whole volume above it is solid stone: no safe spawn exists.
        writeMetadataRow("5\tgamma\t0\t0\t0\t8\t32\t8\t");
        repositories.createRepository("gamma");
        Map<BlockPos, BlockState> blocks = new HashMap<>();
        BlockState bedrock = Blocks.BEDROCK.defaultBlockState();
        BlockState stone = Blocks.STONE.defaultBlockState();
        for (int x = 0; x < 8; x++) {
            for (int z = 0; z < 8; z++) {
                blocks.put(new BlockPos(x, 0, z), bedrock);
                for (int y = 1; y < 32; y++) {
                    blocks.put(new BlockPos(x, y, z), stone);
                }
            }
        }
        stubPoolLevel(DimensionMetadata.dimensionId(5), blocks, new AtomicInteger());
        ServerPlayer alice = newPlayer(ALICE);

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> manager.selectAndTeleport(alice, "gamma"));
        assertTrue(failure.getMessage().contains("No safe spawn"));
        assertEquals(Optional.empty(), PlayerSelectionSync.selection().repositoryFor(ALICE));
        verifyNeverTeleported(alice);
    }

    @Test
    void noPlatformTeleportsToTheCentreSpawnWithoutAFoundation() throws IOException {
        // Task 35 design change (2027-01-01): a pre-assigned no-platform
        // entry — the flat region stays air (nothing is laid), so no safe
        // spawn exists and the centre spawn is the fallback destination
        // instead of an explicit failure.
        writeMetadataRowV3(PRE_ASSIGNED_POOL_INDEX + "\talpha\t0\t0\t0\t16\t32\t16\t\t"
                + DimensionMetadata.NO_PLATFORM_MATERIAL);
        Map<BlockPos, BlockState> alphaBlocks = new HashMap<>();
        AtomicInteger alphaWrites = new AtomicInteger();
        ServerLevel alphaLevel = stubPoolLevel(
                DimensionMetadata.dimensionId(PRE_ASSIGNED_POOL_INDEX), alphaBlocks, alphaWrites);
        ServerPlayer alice = newPlayer(ALICE);

        manager.selectAndTeleport(alice, "alpha");

        // No foundation is laid: the region stays untouched.
        assertEquals(0, alphaWrites.get(), "no platform must lay nothing");
        assertTrue(alphaBlocks.isEmpty(), "no platform must not write any block");
        // Bounds origin (0, 0, 0) + size (16, 32, 16): the centre spawn
        // (8, 1, 8) is the destination despite the air bottom.
        verify(alice).teleportTo(eq(alphaLevel), eq(8.5), eq(1.0), eq(8.5),
                any(), eq(0f), eq(0f), eq(true));
        assertEquals(Optional.of("alpha"), PlayerSelectionSync.selection().repositoryFor(ALICE));
    }

    @Test
    void noPlatformFallsBackToTheCentreSpawnEvenWhenNoSafeSpawnExists() throws IOException {
        // The decisive contrast with the material path (which fails
        // explicitly): a no-platform repository whose whole region holds no
        // safe spawn at all still teleports to the centre spawn — the
        // player can place a block beneath themselves there.
        writeMetadataRowV3(PRE_ASSIGNED_POOL_INDEX + "\talpha\t0\t0\t0\t16\t32\t16\t\t"
                + DimensionMetadata.NO_PLATFORM_MATERIAL);
        Map<BlockPos, BlockState> alphaBlocks = new HashMap<>();
        BlockState stone = Blocks.STONE.defaultBlockState();
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                for (int y = 0; y < 32; y++) {
                    alphaBlocks.put(new BlockPos(x, y, z), stone);
                }
            }
        }
        ServerLevel alphaLevel = stubPoolLevel(
                DimensionMetadata.dimensionId(PRE_ASSIGNED_POOL_INDEX), alphaBlocks,
                new AtomicInteger());
        ServerPlayer alice = newPlayer(ALICE);

        manager.selectAndTeleport(alice, "alpha");

        verify(alice).teleportTo(eq(alphaLevel), eq(8.5), eq(1.0), eq(8.5),
                any(), eq(0f), eq(0f), eq(true));
        assertEquals(Optional.of("alpha"), PlayerSelectionSync.selection().repositoryFor(ALICE));
    }

    @Test
    void firstUseRefusesToInitializeOverAnExistingBuild() {
        Identifier alphaDimension = firstUseDimension("alpha");
        Map<BlockPos, BlockState> blocks = new HashMap<>();
        // Somebody else's build inside the fresh region.
        blocks.put(new BlockPos(5, 3, 5), Blocks.STONE.defaultBlockState());
        stubPoolLevel(alphaDimension, blocks, new AtomicInteger());
        ServerPlayer alice = newPlayer(ALICE);

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> manager.selectAndTeleport(alice, "alpha"));
        assertTrue(failure.getMessage().contains("not empty"));
        // The build is untouched and the refused assignment was released.
        assertEquals(Blocks.STONE.defaultBlockState(), blocks.get(new BlockPos(5, 3, 5)));
        assertTrue(metadata.entryIfPresent("alpha").isEmpty());
        assertEquals(Optional.empty(), PlayerSelectionSync.selection().repositoryFor(ALICE));
        verifyNeverTeleported(alice);
    }

    @Test
    void preExistingAssignmentRefusesToOverwriteForeignFoundationBlocks() throws IOException {
        // An entry created before any world visit (e.g. by an icon
        // assignment) whose foundation level holds foreign blocks must not
        // be overwritten; the failure is explicit and non-destructive.
        writeMetadataRow("6\tgamma\t0\t0\t0\t16\t16\t16\t");
        repositories.createRepository("gamma");
        Map<BlockPos, BlockState> blocks = new HashMap<>();
        blocks.put(new BlockPos(2, 0, 2), Blocks.DIAMOND_BLOCK.defaultBlockState());
        stubPoolLevel(DimensionMetadata.dimensionId(6), blocks, new AtomicInteger());
        ServerPlayer alice = newPlayer(ALICE);

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> manager.selectAndTeleport(alice, "gamma"));
        // Task 35: the foundation scan recognises the configured material
        // and the legacy bedrock, so the refusal names both.
        assertTrue(failure.getMessage()
                .contains("other than air, bedrock, or the repository's foundation material"),
                failure.getMessage());
        assertEquals(Blocks.DIAMOND_BLOCK.defaultBlockState(), blocks.get(new BlockPos(2, 0, 2)));
        assertEquals(Optional.empty(), PlayerSelectionSync.selection().repositoryFor(ALICE));
        verifyNeverTeleported(alice);
        // Not a first-use failure: the pre-existing assignment stays.
        assertTrue(metadata.entryIfPresent("gamma").isPresent());
    }

    @Test
    void nonServerThreadCallsFailBeforeAnyChange() {
        when(server.isSameThread()).thenReturn(false);
        ServerPlayer alice = newPlayer(ALICE);

        assertThrows(IllegalStateException.class,
                () -> manager.selectAndTeleport(alice, "alpha"));
        assertThrows(IllegalStateException.class,
                () -> manager.teleportToDefaultDestination(alice));
        assertEquals(Optional.empty(), PlayerSelectionSync.selection().repositoryFor(ALICE));
        assertTrue(metadata.entryIfPresent("alpha").isEmpty());
        verifyNeverTeleported(alice);
    }

    @Test
    void invalidInputsFailExplicitlyWithoutPartialState() {
        ServerPlayer alice = newPlayer(ALICE);

        assertThrows(NullPointerException.class,
                () -> manager.selectAndTeleport(null, "alpha"));
        assertThrows(IllegalArgumentException.class,
                () -> manager.selectAndTeleport(alice, null));
        assertThrows(IllegalArgumentException.class,
                () -> manager.selectAndTeleport(alice, ""));
        assertThrows(IllegalArgumentException.class,
                () -> manager.selectAndTeleport(alice, "bad/name"));
        assertThrows(IllegalArgumentException.class,
                () -> manager.selectAndTeleport(alice, "bad name"));
        assertThrows(NullPointerException.class,
                () -> manager.teleportToDefaultDestination(null));
        assertEquals(Optional.empty(), PlayerSelectionSync.selection().repositoryFor(ALICE));
        verifyNeverTeleported(alice);
    }

    @Test
    void managerWithoutAMetadataStoreFailsThePerPlayerApiExplicitly() {
        // The legacy constructors keep working, but the per-player API
        // requires the pool metadata store.
        WorkspaceManager legacy = new WorkspaceManager(server, repositories);
        ServerPlayer alice = newPlayer(ALICE);

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> legacy.selectAndTeleport(alice, "alpha"));
        assertTrue(failure.getMessage().contains("dimension metadata"));
        verifyNeverTeleported(alice);

        // The no-selection destination does not need metadata.
        stubOverworld(new BlockPos(0, 64, 0));
        legacy.teleportToDefaultDestination(alice);
        verify(alice).teleportTo(any(ServerLevel.class), eq(0.5), eq(64.0), eq(0.5),
                any(), eq(0f), eq(0f), eq(true));
    }

    // --- acceptance: the no-selection destination --------------------------

    @Test
    void defaultDestinationTeleportsToOverworldAndClearsSelection() {
        ServerLevel overworld = stubOverworld(new BlockPos(100, 64, -200));
        ServerPlayer alice = newPlayer(ALICE);
        ServerPlayer bob = newPlayer(BOB);
        PlayerSelectionSync.selection().select(ALICE, "alpha");
        PlayerSelectionSync.selection().select(BOB, "beta");

        manager.teleportToDefaultDestination(alice);

        // The border-adjusted respawn position, centred like every legacy
        // relocation teleport.
        verify(alice).teleportTo(eq(overworld), eq(100.5), eq(64.0), eq(-199.5),
                any(), eq(0f), eq(0f), eq(true));
        verify(alice).resetFallDistance();
        // The selection ends cleared — agreeing with task 27's sync, which
        // resolves an overworld arrival to no repository.
        assertEquals(Optional.empty(), PlayerSelectionSync.selection().repositoryFor(ALICE));
        // Only alice was touched.
        assertEquals(Optional.of("beta"), PlayerSelectionSync.selection().repositoryFor(BOB));
        verifyNeverTeleported(bob);
    }

    @Test
    void defaultDestinationWithoutAnySelectionIsStillDefined() {
        ServerLevel overworld = stubOverworld(new BlockPos(8, 70, -8));
        ServerPlayer alice = newPlayer(ALICE);

        manager.teleportToDefaultDestination(alice);

        verify(alice).teleportTo(eq(overworld), eq(8.5), eq(70.0), eq(-7.5),
                any(), eq(0f), eq(0f), eq(true));
        assertEquals(Optional.empty(), PlayerSelectionSync.selection().repositoryFor(ALICE));
    }

    @Test
    void failedDefaultDestinationTeleportLeavesSelectionUntouched() {
        stubOverworld(new BlockPos(0, 64, 0));
        ServerPlayer alice = newPlayer(ALICE);
        when(alice.teleportTo(any(ServerLevel.class), anyDouble(), anyDouble(), anyDouble(),
                any(), anyFloat(), anyFloat(), anyBoolean())).thenReturn(false);
        PlayerSelectionSync.selection().select(ALICE, "alpha");

        assertThrows(IllegalStateException.class,
                () -> manager.teleportToDefaultDestination(alice));
        // The player has not moved, so the previous selection still describes
        // their location and must survive.
        assertEquals(Optional.of("alpha"), PlayerSelectionSync.selection().repositoryFor(ALICE));
        verify(alice, never()).resetFallDistance();
    }

    // --- acceptance: selection-vs-sync consistency rule ---------------------

    @Test
    void selectionIsWrittenOnlyAfterASuccessfulTeleport() throws IOException {
        // Alpha is pre-assigned with small bounds so the failed-teleport
        // paths below do not pay for the full first-use region scan.
        writeMetadataRow(PRE_ASSIGNED_ROW);
        stubPoolLevel(DimensionMetadata.dimensionId(PRE_ASSIGNED_POOL_INDEX),
                new HashMap<>(), new AtomicInteger());
        ServerPlayer alice = newPlayer(ALICE);

        // (a) A rejected teleport never selects: the player stays where they
        // are and the store must not claim the repository.
        when(alice.teleportTo(any(ServerLevel.class), anyDouble(), anyDouble(), anyDouble(),
                any(), anyFloat(), anyFloat(), anyBoolean())).thenReturn(false);
        assertThrows(IllegalStateException.class,
                () -> manager.selectAndTeleport(alice, "alpha"));
        assertEquals(Optional.empty(), PlayerSelectionSync.selection().repositoryFor(ALICE));

        // (b) A previous selection survives a failed re-select: it still
        // describes where the player stands.
        PlayerSelectionSync.selection().select(ALICE, "beta");
        assertThrows(IllegalStateException.class,
                () -> manager.selectAndTeleport(alice, "alpha"));
        assertEquals(Optional.of("beta"), PlayerSelectionSync.selection().repositoryFor(ALICE));

        // (c) After a successful teleport the explicit write is the final
        // word, even if task 27's sync failed safe to a cleared selection
        // inside the teleport call.
        when(alice.teleportTo(any(ServerLevel.class), anyDouble(), anyDouble(), anyDouble(),
                any(), anyFloat(), anyFloat(), anyBoolean())).thenAnswer(invocation -> {
                    PlayerSelectionSync.selection().clear(ALICE);
                    return true;
                });
        manager.selectAndTeleport(alice, "alpha");
        assertEquals(Optional.of("alpha"), PlayerSelectionSync.selection().repositoryFor(ALICE));

        // (d) A sync that resolved the destination dimension mid-teleport
        // agrees with the explicit write.
        when(alice.teleportTo(any(ServerLevel.class), anyDouble(), anyDouble(), anyDouble(),
                any(), anyFloat(), anyFloat(), anyBoolean())).thenAnswer(invocation -> {
                    PlayerSelectionSync.selection().select(ALICE, "alpha");
                    return true;
                });
        manager.selectAndTeleport(alice, "alpha");
        assertEquals(Optional.of("alpha"), PlayerSelectionSync.selection().repositoryFor(ALICE));
    }
}
