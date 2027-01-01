package com.sassobullo.git4mc.workspace;

import com.sassobullo.git4mc.repo.RepoManager;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntitySpawnRequest;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.blockscan.BoxBlockMatcher;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.phys.AABB;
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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

/**
 * Task 48: the {@link WorkspaceManager} wiring of the per-repository entity
 * capture preset — the manager-level observable path from the stored preset
 * to the capture output, mirroring the task 30 block-ignore wiring and the
 * {@code WorkspacePoolContentOperationsTest} pool harness.
 *
 * <p>A pool-assigned repository's stored preset reaches
 * {@code WorkspaceManager.captureRegion}: the default is
 * {@link EntityPreset#NONE}, {@link EntityPreset#ITEMS} omits the dropped
 * item from the capture while the zombie survives, and
 * {@link EntityPreset#ALL} omits every non-player entity.  A manager without
 * a preset store (the legacy constructors) captures every non-player entity,
 * mirroring the block-ignore store's null contract.  Deleting a repository
 * clears its stored preset with the rest of the logical state.</p>
 */
class WorkspaceManagerEntityPresetTest {
    /** A free pool index for the pre-assigned alpha row. */
    private static final int POOL_INDEX = 20;
    /** Small pre-assigned bounds for alpha: (0, 0, 0) with a 16 × 32 × 16 region. */
    private static final String ALPHA_ROW = POOL_INDEX + "\talpha\t0\t0\t0\t16\t32\t16\t";
    private static final String METADATA_HEADER = "# git4mc dimension metadata v2\n";

    @TempDir
    Path tempDir;

    private MinecraftServer server;
    private RepoManager repositories;
    private DimensionMetadata metadata;
    private EntityPresetStore entityPresets;
    private WorkspaceManager manager;
    private Map<BlockPos, BlockState> alphaBlocks;
    private List<Entity> liveEntities;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach
    void setUp() throws IOException {
        server = mock(MinecraftServer.class);
        when(server.isSameThread()).thenReturn(true);
        PlayerList playerList = mock(PlayerList.class);
        when(playerList.getPlayers()).thenReturn(List.of());
        when(server.getPlayerList()).thenReturn(playerList);
        repositories = new RepoManager(tempDir.resolve("repositories"));
        repositories.createRepository("alpha");
        repositories.createRepository("beta");
        Path metadataFile = tempDir.resolve("state").resolve("dimension-metadata.tsv");
        Files.createDirectories(metadataFile.getParent());
        Files.writeString(metadataFile, METADATA_HEADER + ALPHA_ROW, StandardCharsets.UTF_8);
        metadata = new DimensionMetadata(metadataFile);
        entityPresets = new EntityPresetStore(
                tempDir.resolve("state").resolve(EntityPresetStore.STATE_FILE_NAME));
        manager = new WorkspaceManager(server, repositories, metadata, null, entityPresets);
        alphaBlocks = new HashMap<>();
        liveEntities = new ArrayList<>();
    }

    @Test
    void theStoredPresetReachesThePoolCapture() {
        stubPoolLevel();
        addLiveEntities();

        // The default preset is none: every eligible non-player entity is
        // captured.
        List<String> defaultIds = capturedRootIds(manager.captureRegion("alpha"));
        assertEquals(List.of("minecraft:item", "minecraft:zombie"), defaultIds);

        // items omits the dropped item from the new capture ...
        entityPresets.set("alpha", EntityPreset.ITEMS);
        assertEquals(List.of("minecraft:zombie"),
                capturedRootIds(manager.captureRegion("alpha")));

        // ... and all omits every non-player entity.  The live entities are
        // untouched: the preset is capture policy only.
        entityPresets.set("alpha", EntityPreset.ALL);
        assertTrue(capturedRootIds(manager.captureRegion("alpha")).isEmpty());
        assertEquals(2, liveEntities.size());
    }

    @Test
    void aManagerWithoutAPresetStoreCapturesEveryNonPlayerEntity() {
        stubPoolLevel();
        addLiveEntities();

        // The legacy constructor contract: no preset store means the null
        // contract — every non-player entity is captured.
        WorkspaceManager legacyManager =
                new WorkspaceManager(server, repositories, metadata, null);
        assertEquals(List.of("minecraft:item", "minecraft:zombie"),
                capturedRootIds(legacyManager.captureRegion("alpha")));
    }

    @Test
    void deleteRepositoryClearsTheStoredPreset() throws IOException {
        // beta has no pool assignment: the documented unassigned-delete path
        // (no player check, no region clear) exercises the logical cleanup.
        entityPresets.set("beta", EntityPreset.ALL);
        assertEquals(EntityPreset.ALL, entityPresets.preset("beta"));

        manager.deleteRepository("beta");

        assertFalse(Files.exists(repositories.repositoryDirectory("beta")));
        assertEquals(EntityPreset.NONE, entityPresets.preset("beta"),
                "the entity preset is capture policy like the block list; "
                        + "deleting the repository drops it with the rest");
        // The persisted row never round-trips as a none row.
        List<String> lines = Files.readAllLines(
                entityPresets.stateFile().orElseThrow(), StandardCharsets.UTF_8);
        assertEquals(List.of("# git4mc entity presets v1"), lines);
    }

    // --- helpers ---------------------------------------------------------------

    private List<String> capturedRootIds(byte[] snapshot) {
        ListTag entities = BuildSnapshot.readTag(snapshot).getList("entities").orElseThrow();
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < entities.size(); i++) {
            ids.add(entities.getCompound(i).orElseThrow().getCompound("nbt").orElseThrow()
                    .getString("id").orElse(""));
        }
        ids.sort(String::compareTo);
        return ids;
    }

    /** Adds one zombie and one dropped item inside the pool region. */
    private void addLiveEntities() {
        Level creationLevel = mock(Level.class);
        AtomicInteger nextId = new AtomicInteger();
        when(creationLevel.getNextEntityId()).thenAnswer(invocation -> nextId.incrementAndGet());
        when(creationLevel.registryAccess()).thenReturn(
                RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
        EntitySpawnRequest request = new EntitySpawnRequest(EntitySpawnReason.STRUCTURE, true);
        Entity zombie = EntityTypes.ZOMBIE.create(creationLevel, request);
        zombie.setPos(1.5, 0, 1.5);
        liveEntities.add(zombie);
        bindItemComponents(Items.REDSTONE);
        ItemEntity item = new ItemEntity(
                creationLevel, 2.5, 0, 2.5, new ItemStack(Items.REDSTONE));
        liveEntities.add(item);
    }

    private static void bindItemComponents(Item item) {
        Holder.Reference<Item> holder = item.builtInRegistryHolder();
        if (!holder.areComponentsBound()) {
            holder.bindComponents(DataComponentMap.builder()
                    .set(DataComponents.MAX_STACK_SIZE, 64)
                    .build());
        }
    }

    /**
     * An in-memory pool level following the {@code WorkspacePoolContentOperationsTest}
     * harness — stub-only, block reads hit the map, chunk sections plus
     * {@code findBlocksIn} feed the in-memory map to vanilla's block scanner —
     * extended with the live-entity scan plumbing: {@code getEntitiesOfClass}
     * feeds {@code liveEntities} to {@code StructureTemplate.fillFromWorld}
     * with vanilla's own predicate.
     */
    private ServerLevel stubPoolLevel() {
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
        ServerChunkCache chunkSource = mock(ServerChunkCache.class, withSettings().stubOnly());
        when(chunkSource.getChunk(anyInt(), anyInt(), anyBoolean())).thenAnswer(invocation ->
                stubbedChunk(invocation.getArgument(0), invocation.getArgument(1)));
        when(level.getChunkSource()).thenReturn(chunkSource);
        when(level.getMinSectionY()).thenReturn(0);
        when(level.getMaxSectionY()).thenReturn(15);
        when(level.getChunk(anyInt(), anyInt())).thenAnswer(invocation ->
                stubbedChunk(invocation.getArgument(0), invocation.getArgument(1)));
        when(level.findBlocksIn(any(BlockPos.class), any(BlockPos.class)))
                .thenAnswer(invocation -> new BoxBlockMatcher(
                        level, invocation.getArgument(0), invocation.getArgument(1)));
        when(level.getBlockState(any(BlockPos.class))).thenAnswer(invocation -> {
            BlockState state = alphaBlocks.get(invocation.<BlockPos>getArgument(0).immutable());
            return state != null ? state : Blocks.AIR.defaultBlockState();
        });
        when(level.getNextEntityId()).thenAnswer(invocation -> nextEntityId.incrementAndGet());
        // Live-entity scans: filter by vanilla's caller predicate (which is
        // where players are excluded) and the queried AABB.
        when(level.getEntitiesOfClass(any(Class.class), any(AABB.class), any(Predicate.class)))
                .thenAnswer(invocation -> filterLive(invocation));
        when(level.getEntities(nullable(Entity.class), any(AABB.class), any()))
                .thenAnswer(invocation -> filterLive(invocation));
        when(server.getLevel(dimensionKey)).thenReturn(level);
        return level;
    }

    private final AtomicInteger nextEntityId = new AtomicInteger();

    private List<Entity> filterLive(org.mockito.invocation.InvocationOnMock invocation) {
        AABB queryBounds = invocation.getArgument(1);
        Predicate<? super Entity> predicate = invocation.getArgument(2);
        List<Entity> matched = new ArrayList<>();
        for (Entity entity : liveEntities) {
            if (predicate.test(entity) && queryBounds.intersects(entity.getBoundingBox())) {
                matched.add(entity);
            }
        }
        return matched;
    }

    private LevelChunk stubbedChunk(int chunkX, int chunkZ) {
        LevelChunk chunk = mock(LevelChunk.class, withSettings().stubOnly());
        when(chunk.getMinY()).thenReturn(0);
        when(chunk.getSectionIndexFromSectionY(anyInt()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(chunk.getSection(anyInt())).thenAnswer(invocation -> {
            int sectionY = invocation.getArgument(0);
            LevelChunkSection section = mock(LevelChunkSection.class, withSettings().stubOnly());
            when(section.maybeHas(any())).thenReturn(true);
            when(section.getBlockState(anyInt(), anyInt(), anyInt())).thenAnswer(state ->
                    alphaBlocks.getOrDefault(new BlockPos(
                            chunkX * 16 + state.<Integer>getArgument(0),
                            sectionY * 16 + state.<Integer>getArgument(1),
                            chunkZ * 16 + state.<Integer>getArgument(2)),
                            Blocks.AIR.defaultBlockState()));
            return section;
        });
        return chunk;
    }
}
