package com.sassobullo.git4mc.workspace;

import com.sassobullo.git4mc.PlayerSelectionSync;
import com.sassobullo.git4mc.repo.RepoException;
import com.sassobullo.git4mc.repo.RepoManager;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.entity.Entity;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

/**
 * Task 38 (GitHub issue #10): the ordered repository deletion in
 * {@link WorkspaceManager#deleteRepository(String)} — the player-safety
 * block, the pool-region clear, the logical-state cleanup (metadata/pool
 * index, ignore list, active repository, stale runtime selections), and the
 * final git-directory removal.
 *
 * <p>Mock strategy follows {@code PlayerSelectTeleportTest}: the server and
 * the levels are {@code stubOnly} mocks (a plain mock retains one stack
 * trace per invocation, and region scans perform up to a million block
 * reads — enough to exhaust the test heap), player lists are plain mocks of
 * {@link PlayerList}, and world writes are tracked with counters instead of
 * {@code verify} on the level mocks.  The legacy cases keep the one shared
 * dimension stub per test; the pool cases use small pre-assigned bounds so
 * the region clear stays cheap.</p>
 */
class WorkspaceManagerDeleteTest {
    private static final UUID OPERATOR = UUID.nameUUIDFromBytes(
            "delete-test-operator".getBytes(StandardCharsets.UTF_8));
    private static final UUID Bystander = UUID.nameUUIDFromBytes(
            "delete-test-bystander".getBytes(StandardCharsets.UTF_8));
    /** Small pre-assigned pool bounds: (0, 0, 0) with a 16 × 32 × 16 region. */
    private static final String SMALL_BOUNDS = "\t0\t0\t0\t16\t32\t16\t";

    @TempDir
    Path tempDir;

    private MinecraftServer server;
    private PlayerList playerList;
    private RepoManager repositories;
    private DimensionMetadata metadata;
    private BlockIgnoreStore blockIgnores;
    private WorkspaceManager manager;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach
    void setUp() {
        clearSelections();
        server = mock(MinecraftServer.class);
        when(server.isSameThread()).thenReturn(true);
        playerList = mock(PlayerList.class);
        when(server.getPlayerList()).thenReturn(playerList);
        // Empty by default: a delete only fails the player check when a test
        // explicitly puts somebody into the repository's dimension.
        when(playerList.getPlayers()).thenReturn(List.of());
        repositories = new RepoManager(tempDir.resolve("repositories"));
        Path stateDirectory = tempDir.resolve("state");
        metadata = new DimensionMetadata(stateDirectory.resolve("dimension-metadata.tsv"));
        blockIgnores = new BlockIgnoreStore(stateDirectory.resolve("block-ignores.tsv"));
        manager = new WorkspaceManager(server, repositories, metadata, blockIgnores);
    }

    @AfterEach
    void tearDown() {
        clearSelections();
    }

    // --- pool-assigned deletion ------------------------------------------------

    @Test
    void deleteRemovesPoolRegionMetadataIgnoreAndGitDirectory() throws Exception {
        int poolIndex = preAssignSmallPoolBounds("demo");
        Map<BlockPos, BlockState> blocks = new HashMap<>();
        // A build inside the pool region: the delete must clear it.
        blocks.put(new BlockPos(3, 4, 5), Blocks.STONE.defaultBlockState());
        Identifier poolDimension = DimensionMetadata.dimensionId(poolIndex);
        stubPoolLevel(poolDimension, blocks, new AtomicInteger());
        repositories.createRepository("demo");
        blockIgnores.add("demo", "minecraft:stone");
        PlayerSelectionSync.selection().select(Bystander, "demo");

        manager.deleteRepository("demo");

        // Git data and the working-tree snapshot are gone.
        assertFalse(Files.exists(repositories.repositoryDirectory("demo")));
        assertEquals(List.of(), repositories.listRepositories());
        // The metadata entry (pool index and icon) is gone, and the pool
        // index is reusable: a reassignment of the same name lands on the
        // same deterministic index because the slot was released.
        assertTrue(metadata.entryIfPresent("demo").isEmpty());
        assertEquals(poolIndex, metadata.assign("demo").poolIndex());
        // The ignore list is gone.
        assertEquals(List.of(), blockIgnores.ignoredBlocks("demo"));
        // The pool region blocks are cleared.
        assertTrue(blocks.get(new BlockPos(3, 4, 5)).is(Blocks.AIR),
                "the pool region build must be cleared by the delete");
        // Stale runtime selections pointing at the deleted repository are cleared.
        assertTrue(PlayerSelectionSync.selection().repositoryFor(Bystander).isEmpty());
    }

    @Test
    void deleteIsBlockedWhileAPlayerIsInsideThePoolDimension() throws Exception {
        int poolIndex = preAssignSmallPoolBounds("demo");
        Map<BlockPos, BlockState> blocks = new HashMap<>();
        blocks.put(new BlockPos(3, 4, 5), Blocks.STONE.defaultBlockState());
        Identifier poolDimension = DimensionMetadata.dimensionId(poolIndex);
        stubPoolLevel(poolDimension, blocks, new AtomicInteger());
        repositories.createRepository("demo");
        // Somebody stands in the repository's dimension: the delete must
        // refuse with an explicit exit-first message and change nothing.
        ServerPlayer inside = playerInDimension(poolDimension);
        when(playerList.getPlayers()).thenReturn(List.of(inside));

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> manager.deleteRepository("demo"));
        assertTrue(failure.getMessage().contains("exit first"),
                "the block must tell the operator to exit first: " + failure.getMessage());
        assertTrue(failure.getMessage().contains(poolDimension.toString()),
                "the block must name the occupied dimension: " + failure.getMessage());
        assertTrue(Files.exists(repositories.repositoryDirectory("demo")),
                "a blocked delete must not remove the git data");
        assertTrue(metadata.isAssigned("demo"),
                "a blocked delete must not release the pool assignment");
        assertEquals(Blocks.STONE.defaultBlockState(), blocks.get(new BlockPos(3, 4, 5)),
                "a blocked delete must not touch the region");
    }

    @Test
    void deleteUnassignedRepositoryRemovesDirectoryAndIgnoresOnly() throws Exception {
        repositories.createRepository("demo");
        blockIgnores.add("demo", "minecraft:dirt");

        manager.deleteRepository("demo");

        assertFalse(Files.exists(repositories.repositoryDirectory("demo")));
        assertEquals(List.of(), blockIgnores.ignoredBlocks("demo"));
        assertTrue(metadata.entryIfPresent("demo").isEmpty());
        // No dimension was ever assigned, so no player check or region clear
        // applies: the player list is never even consulted.
    }

    @Test
    void deleteFailsExplicitlyForAMissingRepository() {
        RepoException failure = assertThrows(RepoException.class,
                () -> manager.deleteRepository("ghost"));
        assertTrue(failure.getMessage().contains("Repository does not exist: ghost"));
    }

    // --- legacy shared-workspace deletion ---------------------------------------

    @Test
    void deleteLegacyRepositoryKeepsTheSharedRegionAndReleasesNothingButTheLogicalState()
            throws Exception {
        // The legacy first-use initialization lays the foundation over the
        // shared dimension; the delete must leave that region untouched.
        Map<BlockPos, BlockState> sharedBlocks = new HashMap<>();
        AtomicInteger sharedWrites = new AtomicInteger();
        stubSharedLevel(sharedBlocks, sharedWrites);
        repositories.createRepository("legacy");
        // Task 40: with a dimension-metadata store present, a fresh select
        // pool-assigns the repository, so the legacy shared-workspace path is
        // only reachable through the documented legacy-only behavior. Exercise
        // it with a metadata-less manager (the legacy constructor contract),
        // sharing the layout and ignore store so the delete assertions below
        // observe the same durable state.
        WorkspaceManager legacyManager = legacyManager();
        legacyManager.selectWorkspace("legacy");
        assertEquals(4096, sharedWrites.get(), "the legacy foundation must be laid first");
        blockIgnores.add("legacy", "minecraft:stone");
        // The bystander selected the repository but stands elsewhere; their
        // runtime selection must be cleared with the delete.
        PlayerSelectionSync.selection().select(Bystander, "legacy");
        int writesAfterInitialization = sharedWrites.get();

        legacyManager.deleteRepository("legacy");

        // Git data and logical entries are gone.
        assertFalse(Files.exists(repositories.repositoryDirectory("legacy")));
        assertEquals(List.of(), blockIgnores.ignoredBlocks("legacy"));
        assertTrue(metadata.entryIfPresent("legacy").isEmpty());
        // The server-global active selection must not keep pointing at the
        // deleted repository.
        assertNull(legacyManager.activeRepository());
        assertTrue(PlayerSelectionSync.selection().repositoryFor(Bystander).isEmpty());
        // The shared dimension was never touched: no writes beyond the
        // foundation, and the foundation blocks still exist.
        assertEquals(writesAfterInitialization, sharedWrites.get(),
                "a legacy delete must not write into the shared dimension");
        // The legacy region origin is derived from the hash slot, so check
        // the foundation at the assigned region, not at the world origin.
        WorkspaceLayout.Region region = legacyManager.layout().regionFor("legacy");
        assertEquals(Blocks.BEDROCK.defaultBlockState(), sharedBlocks.get(region.origin()),
                "the legacy region foundation must be left untouched");
        assertEquals(Blocks.BEDROCK.defaultBlockState(),
                sharedBlocks.get(region.origin().offset(63, 0, 63)),
                "the legacy region foundation must be left untouched");
        // The documented contract: the slot mapping is retained so the
        // residual (inert) region is never reassigned over an uncleared build.
        assertTrue(legacyManager.layout().slotIfAssigned("legacy").isPresent(),
                "the legacy slot mapping is deliberately retained");
    }

    @Test
    void deleteLegacyRepositoryIsBlockedWhileAPlayerIsInsideTheSharedDimension()
            throws Exception {
        stubSharedLevel(new HashMap<>(), new AtomicInteger());
        repositories.createRepository("legacy");
        // Legacy-only behavior as above: a metadata-less manager is the
        // documented route to the shared-workspace path.
        WorkspaceManager legacyManager = legacyManager();
        legacyManager.selectWorkspace("legacy");
        ServerPlayer inside = playerInDimension(WorkspaceLayout.DIMENSION_ID);
        when(playerList.getPlayers()).thenReturn(List.of(inside));

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> legacyManager.deleteRepository("legacy"));
        assertTrue(failure.getMessage().contains("exit first"));
        assertTrue(failure.getMessage().contains(WorkspaceLayout.DIMENSION_ID.toString()));
        assertTrue(Files.exists(repositories.repositoryDirectory("legacy")));
        assertEquals("legacy", legacyManager.activeRepository(),
                "a blocked delete must not change the active repository");
    }

    // --- helpers ---------------------------------------------------------------

    /**
     * Task 40: a metadata-less manager — the documented legacy contract.  It
     * shares the layout and block-ignore store with the test's metadata-backed
     * manager so both observe the same durable state, but without a metadata
     * store a fresh assignment always takes the legacy shared-workspace path
     * (first-use foundation included), which is what the legacy deletion
     * tests exercise.
     */
    private WorkspaceManager legacyManager() {
        return new WorkspaceManager(server, repositories, manager.layout(), null, blockIgnores);
    }

    /**
     * Writes a v2 metadata row pre-assigning {@code repository} to its
     * deterministic pool index with the small 16 × 32 × 16 bounds, so the
     * pool-region clear stays cheap, and returns that index.
     */
    private int preAssignSmallPoolBounds(String repository) throws IOException {
        int poolIndex = DimensionMetadata.hashPoolIndex(repository);
        Path stateFile = metadata.stateFile().orElseThrow();
        Files.createDirectories(stateFile.getParent());
        Files.writeString(stateFile, "# git4mc dimension metadata v2\n"
                + poolIndex + "\t" + repository + SMALL_BOUNDS + "\n", StandardCharsets.UTF_8);
        return poolIndex;
    }

    /** A stub-only pool level with in-memory blocks, like the task 28 tests. */
    private ServerLevel stubPoolLevel(Identifier dimensionId, Map<BlockPos, BlockState> blocks,
            AtomicInteger writes) {
        ServerLevel level = newStubLevel(ResourceKey.create(Registries.DIMENSION, dimensionId),
                blocks, writes);
        when(server.getLevel(ResourceKey.create(Registries.DIMENSION, dimensionId)))
                .thenReturn(level);
        return level;
    }

    /** A stub-only legacy shared-workspace level with in-memory blocks. */
    private ServerLevel stubSharedLevel(Map<BlockPos, BlockState> blocks, AtomicInteger writes) {
        ServerLevel level = newStubLevel(WorkspaceLayout.WORKSPACE_DIMENSION, blocks, writes);
        when(server.getLevel(WorkspaceLayout.WORKSPACE_DIMENSION)).thenReturn(level);
        return level;
    }

    private ServerLevel newStubLevel(ResourceKey<net.minecraft.world.level.Level> dimensionKey,
            Map<BlockPos, BlockState> blocks, AtomicInteger writes) {
        ServerLevel level = mock(ServerLevel.class, withSettings().stubOnly());
        when(level.dimension()).thenReturn(dimensionKey);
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
                .thenAnswer(invocation -> writeBlock(blocks, writes, invocation));
        when(level.setBlock(any(BlockPos.class), any(BlockState.class), anyInt(), anyInt()))
                .thenAnswer(invocation -> writeBlock(blocks, writes, invocation));
        when(level.getEntities(nullable(Entity.class), any(AABB.class), any()))
                .thenReturn(List.of());
        return level;
    }

    private static boolean writeBlock(Map<BlockPos, BlockState> blocks, AtomicInteger writes,
            org.mockito.invocation.InvocationOnMock invocation) {
        blocks.put(invocation.<BlockPos>getArgument(0).immutable(), invocation.getArgument(1));
        writes.incrementAndGet();
        return true;
    }

    /** An online player standing in the given dimension. */
    private ServerPlayer playerInDimension(Identifier dimensionId) {
        ServerPlayer player = mock(ServerPlayer.class);
        when(player.getName()).thenReturn(net.minecraft.network.chat.Component.literal("Steve"));
        ServerLevel level = mock(ServerLevel.class, withSettings().stubOnly());
        when(level.dimension()).thenReturn(
                ResourceKey.create(Registries.DIMENSION, dimensionId));
        when(player.level()).thenReturn(level);
        return player;
    }

    /** Emulates the task 27 server-stop reset through the public store API. */
    private static void clearSelections() {
        PlayerRepositorySelection store = PlayerSelectionSync.selection();
        for (UUID player : new ArrayList<>(store.snapshot().keySet())) {
            store.clear(player);
        }
    }
}
