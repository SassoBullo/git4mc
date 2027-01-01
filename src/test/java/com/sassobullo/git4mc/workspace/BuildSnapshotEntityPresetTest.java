package com.sassobullo.git4mc.workspace;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.Vec3i;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntitySpawnRequest;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.blockscan.BoxBlockMatcher;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Task 48: the capture-time entity preset filtering in {@link BuildSnapshot}.
 *
 * <p>The unit tests drive the package-private
 * {@code filterEntitiesByPreset} directly with hand-crafted structure tags:
 * {@link EntityPreset#NONE} is a no-op, {@link EntityPreset#ITEMS} drops
 * dropped-item-entity roots and item entities nested as passengers while the
 * parent root and sibling passengers survive with a valid passenger list,
 * and {@link EntityPreset#ALL} drops every root record.  A missing or empty
 * entities tag is safe, and a record without an id follows the preset
 * (items keeps id-less records, all drops them).</p>
 *
 * <p>The integration tests capture through the full {@code capture} pipeline
 * with the {@code BuildSnapshotTest.RestoreTestWorld} scan plumbing (chunk
 * sections plus {@code findBlocksIn} feed the in-memory map to vanilla's
 * block scanner, and {@code getEntitiesOfClass} feeds the live-entity list to
 * {@code StructureTemplate.fillFromWorld}): a dropped item disappears under
 * {@code items}, every non-player entity disappears under {@code all}, and
 * players are never captured under any preset — their exclusion happens in
 * the vanilla scan upstream of the preset filter, which only ever removes
 * records the safety filter already validated.  An old snapshot containing
 * entities still restores normally: the restore path is preset-agnostic.</p>
 */
class BuildSnapshotEntityPresetTest {
    private static final BlockPos ORIGIN = BlockPos.ZERO;
    private static final Vec3i SIZE = new Vec3i(4, 4, 4);

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    // --- unit: filterEntitiesByPreset ------------------------------------------

    @Test
    void noneIsANoOpAndNullIsSafe() {
        CompoundTag tag = tagWithRoots(
                entityNbt("minecraft:zombie"),
                entityNbt(EntityPreset.ITEM_ENTITY_ID),
                entityNbt("minecraft:chicken"));

        BuildSnapshot.filterEntitiesByPreset(tag, EntityPreset.NONE);
        BuildSnapshot.filterEntitiesByPreset(tag, null);

        // Neither preset changes anything: every root survives untouched.
        assertEquals(List.of("minecraft:zombie", "minecraft:item", "minecraft:chicken"),
                rootIds(tag));
    }

    @Test
    void itemsDropsItemRootsAndKeepsEveryOtherRoot() {
        CompoundTag tag = tagWithRoots(
                entityNbt("minecraft:zombie"),
                entityNbt(EntityPreset.ITEM_ENTITY_ID),
                entityNbt("minecraft:chicken"),
                entityNbt(EntityPreset.ITEM_ENTITY_ID));

        BuildSnapshot.filterEntitiesByPreset(tag, EntityPreset.ITEMS);

        assertEquals(List.of("minecraft:zombie", "minecraft:chicken"), rootIds(tag));
    }

    @Test
    void itemsDropsItemPassengersWhileParentAndSiblingsSurvive() {
        // A zombie riding an item drop, plus a surviving sibling passenger.
        CompoundTag itemPassenger = entityNbt(EntityPreset.ITEM_ENTITY_ID);
        CompoundTag chickenPassenger = entityNbt("minecraft:chicken");
        // The item passenger carries its own nested passenger: dropping it
        // must remove the whole subtree, not orphan the nested member.
        ListTag nestedPassengers = new ListTag();
        nestedPassengers.add(entityNbt("minecraft:zombie"));
        itemPassenger.put("Passengers", nestedPassengers);

        ListTag passengers = new ListTag();
        passengers.add(itemPassenger);
        passengers.add(chickenPassenger);
        CompoundTag rootNbt = entityNbt("minecraft:zombie");
        rootNbt.put("Passengers", passengers);
        CompoundTag tag = tagWithRoots(rootNbt);

        BuildSnapshot.filterEntitiesByPreset(tag, EntityPreset.ITEMS);

        // The parent root survives ...
        assertEquals(List.of("minecraft:zombie"), rootIds(tag));
        // ... with a valid passenger list holding exactly the sibling: the
        // item passenger and its nested subtree are gone.
        CompoundTag survivingRoot = tag.getList("entities").orElseThrow()
                .getCompound(0).orElseThrow().getCompound("nbt").orElseThrow();
        ListTag survivingPassengers = survivingRoot.getList("Passengers").orElseThrow();
        assertEquals(1, survivingPassengers.size());
        assertEquals("minecraft:chicken", survivingPassengers.getCompound(0).orElseThrow()
                .getString("id").orElseThrow());
    }

    @Test
    void allDropsEveryRootRecordIncludingIdLessOnes() {
        CompoundTag tag = tagWithRoots(
                entityNbt("minecraft:zombie"),
                entityNbt(EntityPreset.ITEM_ENTITY_ID),
                entityNbt(""));
        // A root with a passenger tree: the whole tree goes with its root.
        ListTag passengers = new ListTag();
        passengers.add(entityNbt("minecraft:chicken"));
        CompoundTag riderRoot = entityNbt("minecraft:zombie");
        riderRoot.put("Passengers", passengers);
        tag.getList("entities").orElseThrow().add(entityInfo(0.5, 0, 0.5, riderRoot));

        BuildSnapshot.filterEntitiesByPreset(tag, EntityPreset.ALL);

        ListTag entities = tag.getList("entities").orElseThrow();
        assertEquals(0, entities.size());
    }

    @Test
    void itemsKeepsIdLessRecords() {
        // A record whose nbt carries no id cannot match the dropped-item
        // registry id, so the items preset keeps it (the capture's safety
        // filter drops such records upstream anyway; the preset filter only
        // ever removes records it can positively identify).
        CompoundTag tag = tagWithRoots(entityNbt(""), entityNbt("minecraft:zombie"));

        BuildSnapshot.filterEntitiesByPreset(tag, EntityPreset.ITEMS);

        assertEquals(List.of("", "minecraft:zombie"), rootIds(tag));
    }

    @Test
    void missingOrEmptyEntitiesTagsAreSafe() {
        // No entities tag at all: every preset passes the tag through.
        CompoundTag empty = new CompoundTag();
        for (EntityPreset preset : EntityPreset.values()) {
            BuildSnapshot.filterEntitiesByPreset(empty, preset);
        }
        BuildSnapshot.filterEntitiesByPreset(empty, null);
        assertTrue(!empty.contains("entities"));

        // An empty entities list stays empty under every preset.
        CompoundTag withEmptyList = new CompoundTag();
        withEmptyList.put("entities", new ListTag());
        for (EntityPreset preset : EntityPreset.values()) {
            BuildSnapshot.filterEntitiesByPreset(withEmptyList, preset);
            assertEquals(0, withEmptyList.getList("entities").orElseThrow().size());
        }
    }

    // --- integration: the full capture pipeline ---------------------------------

    @Test
    void captureIncludesEveryEligibleEntityUnderNone() {
        // The positive control: without a preset the dropped item is
        // captured like every other eligible non-player entity.
        EntityCaptureWorld world = new EntityCaptureWorld();
        addLiveEntities(world);

        CompoundTag captured = BuildSnapshot.readTag(
                BuildSnapshot.capture(world.level, ORIGIN, SIZE, List.of(), EntityPreset.NONE));

        assertEquals(List.of("minecraft:item", "minecraft:zombie"), sortedRootIds(captured));
    }

    @Test
    void captureWithItemsOmitsDroppedItemEntities() {
        EntityCaptureWorld world = new EntityCaptureWorld();
        addLiveEntities(world);

        CompoundTag captured = BuildSnapshot.readTag(BuildSnapshot.capture(
                world.level, ORIGIN, SIZE, List.of(), EntityPreset.ITEMS));

        // The dropped item is omitted from the new capture while the zombie
        // survives; the live entities are never touched.
        assertEquals(List.of("minecraft:zombie"), sortedRootIds(captured));
        assertEquals(2, world.liveEntities.size());
    }

    @Test
    void captureWithAllOmitsEveryNonPlayerEntity() {
        EntityCaptureWorld world = new EntityCaptureWorld();
        addLiveEntities(world);

        CompoundTag captured = BuildSnapshot.readTag(BuildSnapshot.capture(
                world.level, ORIGIN, SIZE, List.of(), EntityPreset.ALL));

        ListTag entities = captured.getList("entities").orElseThrow();
        assertEquals(0, entities.size());
        assertEquals(2, world.liveEntities.size(),
                "the preset is capture policy: live entities stay untouched");
    }

    @Test
    void playersAreNeverCapturedUnderAnyPreset() {
        // The exclusion happens upstream: StructureTemplate.fillFromWorld
        // scans entities with a predicate which never returns a Player, so
        // the preset filter — which runs after the safety filter — can never
        // see a player record.  A player standing in the region proves the
        // pipeline order holds under every preset.
        EntityCaptureWorld world = new EntityCaptureWorld();
        addLiveEntities(world);
        Player player = mock(Player.class);
        when(player.getBoundingBox()).thenReturn(
                new AABB(0.5, 0, 0.5, 0.8, 1.8, 0.8));
        world.liveEntities.add(player);

        for (EntityPreset preset : EntityPreset.values()) {
            CompoundTag captured = BuildSnapshot.readTag(BuildSnapshot.capture(
                    world.level, ORIGIN, SIZE, List.of(), preset));
            for (String id : sortedRootIds(captured)) {
                assertTrue(!"minecraft:player".equals(id),
                        "a player was captured under preset " + preset);
            }
        }
    }

    @Test
    void anOldSnapshotContainingEntitiesStillRestoresNormally() {
        // Capture-only semantics: an old snapshot which still contains the
        // entities the current preset omits restores normally — the restore
        // path is preset-agnostic.
        EntityCaptureWorld source = new EntityCaptureWorld();
        addLiveEntities(source);
        byte[] snapshot = BuildSnapshot.capture(
                source.level, ORIGIN, SIZE, List.of(), EntityPreset.NONE);
        assertEquals(2, BuildSnapshot.readTag(snapshot).getList("entities").orElseThrow().size());

        EntityCaptureWorld destination = new EntityCaptureWorld();
        BuildSnapshot.restore(destination.level, ORIGIN, SIZE, snapshot);

        assertEquals(2, destination.insertedRoots.size());
        assertTrue(destination.insertedRoots.stream()
                        .anyMatch(entity -> entity.getType() == EntityTypes.ZOMBIE),
                "the zombie restores: " + destination.insertedRoots);
        assertTrue(destination.insertedRoots.stream()
                        .anyMatch(entity -> entity.getType() == EntityTypes.ITEM),
                "the dropped item restores: " + destination.insertedRoots);
    }

    // --- helpers ---------------------------------------------------------------

    /** Adds one zombie and one dropped item inside the test region. */
    private static void addLiveEntities(EntityCaptureWorld world) {
        Level creationLevel = creationLevel();
        EntitySpawnRequest request = new EntitySpawnRequest(EntitySpawnReason.STRUCTURE, true);
        Entity zombie = EntityTypes.ZOMBIE.create(creationLevel, request);
        assertNotNull(zombie);
        zombie.setPos(1.5, 0, 1.5);
        world.liveEntities.add(zombie);

        bindItemComponents(Items.REDSTONE);
        ItemEntity item = new ItemEntity(
                creationLevel, 2.5, 0, 2.5, new ItemStack(Items.REDSTONE));
        world.liveEntities.add(item);
    }

    private static void bindItemComponents(Item item) {
        Holder.Reference<Item> holder = item.builtInRegistryHolder();
        if (!holder.areComponentsBound()) {
            holder.bindComponents(DataComponentMap.builder()
                    .set(DataComponents.MAX_STACK_SIZE, 64)
                    .build());
        }
    }

    private static Level creationLevel() {
        Level level = mock(Level.class);
        AtomicInteger nextId = new AtomicInteger();
        when(level.getNextEntityId()).thenAnswer(invocation -> nextId.incrementAndGet());
        when(level.registryAccess()).thenReturn(
                RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
        return level;
    }

    private static List<String> rootIds(CompoundTag tag) {
        ListTag entities = tag.getList("entities").orElseThrow();
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < entities.size(); i++) {
            CompoundTag nbt = entities.getCompound(i).orElseThrow().getCompound("nbt")
                    .orElseThrow();
            ids.add(nbt.getString("id").orElse(""));
        }
        return ids;
    }

    private static List<String> sortedRootIds(CompoundTag tag) {
        List<String> ids = new ArrayList<>(rootIds(tag));
        ids.sort(String::compareTo);
        return ids;
    }

    private static CompoundTag tagWithRoots(CompoundTag... rootNtbs) {
        CompoundTag tag = new CompoundTag();
        ListTag entities = new ListTag();
        for (int i = 0; i < rootNtbs.length; i++) {
            entities.add(entityInfo(0.5 + i, 0, 0.5, rootNtbs[i]));
        }
        tag.put("entities", entities);
        return tag;
    }

    private static CompoundTag entityNbt(String id) {
        CompoundTag nbt = new CompoundTag();
        if (!id.isEmpty()) {
            nbt.putString("id", id);
        }
        return nbt;
    }

    private static CompoundTag entityInfo(double x, double y, double z, CompoundTag nbt) {
        CompoundTag info = new CompoundTag();
        info.put("pos", doubleList(x, y, z));
        info.put("blockPos", intList(0, 0, 0));
        info.put("nbt", nbt);
        return info;
    }

    private static ListTag doubleList(double... values) {
        ListTag result = new ListTag();
        for (double value : values) {
            result.add(DoubleTag.valueOf(value));
        }
        return result;
    }

    private static ListTag intList(int... values) {
        ListTag result = new ListTag();
        for (int value : values) {
            result.add(IntTag.valueOf(value));
        }
        return result;
    }

    /**
     * An in-memory {@link ServerLevel} faithful enough for the capture and
     * restore paths, following the {@code BuildSnapshotTest.RestoreTestWorld}
     * plumbing: block reads and writes hit a map, block entities hit a second
     * map, chunk loading and the section-based block scan are backed by
     * synthetic chunk/section mocks, {@code getEntitiesOfClass} feeds the
     * live-entity list to {@code StructureTemplate.fillFromWorld} (applying
     * vanilla's own predicate, which is where players are excluded), and
     * entity insertion emulates {@code ServerLevel}'s API.
     */
    private static final class EntityCaptureWorld {
        final Map<BlockPos, BlockState> blocks = new HashMap<>();
        final Map<BlockPos, BlockEntity> blockEntities = new HashMap<>();
        /** Entities registered through the emulated insertion API, keyed by entity id. */
        final Map<Integer, Entity> registeredEntities = new HashMap<>();
        /** Roots passed to the emulated insertion API, in call order. */
        final List<Entity> insertedRoots = new ArrayList<>();
        /** Entities which already live in the emulated level before any insertion. */
        final List<Entity> liveEntities = new ArrayList<>();
        final ServerLevel level;
        private final AtomicInteger nextEntityId = new AtomicInteger();

        EntityCaptureWorld() {
            level = mock(ServerLevel.class);
            MinecraftServer server = mock(MinecraftServer.class);
            when(server.isSameThread()).thenReturn(true);
            when(level.getServer()).thenReturn(server);
            when(level.isClientSide()).thenReturn(false);
            when(level.registryAccess()).thenReturn(
                    RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
            DimensionType dimensionType = mock(DimensionType.class);
            when(dimensionType.minY()).thenReturn(0);
            when(dimensionType.height()).thenReturn(256);
            when(level.dimensionType()).thenReturn(dimensionType);

            LevelChunk chunk = mock(LevelChunk.class);
            when(chunk.getMinY()).thenReturn(0);
            // Inherited default interface methods are intercepted on mocks
            // and answer with the type default unless stubbed, so the
            // section-index translation must be stubbed explicitly.
            when(chunk.getSectionIndexFromSectionY(anyInt()))
                    .thenAnswer(invocation -> invocation.getArgument(0));
            when(level.getMinSectionY()).thenReturn(0);
            when(level.getMaxSectionY()).thenReturn(15);
            when(level.findBlocksIn(any(BlockPos.class), any(BlockPos.class)))
                    .thenAnswer(invocation -> new BoxBlockMatcher(
                            level, invocation.getArgument(0), invocation.getArgument(1)));
            when(chunk.getSection(anyInt())).thenAnswer(invocation -> {
                int sectionY = invocation.getArgument(0);
                LevelChunkSection section = mock(LevelChunkSection.class);
                when(section.maybeHas(any())).thenReturn(true);
                when(section.getBlockState(anyInt(), anyInt(), anyInt())).thenAnswer(state ->
                        blocks.getOrDefault(new BlockPos(
                                state.<Integer>getArgument(0),
                                sectionY * 16 + state.<Integer>getArgument(1),
                                state.<Integer>getArgument(2)), Blocks.AIR.defaultBlockState()));
                return section;
            });
            ServerChunkCache chunkSource = mock(ServerChunkCache.class);
            when(chunkSource.getChunk(anyInt(), anyInt(), anyBoolean())).thenReturn(chunk);
            when(level.getChunkSource()).thenReturn(chunkSource);
            when(level.getChunk(anyInt(), anyInt())).thenReturn(chunk);

            when(level.getBlockState(any(BlockPos.class))).thenAnswer(invocation ->
                    blocks.getOrDefault(invocation.<BlockPos>getArgument(0),
                            Blocks.AIR.defaultBlockState()));
            when(level.setBlock(any(BlockPos.class), any(BlockState.class), anyInt()))
                    .thenAnswer(invocation -> {
                        blocks.put(invocation.<BlockPos>getArgument(0).immutable(),
                                invocation.<BlockState>getArgument(1));
                        return true;
                    });
            when(level.setBlock(any(BlockPos.class), any(BlockState.class), anyInt(), anyInt()))
                    .thenAnswer(invocation -> {
                        blocks.put(invocation.<BlockPos>getArgument(0).immutable(),
                                invocation.<BlockState>getArgument(1));
                        return true;
                    });
            when(level.getBlockEntity(any(BlockPos.class))).thenAnswer(invocation ->
                    blockEntities.get(invocation.<BlockPos>getArgument(0)));
            doAnswer(invocation -> {
                BlockEntity blockEntity = invocation.getArgument(0);
                blockEntities.put(blockEntity.getBlockPos(), blockEntity);
                return null;
            }).when(level).setBlockEntity(any(BlockEntity.class));
            doAnswer(invocation -> {
                blockEntities.remove(invocation.<BlockPos>getArgument(0));
                return null;
            }).when(level).removeBlockEntity(any(BlockPos.class));

            // Entity scans: vanilla's StructureTemplate.fillFromWorld queries
            // one-block-expanded areas with getEntitiesOfClass and applies
            // its own predicate — the exclusion which keeps players out of
            // every capture.  Filter the live list by the caller's predicate
            // and AABB intersection, exactly like the real level.
            when(level.getEntitiesOfClass(any(Class.class), any(AABB.class), any(Predicate.class)))
                    .thenAnswer(invocation -> filterLiveEntities(invocation));
            when(level.getEntities(nullable(Entity.class), any(AABB.class), any()))
                    .thenAnswer(invocation -> filterLiveEntities(invocation));
            doReturn(List.of()).when(level).getEntities(
                    any(EntityTypeTest.class), any(AABB.class), any(Predicate.class));

            // Entity insertion emulation, like RestoreTestWorld.
            when(level.getNextEntityId()).thenAnswer(invocation -> nextEntityId.getAndIncrement());
            when(level.getEntity(anyInt())).thenAnswer(invocation ->
                    registeredEntities.get(invocation.<Integer>getArgument(0)));
            when(level.getEntity(nullable(UUID.class))).thenAnswer(invocation -> {
                UUID uuid = invocation.getArgument(0);
                for (Entity entity : liveEntities) {
                    if (entity.getUUID().equals(uuid)) {
                        return entity;
                    }
                }
                for (Entity entity : registeredEntities.values()) {
                    if (entity.getUUID().equals(uuid)) {
                        return entity;
                    }
                }
                return null;
            });
            when(level.tryAddFreshEntityWithPassengers(any(Entity.class)))
                    .thenAnswer(invocation -> {
                        Entity root = invocation.getArgument(0);
                        List<Entity> tree = root.getSelfAndPassengers().toList();
                        insertedRoots.add(root);
                        for (Entity member : tree) {
                            registeredEntities.put(member.getId(), member);
                        }
                        liveEntities.addAll(tree);
                        return true;
                    });
        }

        private List<Entity> filterLiveEntities(
                org.mockito.invocation.InvocationOnMock invocation
        ) {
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
    }
}
