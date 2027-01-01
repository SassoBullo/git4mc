package com.sassobullo.git4mc;

import com.sassobullo.git4mc.repo.CommitInfo;
import com.sassobullo.git4mc.workspace.BuildSnapshot;
import com.sassobullo.git4mc.workspace.DimensionMetadata;
import com.sassobullo.git4mc.workspace.WorkspaceLayout;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.blockscan.BoxBlockMatcher;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.storage.LevelResource;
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
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

/**
 * Task 40: the pool-assigned repository flows at the service boundary —
 * capture/commit/status, checkout, release loading, and the live workspace
 * export. Every flow must target the repository's assigned pool dimension
 * and bounds exactly, and none of them may read or write the legacy shared
 * workspace dimension for a pool-assigned repository (asserted with
 * {@code never()} on the server's legacy level lookup).
 *
 * <p>The manager-level destination resolution, the failure modes (missing
 * level, invalid bounds), and the legacy-only behavior are covered by
 * {@code WorkspacePoolContentOperationsTest}; the transactional rollback
 * mechanics are covered by {@code ReleaseLoadTransactionTest} and
 * {@code CheckoutTransactionTest}. These tests lock the task 40 acceptance
 * criteria end to end through {@link Git4McService}: an unchanged recapture
 * leaves the tree clean, a pool-world edit shows up as uncommitted, checkout
 * and release loading restore the correct pool world, and the live export
 * contains the pool build.</p>
 *
 * <p>Mock strategy: the {@code SchematicExportServiceTest} service pattern
 * (mocked server, {@code @TempDir} save path) with the {@code
 * PlayerSelectTeleportTest} in-memory pool level.</p>
 */
class PoolWorkspaceFlowTest {
    /** A free pool index for the pre-assigned alpha row. */
    private static final int POOL_INDEX = 20;
    /** Small pre-assigned bounds for alpha: (0, 0, 0) with a 16 × 32 × 16 region. */
    private static final String ALPHA_ROW =
            POOL_INDEX + "\talpha\t0\t0\t0\t16\t32\t16\t";

    @TempDir
    Path tempDir;

    private MinecraftServer server;
    private Git4McService service;
    private Map<BlockPos, BlockState> alphaBlocks;
    private AtomicInteger alphaWrites;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach
    void setUp() throws IOException {
        server = mock(MinecraftServer.class);
        when(server.isSameThread()).thenReturn(true);
        when(server.getWorldPath(LevelResource.DATA)).thenReturn(tempDir);
        // Alpha is pool-assigned with small bounds before the service wires
        // its metadata store (the store reloads the state file on access).
        Path stateFile = tempDir.resolve("git4mc").resolve("dimension-metadata.tsv");
        Files.createDirectories(stateFile.getParent());
        Files.writeString(stateFile, "# git4mc dimension metadata v2\n" + ALPHA_ROW + "\n",
                StandardCharsets.UTF_8);
        service = new Git4McService(server);
        alphaBlocks = new HashMap<>();
        alphaWrites = new AtomicInteger();
        stubPoolLevel(alphaBlocks, alphaWrites);
        service.repositories().createRepository("alpha");
    }

    @AfterEach
    void tearDown() {
        service.close();
    }

    @Test
    void captureCommitAndStatusCycleIsCleanForAPoolRepository() {
        alphaBlocks.put(new BlockPos(3, 4, 5), Blocks.STONE.defaultBlockState());
        byte[] first = service.workspaces().captureWorkspace("alpha");
        service.repositories().commitSnapshot("alpha", "stone build", first);

        // The status refresh recaptures the pool region: an unchanged world
        // captures byte-identically and Git reports a clean tree.
        assertTrue(service.status("alpha").isClean(),
                "an unchanged recapture of the pool region must stay clean");

        // A pool-world edit is uncommitted after the status recapture.
        alphaBlocks.put(new BlockPos(3, 4, 6), Blocks.DIRT.defaultBlockState());
        assertTrue(service.status("alpha").isDirty(),
                "a pool-world edit must show up as uncommitted");

        // Committing the edited world cleans the tree again.
        byte[] second = service.workspaces().captureWorkspace("alpha");
        service.repositories().commitSnapshot("alpha", "dirt added", second);
        assertTrue(service.status("alpha").isClean());
        // None of this consulted the legacy shared dimension.
        verify(server, never()).getLevel(WorkspaceLayout.WORKSPACE_DIMENSION);
    }

    @Test
    void checkoutRestoresThePoolWorld() {
        alphaBlocks.put(new BlockPos(3, 4, 5), Blocks.STONE.defaultBlockState());
        byte[] stoneBuild = service.workspaces().captureWorkspace("alpha");
        CommitInfo stone = service.repositories().commitSnapshot("alpha", "stone build", stoneBuild);

        alphaBlocks.put(new BlockPos(3, 4, 5), Blocks.DIRT.defaultBlockState());
        byte[] dirtBuild = service.workspaces().captureWorkspace("alpha");
        service.repositories().commitSnapshot("alpha", "dirt build", dirtBuild);
        // The world currently holds the dirt build.
        assertEquals(Blocks.DIRT.defaultBlockState(), alphaBlocks.get(new BlockPos(3, 4, 5)));

        service.checkoutRepository("alpha", stone.id());

        assertEquals(Blocks.STONE.defaultBlockState(), alphaBlocks.get(new BlockPos(3, 4, 5)),
                "checkout must restore the committed build into the pool region");
        // The working snapshot file matches the checked-out commit.
        assertArrayEquals(stoneBuild,
                service.repositories().snapshotStore().readWorkingSnapshot("alpha"));
        verify(server, never()).getLevel(WorkspaceLayout.WORKSPACE_DIMENSION);
    }

    @Test
    void releaseLoadRestoresThePoolWorld() {
        alphaBlocks.put(new BlockPos(3, 4, 5), Blocks.STONE.defaultBlockState());
        byte[] stoneBuild = service.workspaces().captureWorkspace("alpha");
        service.repositories().commitSnapshot("alpha", "stone build", stoneBuild);
        service.repositories().createRelease("alpha", "v1", "release notes");

        // The world and its working file move on to a dirt build.
        alphaBlocks.put(new BlockPos(3, 4, 5), Blocks.DIRT.defaultBlockState());
        service.workspaces().captureWorkspace("alpha");

        service.loadRelease("alpha", "v1");

        assertEquals(Blocks.STONE.defaultBlockState(), alphaBlocks.get(new BlockPos(3, 4, 5)),
                "release loading must restore the tagged build into the pool region");
        assertArrayEquals(stoneBuild,
                service.repositories().snapshotStore().readWorkingSnapshot("alpha"),
                "the working snapshot must match the loaded release");
        verify(server, never()).getLevel(WorkspaceLayout.WORKSPACE_DIMENSION);
    }

    @Test
    void liveWorkspaceExportContainsThePoolBuild() throws IOException {
        alphaBlocks.put(new BlockPos(3, 4, 5), Blocks.STONE.defaultBlockState());

        Path export = service.exportSchematic("alpha", "");

        assertTrue(Files.isRegularFile(export), "the export must be written: " + export);
        byte[] written = Files.readAllBytes(export);
        // The dense export records every position of the exported volume.
        CompoundTag dense = BuildSnapshot.readTag(written);
        ListTag palette = singlePaletteOf(dense);
        ListTag records = dense.getList("blocks").orElseThrow();
        assertEquals(16 * 32 * 16, records.size(),
                "the dense export must carry an explicit record per position");
        Map<BlockPos, Block> exported = new HashMap<>();
        for (Tag blockTag : records) {
            CompoundTag block = (CompoundTag) blockTag;
            ListTag pos = block.getList("pos").orElseThrow();
            int state = block.getInt("state").orElseThrow();
            BlockState placed = NbtUtils.readBlockState(
                    BuiltInRegistries.BLOCK, palette.getCompound(state).orElseThrow());
            BlockPos relative = new BlockPos(
                    pos.getInt(0).orElseThrow(),
                    pos.getInt(1).orElseThrow(),
                    pos.getInt(2).orElseThrow());
            assertNull(exported.put(relative, placed.getBlock()),
                    "duplicate record at " + relative);
        }
        assertEquals(Blocks.STONE, exported.get(new BlockPos(3, 4, 5)),
                "the live export must contain the pool build");
        assertEquals(Blocks.AIR, exported.get(new BlockPos(3, 4, 6)));
        assertEquals(Blocks.AIR, exported.get(BlockPos.ZERO));
        // The full template decode also succeeds with the pool region size.
        StructureTemplate template = BuildSnapshot.decode(
                written, BuiltInRegistries.BLOCK, new Vec3i(16, 32, 16));
        assertEquals(new Vec3i(16, 32, 16), template.getSize());
        verify(server, never()).getLevel(WorkspaceLayout.WORKSPACE_DIMENSION);
    }

    @Test
    void theFoundationIsSavedContentInCapturesAndExports() throws IOException {
        // Task 35 design change (2027-01-01): ROADMAP item 7 (exclude the
        // foundation from saved content) was rejected — the platform IS
        // saved content.  Initializing alpha lays its bedrock foundation at
        // the region bottom, and NEITHER the capture nor the export applies
        // any foundation-exclusion logic: the whole foundation layer is
        // saved.
        service.workspaces().initializeWorkspace("alpha");
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                assertEquals(Blocks.BEDROCK.defaultBlockState(),
                        alphaBlocks.get(new BlockPos(x, 0, z)),
                        "the initialization must lay the foundation floor");
            }
        }

        // The sparse capture records the foundation floor: exactly the
        // 16 × 16 bedrock records (exact vanilla air stays omitted).
        byte[] captured = service.workspaces().captureWorkspace("alpha");
        ListTag records = BuildSnapshot.readTag(captured).getList("blocks").orElseThrow();
        assertEquals(16 * 16, records.size(),
                "the capture must record the whole foundation floor, with no exclusion logic");

        // The dense export carries an explicit record for every position of
        // the exported volume — the foundation floor included.
        Path export = service.exportSchematic("alpha", "");
        byte[] written = Files.readAllBytes(export);
        CompoundTag dense = BuildSnapshot.readTag(written);
        ListTag palette = singlePaletteOf(dense);
        ListTag denseRecords = dense.getList("blocks").orElseThrow();
        assertEquals(16 * 32 * 16, denseRecords.size(),
                "the dense export must carry an explicit record per position");
        Map<BlockPos, Block> exported = new HashMap<>();
        for (Tag blockTag : denseRecords) {
            CompoundTag block = (CompoundTag) blockTag;
            ListTag pos = block.getList("pos").orElseThrow();
            int state = block.getInt("state").orElseThrow();
            BlockState placed = NbtUtils.readBlockState(
                    BuiltInRegistries.BLOCK, palette.getCompound(state).orElseThrow());
            BlockPos relative = new BlockPos(
                    pos.getInt(0).orElseThrow(),
                    pos.getInt(1).orElseThrow(),
                    pos.getInt(2).orElseThrow());
            assertNull(exported.put(relative, placed.getBlock()),
                    "duplicate record at " + relative);
        }
        assertEquals(Blocks.BEDROCK, exported.get(new BlockPos(5, 0, 5)),
                "the export must contain the foundation floor");
        assertEquals(Blocks.AIR, exported.get(new BlockPos(5, 1, 5)),
                "the space above the foundation stays air");
    }

    // --- helpers ---------------------------------------------------------------

    /**
     * The in-memory pool level for alpha's assigned dimension: the
     * {@code PlayerSelectTeleportTest} pattern with the {@code
     * BuildSnapshotTest} {@code RestoreTestWorld} scan plumbing, so capture
     * scans and restore writes hit the in-memory block map.
     */
    private void stubPoolLevel(Map<BlockPos, BlockState> blocks, AtomicInteger writes) {
        ResourceKey<Level> dimensionKey = ResourceKey.create(Registries.DIMENSION,
                DimensionMetadata.dimensionId(POOL_INDEX));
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
        LevelChunk chunk = mock(LevelChunk.class, withSettings().stubOnly());
        ServerChunkCache chunkSource = mock(ServerChunkCache.class, withSettings().stubOnly());
        when(chunkSource.getChunk(anyInt(), anyInt(), anyBoolean())).thenReturn(chunk);
        when(level.getChunkSource()).thenReturn(chunkSource);
        when(level.getMinSectionY()).thenReturn(0);
        when(level.getMaxSectionY()).thenReturn(15);
        when(level.getChunk(anyInt(), anyInt())).thenReturn(chunk);
        when(chunk.getMinY()).thenReturn(0);
        when(chunk.getSectionIndexFromSectionY(anyInt()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(chunk.getSection(anyInt())).thenAnswer(invocation -> {
            int sectionY = invocation.getArgument(0);
            LevelChunkSection section = mock(LevelChunkSection.class, withSettings().stubOnly());
            when(section.maybeHas(any())).thenReturn(true);
            when(section.getBlockState(anyInt(), anyInt(), anyInt())).thenAnswer(state ->
                    blocks.getOrDefault(new BlockPos(
                            state.<Integer>getArgument(0),
                            sectionY * 16 + state.<Integer>getArgument(1),
                            state.<Integer>getArgument(2)), Blocks.AIR.defaultBlockState()));
            return section;
        });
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
                .thenReturn(java.util.List.of());
        when(server.getLevel(dimensionKey)).thenReturn(level);
    }

    private static boolean writeBlock(Map<BlockPos, BlockState> blocks, AtomicInteger writes,
            org.mockito.invocation.InvocationOnMock invocation) {
        blocks.put(invocation.<BlockPos>getArgument(0).immutable(), invocation.getArgument(1));
        writes.incrementAndGet();
        return true;
    }

    /** Returns the single palette of a tag, however the format spells it. */
    private static ListTag singlePaletteOf(CompoundTag tag) {
        if (tag.contains("palette")) {
            return tag.getList("palette").orElseThrow();
        }
        ListTag palettes = tag.getList("palettes").orElseThrow();
        assertEquals(1, palettes.size());
        return palettes.getList(0).orElseThrow();
    }
}