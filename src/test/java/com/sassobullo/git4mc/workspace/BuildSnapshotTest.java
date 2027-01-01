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
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProblemReporter;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntitySpawnRequest;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.blockscan.BoxBlockMatcher;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BuildSnapshotTest {
    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void rejectsAStateIndexWhichIsInvalidInAnyPalette() {
        CompoundTag tag = tagWithStateAndPalettes(1, 2, 1);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.validateStructure(tag, null));
        assertTrue(error.getMessage().contains("palette 1"));
    }

    @Test
    void acceptsAStateIndexWhichIsValidInEveryPalette() {
        CompoundTag tag = tagWithStateAndPalettes(1, 2, 2, 3);
        assertDoesNotThrow(() -> BuildSnapshot.validateStructure(tag, null));
    }

    @Test
    void validatesTheLegacyPaletteWhenBothRepresentationsAreSupplied() {
        CompoundTag tag = tagWithStateAndPalettes(1, 2, 2);
        tag.put("palette", paletteOfSize(1));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.validateStructure(tag, null));
        assertTrue(error.getMessage().contains("legacy palette"));
    }

    @Test
    void validatesMultiPalettesWhenTheLegacyPaletteIsValid() {
        CompoundTag tag = tagWithStateAndPalettes(1, 1, 2);
        tag.put("palette", paletteOfSize(2));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.validateStructure(tag, null));
        assertTrue(error.getMessage().contains("palette 0"));
    }

    @Test
    void acceptsAStateIndexWhichIsValidInBothRepresentations() {
        CompoundTag tag = tagWithStateAndPalettes(1, 2, 3);
        tag.put("palette", paletteOfSize(2));
        assertDoesNotThrow(() -> BuildSnapshot.validateStructure(tag, null));
    }

    @Test
    void rejectsAnExplicitlyEmptyLegacyPalette() {
        CompoundTag tag = tagWithStateAndPalettes(0, 1);
        tag.put("palette", new ListTag());

        assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.validateStructure(tag, null));
    }

    @Test
    void rejectsAnEmptyModernPaletteListEvenWhenLegacyPaletteIsValid() {
        CompoundTag tag = tagWithStateAndPalettes(0);
        tag.put("palette", paletteOfSize(1));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.validateStructure(tag, null));
        assertTrue(error.getMessage().contains("empty palettes"));
    }

    @Test
    void validatesEntityPositionsAndVanillaBlockPos() {
        CompoundTag valid = tagWithEntity(0.5, 0.5, 0.5, 0, 0, 0);
        assertDoesNotThrow(() -> BuildSnapshot.validateStructure(valid, null));

        CompoundTag outsideBlockPos = tagWithEntity(0.5, 0.5, 0.5, 1, 0, 0);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.validateStructure(outsideBlockPos, null));
        assertTrue(error.getMessage().contains("entity block position"));

        CompoundTag outsideEntityPos = tagWithEntity(1.0, 0.5, 0.5, 0, 0, 0);
        assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.validateStructure(outsideEntityPos, null));
    }

    @Test
    void rejectsNonFiniteEntityPositions() {
        CompoundTag tag = tagWithEntity(Double.POSITIVE_INFINITY, 0.5, 0.5, 0, 0, 0);

        assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.validateStructure(tag, null));
    }

    @Test
    void rejectsOversizedAndOverflowingBlockVolumes() {
        assertDoesNotThrow(() -> BuildSnapshot.validateBlockVolume(
                new Vec3i(WorkspaceLayout.REGION_WIDTH, WorkspaceLayout.REGION_HEIGHT,
                        WorkspaceLayout.REGION_LENGTH)));
        // Task 35: the ceiling is sized for the maximum supported dimensions
        // — the maximum footprint on both horizontal axes over the full
        // dimension height — so the legacy region fits with room to spare
        // and the maximum dimensions themselves are still capturable.
        assertDoesNotThrow(() -> BuildSnapshot.validateBlockVolume(
                new Vec3i(BuildSnapshot.MAX_FOOTPRINT, WorkspaceLayout.REGION_HEIGHT,
                        BuildSnapshot.MAX_FOOTPRINT)));
        // One block beyond the maximum footprint per horizontal axis.
        assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.validateBlockVolume(
                        new Vec3i(BuildSnapshot.MAX_FOOTPRINT + 1, 256, 64)));
        // A volume beyond the maximum even within the footprint ceiling.
        assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.validateBlockVolume(
                        new Vec3i(BuildSnapshot.MAX_FOOTPRINT, 257,
                                BuildSnapshot.MAX_FOOTPRINT)));
        assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.validateBlockVolume(
                        new Vec3i(Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE)));
    }

    @Test
    void rejectsAChunkLoadWhichReturnsNoChunk() {
        ChunkSource source = new ChunkSource() {
            @Override
            public ChunkAccess getChunk(int x, int z, ChunkStatus status, boolean load) {
                return null;
            }

            @Override
            public void tick(BooleanSupplier shouldKeepTicking, boolean tickChunks) {
            }

            @Override
            public String gatherStats() {
                return "test";
            }

            @Override
            public int getLoadedChunksCount() {
                return 0;
            }

            @Override
            public LevelLightEngine getLightEngine() {
                return null;
            }

            @Override
            public BlockGetter getLevel() {
                return null;
            }
        };

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> BuildSnapshot.loadChunk(source, 3, -2));
        assertTrue(error.getMessage().contains("3, -2"));
    }

    @Test
    void writeOmitsAirOnlyRecordsButRetainsBlockEntitiesAndEntities() {
        CompoundTag dense = structureTag(
                new Vec3i(64, 256, 64),
                List.of(stateTag(Blocks.AIR), stateTag(Blocks.STONE)),
                List.of(
                        blockRecord(0, 0, 0, 0, null),
                        blockRecord(1, 0, 0, 1, null),
                        blockRecord(63, 255, 63, 0, blockEntityTag())));
        CompoundTag entity = new CompoundTag();
        entity.put("pos", doubleList(0.5, 0.5, 0.5));
        entity.put("blockPos", intList(0, 0, 0));
        entity.put("nbt", new CompoundTag());
        ListTag entities = new ListTag();
        entities.add(entity);
        dense.put("entities", entities);

        StructureTemplate template = new StructureTemplate();
        template.load(BuiltInRegistries.BLOCK, dense);
        byte[] encoded = BuildSnapshot.write(template);
        CompoundTag sparse = BuildSnapshot.readTag(encoded);

        ListTag blocks = sparse.getList("blocks").orElseThrow();
        assertEquals(2, blocks.size());
        assertEquals(1, sparse.getList("entities").orElseThrow().size());
        assertTrue(sparse.sizeInBytes() <= BuildSnapshot.MAX_NBT_BYTES);
        assertDoesNotThrow(() -> BuildSnapshot.decode(
                encoded, BuiltInRegistries.BLOCK, new Vec3i(64, 256, 64)));
    }

    @Test
    void writeCompactsMultiPaletteStructuresWithoutReindexing() {
        CompoundTag dense = structureTag(
                new Vec3i(2, 1, 1),
                List.of(stateTag(Blocks.AIR), stateTag(Blocks.STONE)),
                List.of(
                        blockRecord(0, 0, 0, 0, null),
                        blockRecord(1, 0, 0, 1, null)));
        dense.remove("palette");
        ListTag palettes = new ListTag();
        palettes.add(paletteOf(stateTag(Blocks.AIR), stateTag(Blocks.STONE)));
        palettes.add(paletteOf(stateTag(Blocks.AIR), stateTag(Blocks.STONE)));
        dense.put("palettes", palettes);

        StructureTemplate template = new StructureTemplate();
        template.load(BuiltInRegistries.BLOCK, dense);
        CompoundTag sparse = BuildSnapshot.readTag(BuildSnapshot.write(template));

        assertEquals(1, sparse.getList("blocks").orElseThrow().size());
        assertEquals(2, sparse.getList("palettes").orElseThrow().size());
        assertDoesNotThrow(() -> BuildSnapshot.decode(
                BuildSnapshot.write(template), BuiltInRegistries.BLOCK, new Vec3i(2, 1, 1)));
    }

    @Test
    void retainsMultiPaletteRecordWhenOnlyOnePaletteContainsABlock() throws IOException {
        CompoundTag dense = structureTag(
                new Vec3i(1, 1, 1),
                List.of(stateTag(Blocks.AIR)),
                List.of(blockRecord(0, 0, 0, 0, null)));
        dense.remove("palette");
        ListTag palettes = new ListTag();
        palettes.add(paletteOf(stateTag(Blocks.AIR)));
        palettes.add(paletteOf(stateTag(Blocks.STONE)));
        dense.put("palettes", palettes);

        StructureTemplate template = new StructureTemplate();
        template.load(BuiltInRegistries.BLOCK, dense);
        byte[] encoded = BuildSnapshot.write(template);
        CompoundTag sparse = BuildSnapshot.readTag(encoded);
        assertEquals(1, sparse.getList("blocks").orElseThrow().size());

        StructureTemplate decoded = BuildSnapshot.decode(encoded, BuiltInRegistries.BLOCK);
        Set<net.minecraft.world.level.block.Block> placedBlocks = new HashSet<>();
        for (int palette = 0; palette < 2; palette++) {
            Map<BlockPos, BlockState> world = new HashMap<>();
            // If compaction incorrectly removed the shared record, this initial
            // block would remain for both palettes instead of becoming air in
            // the first palette and stone in the second.
            world.put(BlockPos.ZERO, Blocks.DIRT.defaultBlockState());
            StructurePlaceSettings settings = new StructurePlaceSettings()
                    .setRandom(fixedRandom(palette))
                    .setKnownShape(true)
                    .setIgnoreEntities(true);
            assertTrue(decoded.placeInWorld(
                    worldLevel(world), BlockPos.ZERO, BlockPos.ZERO, settings,
                    fixedRandom(palette), 3));
            placedBlocks.add(world.get(BlockPos.ZERO).getBlock());
        }
        assertEquals(Set.of(Blocks.AIR, Blocks.STONE), placedBlocks);
    }

    @Test
    void rejectsUnknownBlockInLegacyPaletteInsteadOfTurningItIntoAir() throws IOException {
        CompoundTag tag = structureTag(
                new Vec3i(1, 1, 1),
                List.of(unknownStateTag()),
                List.of(blockRecord(0, 0, 0, 0, null)));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.decode(encode(tag), BuiltInRegistries.BLOCK));
        assertTrue(error.getMessage().contains("unknown block"));
    }

    @Test
    void rejectsMalformedLaterPaletteInsteadOfUsingFirstPalette() throws IOException {
        CompoundTag tag = structureTag(
                new Vec3i(1, 1, 1),
                List.of(stateTag(Blocks.AIR)),
                List.of(blockRecord(0, 0, 0, 0, null)));
        tag.remove("palette");
        ListTag palettes = new ListTag();
        palettes.add(paletteOf(stateTag(Blocks.AIR)));
        palettes.add(paletteOf(unknownStateTag()));
        tag.put("palettes", palettes);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.decode(encode(tag), BuiltInRegistries.BLOCK));
        assertTrue(error.getMessage().contains("unknown block"));
    }

    @Test
    void captureFilterDropsInvalidEntitiesButRetainsBlocks() {
        Level level = entityLevel();
        Vec3i size = new Vec3i(2, 2, 2);
        CompoundTag tag = structureTag(
                size,
                List.of(stateTag(Blocks.STONE)),
                List.of(blockRecord(0, 0, 0, 0, blockEntityTag())));
        ListTag entities = new ListTag();
        entities.add(entityInfo(0.5, 0, 0.5, entityNbt("minecraft:zombie")));
        // This is the top-level record produced for a passenger by
        // StructureTemplate.fillFromWorld: Entity.save returns false and leaves
        // the NBT empty.
        entities.add(entityInfo(0.5, 0, 0.5, new CompoundTag()));
        entities.add(entityInfo(2.0, 0, 0.5, entityNbt("minecraft:zombie")));
        // The position is in the region, but the zombie's bounding box is not.
        entities.add(entityInfo(0.05, 0, 0.5, entityNbt("minecraft:zombie")));
        entities.add(entityInfo(1.95, 0, 0.5, entityNbt("minecraft:zombie")));
        tag.put("entities", entities);

        BuildSnapshot.filterCapturedEntities(level, size, tag);

        assertEquals(1, tag.getList("entities").orElseThrow().size());
        assertEquals("minecraft:zombie", tag.getList("entities").orElseThrow()
                .getCompound(0).orElseThrow().getCompound("nbt").orElseThrow()
                .getString("id").orElseThrow());
        assertEquals(1, tag.getList("blocks").orElseThrow().size());
        assertTrue(tag.getList("blocks").orElseThrow().getCompound(0).orElseThrow()
                .contains("nbt"));
        assertDoesNotThrow(() -> BuildSnapshot.validateStructure(tag, size));
    }

    @Test
    void captureOfUnchangedWorldIsByteIdenticalWhenOnlyEntityRuntimeStateChanges()
            throws IOException {
        // Task 36 (issue #8): status re-captures the workspace and compares
        // the bytes with the last commit.  Entity runtime state which ticks
        // every tick (motion, fire, air, portal cooldown, ...) must not make
        // two captures of an unchanged world differ, or the tree would
        // report uncommitted changes forever.
        BlockPos origin = BlockPos.ZERO;
        Vec3i size = new Vec3i(2, 2, 2);
        RestoreTestWorld world = new RestoreTestWorld();
        // fillFromWorld scans entities with getEntitiesOfClass; emulate the
        // same live-entity scan the getEntities stub already provides.
        doAnswer(invocation -> {
            AABB queryBounds = invocation.getArgument(1);
            Predicate<? super Entity> predicate = invocation.getArgument(2);
            List<Entity> matched = new ArrayList<>();
            for (Entity entity : world.liveEntities) {
                if (predicate.test(entity) && queryBounds.intersects(entity.getBoundingBox())) {
                    matched.add(entity);
                }
            }
            return matched;
        }).when(world.level).getEntitiesOfClass(
                any(Class.class), any(AABB.class), any(Predicate.class));

        Level source = entityLevel();
        EntitySpawnRequest request = new EntitySpawnRequest(EntitySpawnReason.STRUCTURE, true);
        Entity zombie = EntityTypes.ZOMBIE.create(source, request);
        assertNotNull(zombie);
        zombie.setPos(0.5, 0, 0.5);
        world.liveEntities.add(zombie);

        byte[] first = BuildSnapshot.capture(world.level, origin, size);
        // The entity must really be captured, or the test would be vacuous.
        assertEquals(1, BuildSnapshot.readTag(first).getList("entities").orElseThrow().size());

        // Simulate entity ticking without any world change: these are
        // exactly the per-tick runtime state the capture must normalize
        // away (Entity.saveWithoutId writes all four keys verbatim).
        zombie.setDeltaMovement(0.3, -0.08, 0.2);
        zombie.igniteForTicks(100);
        zombie.setAirSupply(120);
        zombie.setPortalCooldown(90);

        byte[] second = BuildSnapshot.capture(world.level, origin, size);
        assertArrayEquals(first, second);

        // The normalized bytes must still restore: the restore's entity
        // validation loads them, and the zombie lands in the destination.
        RestoreTestWorld destination = new RestoreTestWorld();
        BuildSnapshot.restore(destination.level, origin, size, second);
        assertEquals(1, destination.insertedRoots.size());
        assertSame(EntityTypes.ZOMBIE, destination.insertedRoots.get(0).getType());
    }

    @Test
    void normalizeCapturedEntitiesStripsPerTickRuntimeStateRecursively() {
        // Task 36 (issue #8): the per-tick keys of every entity type —
        // Entity.saveWithoutId runtime state, the AgeableMob/ItemEntity/
        // ExperienceOrb age counters, and the AbstractArrow flight counters
        // — are stripped at the root AND inside nested passenger NBT,
        // while everything identifying the build survives.
        CompoundTag riderNbt = new CompoundTag();
        riderNbt.putString("id", "minecraft:item");
        riderNbt.putShort("Age", (short) 3400);
        riderNbt.putShort("life", (short) 120);
        riderNbt.putByte("shake", (byte) 7);
        riderNbt.putDouble("fall_distance", 3.5);
        riderNbt.putString("CustomName", "kept");

        CompoundTag rootNbt = new CompoundTag();
        rootNbt.putString("id", "minecraft:zombie");
        rootNbt.put("Motion", doubleList(0.3, -0.08, 0.2));
        rootNbt.putShort("Fire", (short) 100);
        rootNbt.putBoolean("HasVisualFire", true);
        rootNbt.putShort("Air", (short) 120);
        rootNbt.putBoolean("OnGround", true);
        rootNbt.putInt("PortalCooldown", 90);
        rootNbt.putInt("invulnerable_time", 15);
        rootNbt.putInt("TicksFrozen", 30);
        rootNbt.putInt("Age", -20000);
        rootNbt.putInt("ForcedAge", 10);
        rootNbt.putBoolean("AgeLocked", false);
        rootNbt.putDouble("fall_distance", 1.5);
        rootNbt.putString("UUID", "01020304-0506-0708-090a-0b0c0d0e0f10");
        rootNbt.putDouble("Health", 20.0);
        ListTag passengers = new ListTag();
        passengers.add(riderNbt);
        rootNbt.put("Passengers", passengers);

        CompoundTag tag = new CompoundTag();
        ListTag entities = new ListTag();
        entities.add(entityInfo(0.5, 0, 0.5, rootNbt));
        tag.put("entities", entities);
        // A tag without entity records must pass through untouched.
        BuildSnapshot.normalizeCapturedEntities(new CompoundTag());

        BuildSnapshot.normalizeCapturedEntities(tag);

        CompoundTag normalizedRoot = tag.getList("entities").orElseThrow()
                .getCompound(0).orElseThrow().getCompound("nbt").orElseThrow();
        for (String key : List.of("Motion", "Fire", "HasVisualFire", "Air", "OnGround",
                "PortalCooldown", "invulnerable_time", "TicksFrozen",
                "Age", "ForcedAge", "AgeLocked", "life", "shake", "fall_distance")) {
            assertFalse(normalizedRoot.contains(key), key + " must be normalized away");
        }
        assertEquals("minecraft:zombie", normalizedRoot.getString("id").orElseThrow());
        assertEquals("01020304-0506-0708-090a-0b0c0d0e0f10",
                normalizedRoot.getString("UUID").orElseThrow());
        assertEquals(20.0, normalizedRoot.getDouble("Health").orElseThrow());
        // The passenger tree survives, with its own volatile state stripped.
        ListTag normalizedPassengers = normalizedRoot.getList("Passengers").orElseThrow();
        assertEquals(1, normalizedPassengers.size());
        CompoundTag normalizedRider = normalizedPassengers.getCompound(0).orElseThrow();
        for (String key : List.of("Age", "life", "shake", "fall_distance")) {
            assertFalse(normalizedRider.contains(key),
                    key + " must be normalized away inside passengers");
        }
        assertEquals("minecraft:item", normalizedRider.getString("id").orElseThrow());
        assertEquals("kept", normalizedRider.getString("CustomName").orElseThrow());
    }

    @Test
    void recursiveEntityRoundTripRetainsUuidAndPassenger() {
        Level level = entityLevel();
        EntitySpawnRequest request = new EntitySpawnRequest(EntitySpawnReason.STRUCTURE, true);
        Entity boat = EntityTypes.OAK_BOAT.create(level, request);
        Entity zombie = EntityTypes.ZOMBIE.create(level, request);
        assertNotNull(boat);
        assertNotNull(zombie);
        boat.setPos(1.5, 1, 1.5);
        zombie.setPos(1.5, 1.5, 1.5);
        UUID boatId = UUID.randomUUID();
        UUID zombieId = UUID.randomUUID();
        boat.setUUID(boatId);
        zombie.setUUID(zombieId);
        assertTrue(zombie.startRiding(boat));
        boat.positionRider(zombie);
        double riderYOffset = zombie.getY() - boat.getY();

        CompoundTag rootNbt = saveEntity(boat, level);
        CompoundTag info = entityInfo(1.5, 1, 1.5, rootNbt);
        Vec3i size = new Vec3i(4, 4, 4);
        CompoundTag tag = structureTag(size, List.of(stateTag(Blocks.AIR)), List.of());
        ListTag entities = new ListTag();
        entities.add(info);
        tag.put("entities", entities);
        BuildSnapshot.filterCapturedEntities(level, size, tag);
        assertEquals(1, tag.getList("entities").orElseThrow().size());

        Entity loaded = BuildSnapshot.loadEntity(info, level, new BlockPos(10, 64, 20));
        assertNotNull(loaded);
        assertEquals(boatId, loaded.getUUID());
        assertEquals(1, loaded.getPassengers().size());
        Entity loadedRider = loaded.getPassengers().get(0);
        assertEquals(zombieId, loadedRider.getUUID());
        assertSame(loaded, loadedRider.getVehicle());
        assertEquals(11.5, loaded.getX());
        assertEquals(65.0, loaded.getY());
        assertEquals(21.5, loaded.getZ());
        assertEquals(11.5, loadedRider.getX());
        assertEquals(21.5, loadedRider.getZ());
        assertEquals(loaded.getY() + riderYOffset, loadedRider.getY());
    }

    @Test
    void entityOnlyRestoreInsertsEntitiesWithoutBlockPlacement() throws IOException {
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(2, 2, 2);
        // An entity-only snapshot carries no block records at all, so
        // placement must restore the entity tree without invoking
        // StructureTemplate.placeInWorld or writing a single block.
        CompoundTag tag = structureTag(size, List.of(stateTag(Blocks.AIR)), List.of());
        ListTag entities = new ListTag();
        entities.add(entityInfo(0.5, 0, 0.5, entityNbt("minecraft:zombie")));
        tag.put("entities", entities);
        byte[] snapshot = encode(tag);

        RestoreTestWorld world = new RestoreTestWorld();
        BuildSnapshot.restore(world.level, origin, size, snapshot);

        // One recursive insertion call for the single root; the entity is
        // registered under its constructor-assigned id and the level
        // resolves it back.
        assertEquals(1, world.insertedRoots.size());
        Entity restored = world.insertedRoots.get(0);
        assertSame(EntityTypes.ZOMBIE, restored.getType());
        assertFalse(restored.isRemoved());
        assertEquals(restored, world.level.getEntity(restored.getId()));
        assertEquals(1, world.registeredEntities.size());
        // Nothing block-side happened: the region stayed empty and no write
        // of any kind was issued, which a placeInWorld pass would have done.
        assertTrue(world.blocks.isEmpty());
        assertTrue(world.blockEntities.isEmpty());
        verify(world.level, never())
                .setBlock(any(BlockPos.class), any(BlockState.class), anyInt(), anyInt());
        verify(world.level, never())
                .setBlock(any(BlockPos.class), any(BlockState.class), anyInt());
    }

    @Test
    void nestedPassengerTreeSurvivesRestoreWithUuidsPositionsAndAttachmentOrder() throws IOException {
        // Source geometry: a zombie riding an oak boat with a second zombie
        // riding the first zombie.  The chicken type cannot be constructed
        // here because its synched data needs a datapack-populated sound
        // variant registry; a zombie rider exercises the same nested tree.
        Level sourceLevel = entityLevel();
        EntitySpawnRequest request = new EntitySpawnRequest(EntitySpawnReason.STRUCTURE, true);
        Entity boat = EntityTypes.OAK_BOAT.create(sourceLevel, request);
        Entity zombie = EntityTypes.ZOMBIE.create(sourceLevel, request);
        Entity rider = EntityTypes.ZOMBIE.create(sourceLevel, request);
        assertNotNull(boat);
        assertNotNull(zombie);
        assertNotNull(rider);
        boat.setPos(1.5, 1, 1.5);
        zombie.setPos(1.5, 1.5, 1.5);
        rider.setPos(1.5, 2.5, 1.5);
        UUID boatId = UUID.randomUUID();
        UUID zombieId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        boat.setUUID(boatId);
        zombie.setUUID(zombieId);
        rider.setUUID(riderId);
        assertTrue(zombie.startRiding(boat));
        assertTrue(rider.startRiding(zombie));
        boat.positionRider(zombie);
        zombie.positionRider(rider);
        double zombieXOffset = zombie.getX() - boat.getX();
        double zombieYOffset = zombie.getY() - boat.getY();
        double zombieZOffset = zombie.getZ() - boat.getZ();
        double riderXOffset = rider.getX() - zombie.getX();
        double riderYOffset = rider.getY() - zombie.getY();
        double riderZOffset = rider.getZ() - zombie.getZ();

        CompoundTag rootNbt = saveEntity(boat, sourceLevel);
        CompoundTag info = entityInfo(1.5, 1, 1.5, rootNbt);
        Vec3i size = new Vec3i(8, 8, 8);
        CompoundTag tag = structureTag(size, List.of(stateTag(Blocks.AIR)), List.of());
        ListTag entities = new ListTag();
        entities.add(info);
        tag.put("entities", entities);
        BuildSnapshot.filterCapturedEntities(sourceLevel, size, tag);
        // The filter must retain the whole tree as a single root record.
        assertEquals(1, tag.getList("entities").orElseThrow().size());
        byte[] snapshot = encode(tag);

        BlockPos origin = new BlockPos(10, 64, 20);
        RestoreTestWorld destination = new RestoreTestWorld();
        BuildSnapshot.restore(destination.level, origin, size, snapshot);

        // One recursive insertion for the whole tree, not one call per member.
        assertEquals(1, destination.insertedRoots.size());
        Entity restoredBoat = destination.insertedRoots.get(0);
        assertEquals(boatId, restoredBoat.getUUID());
        // The root sits at destination origin + its relative position.
        assertEquals(11.5, restoredBoat.getX());
        assertEquals(65.0, restoredBoat.getY());
        assertEquals(21.5, restoredBoat.getZ());

        // Attachment order and UUIDs survive the whole nested tree.
        assertEquals(1, restoredBoat.getPassengers().size());
        Entity restoredZombie = restoredBoat.getPassengers().get(0);
        assertEquals(zombieId, restoredZombie.getUUID());
        assertSame(restoredBoat, restoredZombie.getVehicle());
        assertEquals(1, restoredZombie.getPassengers().size());
        Entity restoredRider = restoredZombie.getPassengers().get(0);
        assertEquals(riderId, restoredRider.getUUID());
        assertSame(restoredZombie, restoredRider.getVehicle());
        assertTrue(restoredRider.getPassengers().isEmpty());

        // Every member kept its source attachment offset after the region
        // origin translation.
        assertEquals(restoredBoat.getX() + zombieXOffset, restoredZombie.getX());
        assertEquals(restoredBoat.getY() + zombieYOffset, restoredZombie.getY());
        assertEquals(restoredBoat.getZ() + zombieZOffset, restoredZombie.getZ());
        assertEquals(restoredZombie.getX() + riderXOffset, restoredRider.getX());
        assertEquals(restoredZombie.getY() + riderYOffset, restoredRider.getY());
        assertEquals(restoredZombie.getZ() + riderZOffset, restoredRider.getZ());

        // Every member of the tree is registered under its constructor-
        // assigned id and resolves through the level; none was discarded.
        assertEquals(3, destination.registeredEntities.size());
        assertEquals(restoredBoat, destination.level.getEntity(restoredBoat.getId()));
        assertEquals(restoredZombie, destination.level.getEntity(restoredZombie.getId()));
        assertEquals(restoredRider, destination.level.getEntity(restoredRider.getId()));
        assertFalse(restoredBoat.isRemoved());
        assertFalse(restoredZombie.isRemoved());
        assertFalse(restoredRider.isRemoved());
    }

    @Test
    void failedEntityInsertionTriggersRollback() throws IOException {
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(4, 4, 4);

        // Build a boat+zombie tree once; both scenarios below restore it into
        // a destination which already holds a dirt block, so a successful
        // rollback is observable.
        Level sourceLevel = entityLevel();
        EntitySpawnRequest request = new EntitySpawnRequest(EntitySpawnReason.STRUCTURE, true);
        Entity boat = EntityTypes.OAK_BOAT.create(sourceLevel, request);
        Entity zombie = EntityTypes.ZOMBIE.create(sourceLevel, request);
        assertNotNull(boat);
        assertNotNull(zombie);
        boat.setPos(1.5, 1, 1.5);
        zombie.setPos(1.5, 1.5, 1.5);
        UUID boatId = UUID.randomUUID();
        UUID zombieId = UUID.randomUUID();
        boat.setUUID(boatId);
        zombie.setUUID(zombieId);
        assertTrue(zombie.startRiding(boat));
        boat.positionRider(zombie);
        CompoundTag info = entityInfo(1.5, 1, 1.5, saveEntity(boat, sourceLevel));
        CompoundTag tag = structureTag(size, List.of(stateTag(Blocks.AIR)), List.of());
        ListTag entities = new ListTag();
        entities.add(info);
        tag.put("entities", entities);
        byte[] snapshot = encode(tag);

        // Vanilla's addFreshEntityWithPassengers ignores each individual
        // failure, so a world which accepts the root but silently drops the
        // rider still reports success.  The restore's per-member
        // verification must catch the partial insertion and roll back.
        RestoreTestWorld partial = new RestoreTestWorld();
        partial.blocks.put(origin, Blocks.DIRT.defaultBlockState());
        partial.dropPassengerInsertions = true;
        IllegalStateException partialError = assertThrows(IllegalStateException.class,
                () -> BuildSnapshot.restore(partial.level, origin, size, snapshot));
        assertTrue(partialError.getMessage().contains("not completely restored"));
        assertTrue(partialError.getMessage().contains(zombieId.toString()));
        assertEquals(0, partialError.getSuppressed().length);
        // The rollback restored the pre-restore block from the backup.
        assertEquals(Blocks.DIRT.defaultBlockState(), partial.blocks.get(origin));
        // The emulated level registered only the root: proof that the
        // insertion really was partial and the restore detected it.
        assertEquals(1, partial.insertedRoots.size());
        assertEquals(1, partial.registeredEntities.size());

        // A UUID collision refuses the whole tree before anything registers;
        // the restore must still throw into the rollback path.
        RestoreTestWorld collision = new RestoreTestWorld();
        collision.blocks.put(origin, Blocks.DIRT.defaultBlockState());
        collision.loadedEntityUuids.add(zombieId);
        IllegalStateException collisionError = assertThrows(IllegalStateException.class,
                () -> BuildSnapshot.restore(collision.level, origin, size, snapshot));
        assertTrue(collisionError.getMessage().contains("UUID may already be present"));
        assertEquals(0, collisionError.getSuppressed().length);
        assertTrue(collision.registeredEntities.isEmpty());
        assertEquals(Blocks.DIRT.defaultBlockState(), collision.blocks.get(origin));
    }

    @Test
    void duplicateEntityUuidsInIncomingSnapshotRejectedBeforeAnyWorldWrite() throws IOException {
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(4, 4, 4);
        UUID sharedId = UUID.randomUUID();

        // Two independent root records which serialize the same UUID.  A real
        // capture never produces this, but hostile input can, and insertion
        // would refuse (or silently drop) the second tree only after the
        // region had already been cleared.
        Level sourceLevel = entityLevel();
        EntitySpawnRequest request = new EntitySpawnRequest(EntitySpawnReason.STRUCTURE, true);
        Entity first = EntityTypes.ZOMBIE.create(sourceLevel, request);
        Entity second = EntityTypes.ZOMBIE.create(sourceLevel, request);
        assertNotNull(first);
        assertNotNull(second);
        first.setUUID(sharedId);
        second.setUUID(sharedId);
        first.setPos(1.5, 1, 1.5);
        second.setPos(2.5, 1, 1.5);

        CompoundTag tag = structureTag(size, List.of(stateTag(Blocks.AIR)), List.of());
        ListTag entities = new ListTag();
        entities.add(entityInfo(1.5, 1, 1.5, saveEntity(first, sourceLevel)));
        entities.add(entityInfo(2.5, 1, 1.5, saveEntity(second, sourceLevel)));
        tag.put("entities", entities);
        byte[] snapshot = encode(tag);

        RestoreTestWorld world = new RestoreTestWorld();
        world.blocks.put(origin, Blocks.DIRT.defaultBlockState());

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.restore(world.level, origin, size, snapshot));
        assertTrue(error.getMessage().contains("duplicate entity UUID"));
        // The destination was never touched: no clear, no insertion, no write.
        assertEquals(Map.of(origin, Blocks.DIRT.defaultBlockState()), world.blocks);
        assertTrue(world.insertedRoots.isEmpty());
        assertTrue(world.registeredEntities.isEmpty());
        verify(world.level, never())
                .setBlock(any(BlockPos.class), any(BlockState.class), anyInt(), anyInt());
    }

    @Test
    void uuidCollisionWithNonDiscardedLiveEntityRejectedBeforeClearing() throws IOException {
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(4, 4, 4);
        UUID collisionId = UUID.randomUUID();

        RestoreTestWorld world = new RestoreTestWorld();
        world.blocks.put(origin, Blocks.DIRT.defaultBlockState());

        Level creationLevel = entityLevel();
        EntitySpawnRequest request = new EntitySpawnRequest(EntitySpawnReason.STRUCTURE, true);
        // A live entity far outside the region.  Clearing never discards it,
        // so a snapshot entity reusing its UUID would be refused at insertion
        // only after the destination had already been cleared and rolled back.
        Entity liveOutsider = EntityTypes.ZOMBIE.create(creationLevel, request);
        assertNotNull(liveOutsider);
        liveOutsider.setUUID(collisionId);
        liveOutsider.setPos(1000, 64, 1000);
        world.liveEntities.add(liveOutsider);

        // The incoming snapshot reuses the outsider's UUID but sits inside.
        Entity snapshotEntity = EntityTypes.ZOMBIE.create(creationLevel, request);
        assertNotNull(snapshotEntity);
        snapshotEntity.setUUID(collisionId);
        snapshotEntity.setPos(1.5, 1, 1.5);
        CompoundTag tag = structureTag(size, List.of(stateTag(Blocks.AIR)), List.of());
        ListTag entities = new ListTag();
        entities.add(entityInfo(1.5, 1, 1.5, saveEntity(snapshotEntity, creationLevel)));
        tag.put("entities", entities);
        byte[] snapshot = encode(tag);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> BuildSnapshot.restore(world.level, origin, size, snapshot));
        assertTrue(error.getMessage().contains("will not discard"));
        // The destination was never cleared or written, and the live entity
        // survives: the doomed restore is refused before any destructive work.
        assertEquals(Map.of(origin, Blocks.DIRT.defaultBlockState()), world.blocks);
        assertTrue(world.insertedRoots.isEmpty());
        assertTrue(world.registeredEntities.isEmpty());
        assertFalse(liveOutsider.isRemoved());
    }

    @Test
    void clearRegionRefusesToBreakTreeWithPassengerInsideAndVehicleOutside() {
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(2, 2, 2);
        RestoreTestWorld world = new RestoreTestWorld();
        world.blocks.put(origin, Blocks.DIRT.defaultBlockState());

        Level creationLevel = entityLevel();
        EntitySpawnRequest request = new EntitySpawnRequest(EntitySpawnReason.STRUCTURE, true);
        Entity boat = EntityTypes.OAK_BOAT.create(creationLevel, request);
        Entity zombie = EntityTypes.ZOMBIE.create(creationLevel, request);
        assertNotNull(boat);
        assertNotNull(zombie);
        // The vehicle sits outside the region while its rider sits inside.
        // Discarding only the queried inside member would orphan the outside
        // vehicle, so the clear must refuse.  The positions straddle the
        // boundary; the ride link, not physical proximity, is what the
        // boundary check inspects.
        boat.setPos(100, 64, 100);
        zombie.setPos(1.5, 65, 1.5);
        assertTrue(zombie.startRiding(boat));
        world.liveEntities.add(boat);
        world.liveEntities.add(zombie);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> BuildSnapshot.clearRegion(world.level, origin, size));
        assertTrue(error.getMessage().contains("boundary"));
        // The whole tree is left intact and the region is untouched.
        assertFalse(boat.isRemoved());
        assertFalse(zombie.isRemoved());
        assertEquals(Map.of(origin, Blocks.DIRT.defaultBlockState()), world.blocks);
    }

    @Test
    void clearRegionRefusesToBreakTreeWithVehicleInsideAndPassengerOutside() {
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(2, 2, 2);
        RestoreTestWorld world = new RestoreTestWorld();
        world.blocks.put(origin, Blocks.DIRT.defaultBlockState());

        Level creationLevel = entityLevel();
        EntitySpawnRequest request = new EntitySpawnRequest(EntitySpawnReason.STRUCTURE, true);
        Entity boat = EntityTypes.OAK_BOAT.create(creationLevel, request);
        Entity zombie = EntityTypes.ZOMBIE.create(creationLevel, request);
        assertNotNull(boat);
        assertNotNull(zombie);
        // The mirror case: the vehicle sits inside while its rider sits outside.
        boat.setPos(1.5, 64, 1.5);
        zombie.setPos(100, 65, 100);
        assertTrue(zombie.startRiding(boat));
        world.liveEntities.add(boat);
        world.liveEntities.add(zombie);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> BuildSnapshot.clearRegion(world.level, origin, size));
        assertTrue(error.getMessage().contains("boundary"));
        assertFalse(boat.isRemoved());
        assertFalse(zombie.isRemoved());
        assertEquals(Map.of(origin, Blocks.DIRT.defaultBlockState()), world.blocks);
    }

    @Test
    void clearRegionDiscardsCompleteEntityTreeEntirelyInsideRegion() {
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(4, 4, 4);
        RestoreTestWorld world = new RestoreTestWorld();
        world.blocks.put(origin, Blocks.DIRT.defaultBlockState());

        Level creationLevel = entityLevel();
        EntitySpawnRequest request = new EntitySpawnRequest(EntitySpawnReason.STRUCTURE, true);
        Entity boat = EntityTypes.OAK_BOAT.create(creationLevel, request);
        Entity zombie = EntityTypes.ZOMBIE.create(creationLevel, request);
        assertNotNull(boat);
        assertNotNull(zombie);
        // A complete tree fully inside the region: every member is discarded
        // by the clear, so nothing is broken and the clear proceeds.
        boat.setPos(1.5, 64, 1.5);
        zombie.setPos(1.5, 65, 1.5);
        assertTrue(zombie.startRiding(boat));
        boat.positionRider(zombie);
        world.liveEntities.add(boat);
        world.liveEntities.add(zombie);

        BuildSnapshot.clearRegion(world.level, origin, size);

        assertTrue(boat.isRemoved());
        assertTrue(zombie.isRemoved());
        // The block was cleared to exact vanilla air.
        assertTrue(BuildSnapshot.isExactVanillaAir(world.blocks.get(origin)));
    }

    @Test
    void clearRegionSweepsSideEffectEntitiesSpawnedByBlockWrites() {
        // GitHub issue #5: a block write can spawn entities as a vanilla
        // side effect — removing a support block makes the redstone wire
        // above it drop its item synchronously through neighbor updates,
        // for example. Those spawns happen after the entity sweep which
        // precedes the writes, so the clear sweeps side-effect debris after
        // its writes and the region is left empty of non-player entities.
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(4, 4, 4);
        RestoreTestWorld world = new RestoreTestWorld();
        world.blocks.put(origin, Blocks.DIRT.defaultBlockState());

        Level creationLevel = entityLevel();
        bindItemComponents(Items.REDSTONE);
        ItemEntity debris = new ItemEntity(
                creationLevel, 1.5, 64.5, 1.5, new ItemStack(Items.REDSTONE));
        assertFalse(debris.isRemoved());
        // Emulate the drop: the air write which removes the support block
        // spawns the item entity into the level after the pre-write sweep.
        world.onBlockWrite = (pos, state) -> {
            if (pos.equals(origin) && state.isAir()) {
                world.liveEntities.add(debris);
            }
        };

        BuildSnapshot.clearRegion(world.level, origin, size);

        // The side-effect debris spawned by the block write was swept.
        assertTrue(debris.isRemoved());
        assertTrue(BuildSnapshot.isExactVanillaAir(world.blocks.get(origin)));
    }

    @Test
    void restoreSweepsSideEffectDebrisAndKeepsSnapshotEntities() throws IOException {
        // GitHub issue #5: the placement writes of a restore can spawn
        // side-effect entities too. The restore sweeps them once the
        // destination state is in place, while the snapshot's own entities —
        // which it deliberately places — survive the sweep.
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(4, 4, 4);

        Level creationLevel = entityLevel();
        EntitySpawnRequest request = new EntitySpawnRequest(EntitySpawnReason.STRUCTURE, true);
        Entity snapshotZombie = EntityTypes.ZOMBIE.create(creationLevel, request);
        assertNotNull(snapshotZombie);
        UUID zombieId = UUID.randomUUID();
        snapshotZombie.setUUID(zombieId);
        snapshotZombie.setPos(1.5, 1, 1.5);

        CompoundTag tag = structureTag(size,
                List.of(stateTag(Blocks.STONE)),
                List.of(blockRecord(0, 0, 0, 0, null)));
        ListTag entities = new ListTag();
        entities.add(entityInfo(1.5, 1, 1.5, saveEntity(snapshotZombie, creationLevel)));
        tag.put("entities", entities);
        byte[] snapshot = encode(tag);

        RestoreTestWorld world = new RestoreTestWorld();
        bindItemComponents(Items.REDSTONE);
        ItemEntity debris = new ItemEntity(
                creationLevel, 2.5, 65, 2.5, new ItemStack(Items.REDSTONE));
        assertFalse(debris.isRemoved());
        // Emulate a side-effect spawn of the placement write: the stone
        // placement triggers a vanilla side effect which drops an item.
        world.onBlockWrite = (pos, state) -> {
            if (state.is(Blocks.STONE)) {
                world.liveEntities.add(debris);
            }
        };

        BuildSnapshot.restore(world.level, origin, size, snapshot);

        // The snapshot's entity was deliberately placed and survived the
        // post-restore sweep with its UUID intact.
        assertEquals(1, world.insertedRoots.size());
        Entity restored = world.insertedRoots.get(0);
        assertEquals(zombieId, restored.getUUID());
        assertFalse(restored.isRemoved());
        // The side-effect debris spawned by the placement write was swept.
        assertTrue(debris.isRemoved());
        assertEquals(Blocks.STONE.defaultBlockState(), world.blocks.get(origin));
    }

    @Test
    void rollbackSweepKeepsBackupEntitiesAndDiscardsSideEffectDebris() throws IOException {
        // GitHub issue #5: the rollback writes of a failed restore can spawn
        // side-effect entities too. The rollback sweeps them with the
        // backup's entity UUIDs as the expected set, so the backed-up
        // entities which it deliberately re-places survive while the debris
        // does not.
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(4, 4, 4);

        Level creationLevel = entityLevel();
        EntitySpawnRequest request = new EntitySpawnRequest(EntitySpawnReason.STRUCTURE, true);
        Entity backupZombie = EntityTypes.ZOMBIE.create(creationLevel, request);
        assertNotNull(backupZombie);
        UUID zombieId = UUID.randomUUID();
        backupZombie.setUUID(zombieId);
        backupZombie.setPos(2.5, 65, 2.5);

        RestoreTestWorld world = new RestoreTestWorld();
        BlockPos backupBlock = new BlockPos(1, 64, 1);
        world.blocks.put(backupBlock, Blocks.DIRT.defaultBlockState());
        world.liveEntities.add(backupZombie);
        // The backup capture scans entities with getEntitiesOfClass; emulate
        // the same live-entity scan the getEntities stub already provides so
        // the backup really contains the zombie.
        doAnswer(invocation -> {
            AABB queryBounds = invocation.getArgument(1);
            Predicate<? super Entity> predicate = invocation.getArgument(2);
            List<Entity> matched = new ArrayList<>();
            for (Entity entity : world.liveEntities) {
                if (predicate.test(entity) && queryBounds.intersects(entity.getBoundingBox())) {
                    matched.add(entity);
                }
            }
            return matched;
        }).when(world.level).getEntitiesOfClass(
                any(Class.class), any(AABB.class), any(Predicate.class));

        // A placement write which the world rejects fails the post-placement
        // verification and triggers the rollback. The position is air in the
        // world, so the clear never writes there and the rejection only hits
        // the placement.
        BlockPos rejectedPlacement = new BlockPos(2, 64, 2);
        world.rejectedWrites.add(rejectedPlacement);
        CompoundTag tag = structureTag(size,
                List.of(stateTag(Blocks.STONE)),
                List.of(blockRecord(2, 0, 2, 0, null)));
        byte[] snapshot = encode(tag);

        bindItemComponents(Items.REDSTONE);
        ItemEntity debris = new ItemEntity(
                creationLevel, 3.5, 65, 3.5, new ItemStack(Items.REDSTONE));
        assertFalse(debris.isRemoved());
        // Emulate a side-effect spawn of the rollback's placement write: the
        // backup's dirt placement triggers a vanilla side effect which drops
        // an item.
        world.onBlockWrite = (pos, state) -> {
            if (state.is(Blocks.DIRT)) {
                world.liveEntities.add(debris);
            }
        };

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> BuildSnapshot.restore(world.level, origin, size, snapshot));
        assertTrue(error.getMessage().contains("does not match its serialized record"));
        // The rollback itself succeeded, so no failure is suppressed.
        assertEquals(0, error.getSuppressed().length);

        // The failed restore's clear discarded the pre-restore zombie; the
        // rollback re-placed it from the backup with its UUID, and the
        // rollback sweep kept it because the backup's UUID set marks it as
        // deliberately re-placed.
        assertTrue(backupZombie.isRemoved());
        assertEquals(1, world.insertedRoots.size());
        Entity restored = world.insertedRoots.get(0);
        assertEquals(zombieId, restored.getUUID());
        assertFalse(restored.isRemoved());
        // The side-effect debris spawned by the rollback's writes was swept.
        assertTrue(debris.isRemoved());
        // The backup's block is back; the rejected placement never landed.
        assertEquals(Blocks.DIRT.defaultBlockState(), world.blocks.get(backupBlock));
        assertTrue(world.blocks.get(rejectedPlacement) == null
                || world.blocks.get(rejectedPlacement).isAir());
    }

    @Test
    void validationFailureLeavesDestinationUntouched() throws IOException {
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(2, 2, 2);

        // A state index which no palette supplies is rejected during parse,
        // before the destination is cleared.
        RestoreTestWorld badIndex = new RestoreTestWorld();
        badIndex.blocks.put(origin, Blocks.DIRT.defaultBlockState());
        CompoundTag outOfRange = structureTag(size,
                List.of(stateTag(Blocks.STONE)),
                List.of(blockRecord(0, 0, 0, 1, null)));
        IllegalArgumentException indexError = assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.restore(badIndex.level, origin, size, encode(outOfRange)));
        assertTrue(indexError.getMessage().contains("palette index"));
        assertEquals(Map.of(origin, Blocks.DIRT.defaultBlockState()), badIndex.blocks);
        verify(badIndex.level, never())
                .setBlock(any(BlockPos.class), any(BlockState.class), anyInt(), anyInt());

        // Task 35: a snapshot is restored at its RECORDED size, so a
        // different recorded size is no longer a mismatch — but a recorded
        // extent beyond the ceilings is still rejected before any write.
        RestoreTestWorld beyondCeiling = new RestoreTestWorld();
        beyondCeiling.blocks.put(origin, Blocks.DIRT.defaultBlockState());
        CompoundTag oversized = structureTag(new Vec3i(BuildSnapshot.MAX_FOOTPRINT + 1, 2, 2),
                List.of(stateTag(Blocks.STONE)),
                List.of(blockRecord(0, 0, 0, 0, null)));
        IllegalArgumentException sizeError = assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.restore(beyondCeiling.level, origin, size,
                        encode(oversized)));
        assertTrue(sizeError.getMessage().contains("exceeds the maximum footprint"),
                sizeError.getMessage());
        assertEquals(Map.of(origin, Blocks.DIRT.defaultBlockState()), beyondCeiling.blocks);
        verify(beyondCeiling.level, never())
                .setBlock(any(BlockPos.class), any(BlockState.class), anyInt(), anyInt());

        // A block-entity payload on a state which cannot host one is
        // rejected by the block-entity preflight, still before any write.
        RestoreTestWorld badEntity = new RestoreTestWorld();
        badEntity.blocks.put(origin, Blocks.DIRT.defaultBlockState());
        CompoundTag entityOnStone = structureTag(size,
                List.of(stateTag(Blocks.STONE)),
                List.of(blockRecord(0, 0, 0, 0, blockEntityTag())));
        IllegalArgumentException entityError = assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.restore(badEntity.level, origin, size, encode(entityOnStone)));
        assertTrue(entityError.getMessage().contains("cannot register a block entity"));
        assertEquals(Map.of(origin, Blocks.DIRT.defaultBlockState()), badEntity.blocks);
        verify(badEntity.level, never())
                .setBlock(any(BlockPos.class), any(BlockState.class), anyInt(), anyInt());
    }

    @Test
    void restoresASnapshotAtItsRecordedSizeDifferentFromTheDestinationRegion()
            throws IOException {
        // Task 35: a restore places a snapshot at its RECORDED size, so an
        // older commit, release, or export of a different recorded size stays
        // loadable after the repository's bounds changed.  The snapshot below
        // records 3 × 2 × 2 while the destination region is 2 × 2 × 2: the
        // recorded extent — not the destination region — is what every world
        // operation changes, and it is placed at the region origin.
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i destinationSize = new Vec3i(2, 2, 2);
        Vec3i recordedSize = new Vec3i(3, 2, 2);
        byte[] snapshot = encode(structureTag(recordedSize,
                List.of(stateTag(Blocks.STONE)),
                List.of(blockRecord(0, 0, 0, 0, null),
                        blockRecord(2, 1, 1, 0, null))));

        RestoreTestWorld world = new RestoreTestWorld();
        // Pre-existing content inside the recorded extent but outside the
        // destination region: its clearing proves the clear used the
        // recorded extent.
        world.blocks.put(origin.offset(2, 0, 0), Blocks.DIRT.defaultBlockState());

        BuildSnapshot.restore(world.level, origin, destinationSize, snapshot);

        assertEquals(Blocks.STONE.defaultBlockState(), world.blocks.get(origin));
        // The record at (2, 1, 1) lies outside the destination region but
        // inside the recorded extent, so its placement proves the placement
        // used the recorded extent.
        assertEquals(Blocks.STONE.defaultBlockState(), world.blocks.get(origin.offset(2, 1, 1)));
        // The pre-existing block inside the recorded extent was cleared to
        // air, and nothing beyond the recorded extent was touched.
        assertTrue(world.blocks.get(origin.offset(2, 0, 0)).isAir());
        assertEquals(3, world.blocks.size());
    }

    @Test
    void failedPlacementWriteTriggersRollback() throws IOException {
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(2, 2, 2);
        byte[] snapshot = encode(structureTag(size,
                List.of(stateTag(Blocks.STONE)),
                List.of(blockRecord(0, 0, 0, 0, null))));

        // Vanilla's placeInWorld discards individual setBlock failures and
        // still reports success, so a rejected write must be caught by the
        // post-placement record verification and roll the restore back.
        RestoreTestWorld rejected = new RestoreTestWorld();
        rejected.rejectedWrites.add(origin);
        IllegalStateException rejectedError = assertThrows(IllegalStateException.class,
                () -> BuildSnapshot.restore(rejected.level, origin, size, snapshot));
        assertTrue(rejectedError.getMessage().contains("does not match its serialized record"));
        assertEquals(0, rejectedError.getSuppressed().length);
        assertTrue(rejected.blocks.isEmpty());
        assertTrue(rejected.blockEntities.isEmpty());

        // A write which claims success but changes nothing is detected the
        // same way, because verification compares against the world.
        RestoreTestWorld silent = new RestoreTestWorld();
        silent.silentWrites.add(origin);
        IllegalStateException silentError = assertThrows(IllegalStateException.class,
                () -> BuildSnapshot.restore(silent.level, origin, size, snapshot));
        assertTrue(silentError.getMessage().contains("does not match its serialized record"));
        assertEquals(0, silentError.getSuppressed().length);
        assertTrue(silent.blocks.isEmpty());
        assertTrue(silent.blockEntities.isEmpty());
    }

    @Test
    void clearFailureKeepsRollbackFailureVisible() throws IOException {
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(2, 2, 2);
        RestoreTestWorld world = new RestoreTestWorld();
        world.blocks.put(origin, Blocks.DIRT.defaultBlockState());
        world.rejectedWrites.add(origin);
        byte[] snapshot = encode(structureTag(size,
                List.of(stateTag(Blocks.STONE)),
                List.of(blockRecord(0, 0, 0, 0, null))));

        // The clear fails partway through; the backup restore fails the same
        // way.  The original failure must survive and the rollback failure
        // must remain visible as a suppressed exception.
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> BuildSnapshot.restore(world.level, origin, size, snapshot));
        assertTrue(error.getMessage().contains("Could not clear workspace block"));
        assertEquals(1, error.getSuppressed().length);
        assertTrue(error.getSuppressed()[0].getMessage().contains("Could not clear workspace block"));
        // No write ever succeeded, so the destination is untouched.
        assertEquals(Map.of(origin, Blocks.DIRT.defaultBlockState()), world.blocks);
    }

    @Test
    void restorePlacesEverySerializedRecordIncludingBlockEntities() throws IOException {
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(2, 2, 2);
        RestoreTestWorld world = new RestoreTestWorld();
        world.blocks.put(new BlockPos(1, 64, 0), Blocks.DIRT.defaultBlockState());
        byte[] snapshot = encode(structureTag(size,
                List.of(stateTag(Blocks.STONE), stateTag(Blocks.CHEST)),
                List.of(
                        blockRecord(0, 0, 0, 0, null),
                        blockRecord(1, 0, 0, 1, blockEntityTag()))));

        BuildSnapshot.restore(world.level, origin, size, snapshot);

        assertEquals(Blocks.STONE.defaultBlockState(), world.blocks.get(origin));
        assertEquals(Blocks.CHEST.defaultBlockState(), world.blocks.get(new BlockPos(1, 64, 0)));
        BlockEntity blockEntity = world.blockEntities.get(new BlockPos(1, 64, 0));
        assertNotNull(blockEntity);
        assertEquals(Blocks.CHEST, blockEntity.getBlockState().getBlock());
    }

    @Test
    void chestRoundTripRetainsContentsWhenVanillaPlacementLoadedThePayload() throws IOException {
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(2, 2, 2);
        RestoreTestWorld world = new RestoreTestWorld(true);
        BlockState chestState = Blocks.CHEST.defaultBlockState();
        world.blocks.put(origin, chestState);
        bindItemComponents(Items.DIAMOND);
        BlockEntity chest = ((EntityBlock) Blocks.CHEST).newBlockEntity(origin, chestState);
        assertNotNull(chest);
        ((Container) chest).setItem(0, new ItemStack(Items.DIAMOND, 3));
        world.blockEntities.put(origin, chest);

        byte[] snapshot = BuildSnapshot.capture(world.level, origin, size);

        BuildSnapshot.restore(world.level, origin, size, snapshot);

        BlockEntity restored = world.blockEntities.get(origin);
        assertNotNull(restored);
        assertEquals(Blocks.CHEST, restored.getBlockState().getBlock());
        Container container = (Container) restored;
        assertTrue(container.getItem(0).is(Items.DIAMOND));
        assertEquals(3, container.getItem(0).getCount());
        // Vanilla placement auto-creates the entity for the landed host state
        // and loads the payload into it exactly once; the restore must verify
        // that registration instead of loading the payload a second time.
        verify(restored, times(1)).loadWithComponents(any(ValueInput.class));
    }

    @Test
    void chestRoundTripRetainsContentsWhenRestorePerformsTheSingleLoad() throws IOException {
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(2, 2, 2);
        RestoreTestWorld source = new RestoreTestWorld();
        BlockState chestState = Blocks.CHEST.defaultBlockState();
        source.blocks.put(origin, chestState);
        bindItemComponents(Items.STICK);
        BlockEntity chest = ((EntityBlock) Blocks.CHEST).newBlockEntity(origin, chestState);
        assertNotNull(chest);
        ((Container) chest).setItem(0, new ItemStack(Items.STICK, 5));
        source.blockEntities.put(origin, chest);

        byte[] snapshot = BuildSnapshot.capture(source.level, origin, size);

        // Without the auto-created-entity emulation, vanilla placement finds no
        // entity to load into and the restore performs the single verified
        // custom load instead.
        RestoreTestWorld destination = new RestoreTestWorld();
        BuildSnapshot.restore(destination.level, origin, size, snapshot);

        BlockEntity restored = destination.blockEntities.get(origin);
        assertNotNull(restored);
        assertEquals(Blocks.CHEST, restored.getBlockState().getBlock());
        Container container = (Container) restored;
        assertTrue(container.getItem(0).is(Items.STICK));
        assertEquals(5, container.getItem(0).getCount());
    }

    @Test
    void captureRejectsBlockEntityOnStateThatCannotHostIt() {
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(2, 2, 2);
        RestoreTestWorld world = new RestoreTestWorld();
        // The position holds the default air state; no restore could re-place
        // an entity there, so capture must fail with an actionable error.
        BlockEntity stray = ((EntityBlock) Blocks.CHEST).newBlockEntity(
                origin, Blocks.CHEST.defaultBlockState());
        world.blockEntities.put(origin, stray);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> BuildSnapshot.capture(world.level, origin, size));
        assertTrue(error.getMessage().contains("cannot host a block entity"));
        assertTrue(error.getMessage().contains(origin.toShortString()));
    }

    @Test
    void captureRejectsBlockEntityWhoseTypeIsInvalidForItsState() {
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(2, 2, 2);
        RestoreTestWorld world = new RestoreTestWorld();
        world.blocks.put(origin, Blocks.CHEST.defaultBlockState());
        // A furnace entity cannot be valid for a chest state; every restore
        // would reject such a record, so capture must fail instead of
        // emitting it.
        BlockEntity wrongType = ((EntityBlock) Blocks.FURNACE).newBlockEntity(
                origin, Blocks.FURNACE.defaultBlockState());
        world.blockEntities.put(origin, wrongType);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> BuildSnapshot.capture(world.level, origin, size));
        assertTrue(error.getMessage().contains("is not valid for"));
        assertTrue(error.getMessage().contains(origin.toShortString()));
    }

    @Test
    void captureOmitsIgnoredBlocksAndTheirEntitiesButKeepsTheLiveWorld() throws IOException {
        // Task 30 (GitHub issue #1): the ignore list is capture policy —
        // the ignored blocks and their block entities are omitted from the
        // new snapshot, while the live world keeps every block untouched.
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(2, 2, 2);
        RestoreTestWorld world = new RestoreTestWorld();
        BlockPos stonePos = origin;
        BlockPos chestPos = origin.offset(1, 0, 0);
        BlockPos dirtPos = origin.offset(0, 0, 1);
        world.blocks.put(stonePos, Blocks.STONE.defaultBlockState());
        BlockState chestState = Blocks.CHEST.defaultBlockState();
        world.blocks.put(chestPos, chestState);
        BlockEntity chest = ((EntityBlock) Blocks.CHEST).newBlockEntity(chestPos, chestState);
        world.blockEntities.put(chestPos, chest);
        world.blocks.put(dirtPos, Blocks.DIRT.defaultBlockState());

        byte[] snapshot = BuildSnapshot.capture(world.level, origin, size,
                List.of(Blocks.STONE, Blocks.CHEST));

        CompoundTag sparse = BuildSnapshot.readTag(snapshot);
        ListTag blocks = sparse.getList("blocks").orElseThrow();
        ListTag palette = singlePaletteOf(sparse);
        // Only the dirt record survives: the ignored stone and chest are
        // omitted, and the chest's block entity is not captured with it.
        assertNull(blockAt(blocks, palette, 0, 0, 0));
        assertNull(blockAt(blocks, palette, 1, 0, 0));
        assertEquals(Blocks.DIRT, blockAt(blocks, palette, 0, 0, 1));
        Set<Block> paletteBlocks = new HashSet<>();
        for (Tag entry : palette) {
            paletteBlocks.add(NbtUtils.readBlockState(
                    BuiltInRegistries.BLOCK, (CompoundTag) entry).getBlock());
        }
        assertFalse(paletteBlocks.contains(Blocks.STONE));
        assertFalse(paletteBlocks.contains(Blocks.CHEST));

        // The live world keeps everything: the ignore list never touches it.
        assertEquals(Blocks.STONE.defaultBlockState(), world.blocks.get(stonePos));
        assertEquals(chestState, world.blocks.get(chestPos));
        assertSame(chest, world.blockEntities.get(chestPos));
        assertEquals(Blocks.DIRT.defaultBlockState(), world.blocks.get(dirtPos));
    }

    @Test
    void ignoredCaptureExemptsBlockEntitiesOnIgnoredStates() {
        // Cave air cannot host a block entity, so a stray chest entity there
        // makes every capture fail with an actionable error — unless the
        // cave-air position is ignored: the entity is then not captured, so
        // it cannot make the snapshot unrestorable and the capture proceeds.
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(2, 2, 2);
        RestoreTestWorld world = new RestoreTestWorld();
        world.blocks.put(origin, Blocks.CAVE_AIR.defaultBlockState());
        BlockEntity stray = ((EntityBlock) Blocks.CHEST).newBlockEntity(
                origin, Blocks.CHEST.defaultBlockState());
        world.blockEntities.put(origin, stray);

        assertThrows(IllegalStateException.class,
                () -> BuildSnapshot.capture(world.level, origin, size));

        byte[] snapshot = assertDoesNotThrow(() -> BuildSnapshot.capture(
                world.level, origin, size, List.of(Blocks.CAVE_AIR)));
        // The ignored cave air is omitted like any other ignored block, so
        // the stray entity has no record to ride on.
        CompoundTag sparse = BuildSnapshot.readTag(snapshot);
        assertTrue(sparse.getList("blocks").orElseThrow().isEmpty());
        // The live world is untouched.
        assertEquals(Blocks.CAVE_AIR.defaultBlockState(), world.blocks.get(origin));
        assertSame(stray, world.blockEntities.get(origin));
    }

    @Test
    void ignoreListOnlyAffectsNewCapturesWhileOldSnapshotsStillRestore() throws IOException {
        // Task 30 (GitHub issue #1): the .gitignore semantics — the ignore
        // list changes what new captures record, but a snapshot committed
        // before the rule still restores the ignored blocks.
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(2, 2, 2);
        RestoreTestWorld source = new RestoreTestWorld();
        BlockPos stonePos = origin;
        BlockPos dirtPos = origin.offset(1, 0, 0);
        source.blocks.put(stonePos, Blocks.STONE.defaultBlockState());
        source.blocks.put(dirtPos, Blocks.DIRT.defaultBlockState());

        // The committed snapshot predates the ignore rule: it holds the stone.
        byte[] committed = BuildSnapshot.capture(source.level, origin, size);

        // The repository now ignores stone; the next capture omits it while
        // the live world keeps it.
        byte[] next = BuildSnapshot.capture(source.level, origin, size, List.of(Blocks.STONE));
        CompoundTag nextSparse = BuildSnapshot.readTag(next);
        assertNull(blockAt(nextSparse.getList("blocks").orElseThrow(),
                singlePaletteOf(nextSparse), 0, 0, 0));
        assertEquals(Blocks.STONE.defaultBlockState(), source.blocks.get(stonePos));

        // The old snapshot still restores the ignored block.
        RestoreTestWorld destination = new RestoreTestWorld();
        BuildSnapshot.restore(destination.level, origin, size, committed);
        assertEquals(Blocks.STONE.defaultBlockState(), destination.blocks.get(stonePos));
        assertEquals(Blocks.DIRT.defaultBlockState(), destination.blocks.get(dirtPos));

        // A restore of the new capture leaves the ignored position as exact
        // vanilla air: omission means the capture no longer records it.
        RestoreTestWorld fresh = new RestoreTestWorld();
        fresh.blocks.put(stonePos, Blocks.DIRT.defaultBlockState());
        BuildSnapshot.restore(fresh.level, origin, size, next);
        assertTrue(BuildSnapshot.isExactVanillaAir(fresh.blocks.get(stonePos)));
        assertEquals(Blocks.DIRT.defaultBlockState(), fresh.blocks.get(dirtPos));
    }

    @Test
    void malformedBlockEntityPayloadIsRejectedBeforeAnyDestinationWrite() throws IOException {
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(2, 2, 2);

        // A payload whose type cannot be valid for the placed block.
        RestoreTestWorld wrongType = new RestoreTestWorld();
        wrongType.blocks.put(origin, Blocks.DIRT.defaultBlockState());
        CompoundTag furnaceNbt = new CompoundTag();
        furnaceNbt.putString("id", "minecraft:furnace");
        CompoundTag snapshot = structureTag(size,
                List.of(stateTag(Blocks.CHEST)),
                List.of(blockRecord(0, 0, 0, 0, furnaceNbt)));
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.restore(wrongType.level, origin, size, encode(snapshot)));
        assertTrue(error.getMessage().contains("incompatible block entity"));
        assertEquals(Map.of(origin, Blocks.DIRT.defaultBlockState()), wrongType.blocks);
        assertTrue(wrongType.blockEntities.isEmpty());
        verify(wrongType.level, never()).setBlock(any(BlockPos.class), any(BlockState.class), anyInt());
        verify(wrongType.level, never()).setBlock(any(BlockPos.class), any(BlockState.class), anyInt(), anyInt());

        // A payload without any type id is rejected the same way.
        RestoreTestWorld missingId = new RestoreTestWorld();
        missingId.blocks.put(origin, Blocks.DIRT.defaultBlockState());
        CompoundTag noId = structureTag(size,
                List.of(stateTag(Blocks.CHEST)),
                List.of(blockRecord(0, 0, 0, 0, new CompoundTag())));
        IllegalArgumentException missingIdError = assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.restore(missingId.level, origin, size, encode(noId)));
        assertTrue(missingIdError.getMessage().contains("incompatible block entity"));
        assertEquals(Map.of(origin, Blocks.DIRT.defaultBlockState()), missingId.blocks);
        verify(missingId.level, never()).setBlock(any(BlockPos.class), any(BlockState.class), anyInt());
    }

    @Test
    void backupWithUnsaveableBlockEntityIsRejectedBeforeAnyDestinationWrite() throws IOException {
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(2, 2, 2);
        RestoreTestWorld world = new RestoreTestWorld();
        world.blocks.put(origin, Blocks.CHEST.defaultBlockState());
        BlockEntity chest = ((EntityBlock) Blocks.CHEST).newBlockEntity(origin, Blocks.CHEST.defaultBlockState());
        BlockEntity unsavable = spy(chest);
        // An entity whose save writes no id cannot produce a loadable backup
        // record; the backup preflight must refuse the restore before the
        // destination is cleared, even though the incoming snapshot is valid.
        doNothing().when(unsavable).saveWithId(any(ValueOutput.class));
        world.blockEntities.put(origin, unsavable);

        byte[] snapshot = encode(structureTag(size,
                List.of(stateTag(Blocks.STONE)),
                List.of(blockRecord(0, 0, 0, 0, null))));
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.restore(world.level, origin, size, snapshot));
        assertTrue(error.getMessage().contains("backup"));
        assertTrue(error.getMessage().contains("incompatible block entity"));
        assertEquals(Map.of(origin, Blocks.CHEST.defaultBlockState()), world.blocks);
        assertSame(unsavable, world.blockEntities.get(origin));
        verify(world.level, never()).setBlock(any(BlockPos.class), any(BlockState.class), anyInt());
        verify(world.level, never()).setBlock(any(BlockPos.class), any(BlockState.class), anyInt(), anyInt());
    }

    @Test
    void restoreRefusesDestinationContainingUnhostableBlockEntity() throws IOException {
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(2, 2, 2);
        RestoreTestWorld world = new RestoreTestWorld();
        world.blocks.put(origin, Blocks.DIRT.defaultBlockState());
        // A stray entity on the default air state cannot be captured into the
        // rollback backup, so the restore must refuse before clearing.
        BlockPos strayPos = origin.offset(1, 0, 0);
        BlockEntity stray = ((EntityBlock) Blocks.CHEST).newBlockEntity(
                strayPos, Blocks.CHEST.defaultBlockState());
        world.blockEntities.put(strayPos, stray);

        byte[] snapshot = encode(structureTag(size,
                List.of(stateTag(Blocks.STONE)),
                List.of(blockRecord(0, 0, 0, 0, null))));
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> BuildSnapshot.restore(world.level, origin, size, snapshot));
        assertTrue(error.getMessage().contains("cannot host a block entity"));
        assertEquals(Map.of(origin, Blocks.DIRT.defaultBlockState()), world.blocks);
        assertSame(stray, world.blockEntities.get(strayPos));
        verify(world.level, never()).setBlock(any(BlockPos.class), any(BlockState.class), anyInt());
        verify(world.level, never()).setBlock(any(BlockPos.class), any(BlockState.class), anyInt(), anyInt());
    }

    @Test
    void caveAndVoidAirRoundTripRetainsAirLikeStatesAndClearsOmittedPositions() throws IOException {
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(2, 2, 2);

        // Source region: cave air, stone, and void air are real palette
        // states; every other position is exact vanilla air and must be
        // omitted from the sparse snapshot.
        RestoreTestWorld source = new RestoreTestWorld();
        source.blocks.put(origin, Blocks.CAVE_AIR.defaultBlockState());
        source.blocks.put(origin.offset(1, 0, 0), Blocks.STONE.defaultBlockState());
        source.blocks.put(origin.offset(1, 0, 1), Blocks.VOID_AIR.defaultBlockState());

        byte[] snapshot = BuildSnapshot.capture(source.level, origin, size);

        // Capture and compaction retain cave air and void air as real
        // records instead of normalizing them to vanilla air.
        CompoundTag sparse = BuildSnapshot.readTag(snapshot);
        ListTag blocks = sparse.getList("blocks").orElseThrow();
        assertEquals(3, blocks.size());
        ListTag palette = singlePaletteOf(sparse);
        assertEquals(Blocks.CAVE_AIR, blockAt(blocks, palette, 0, 0, 0));
        assertEquals(Blocks.STONE, blockAt(blocks, palette, 1, 0, 0));
        assertEquals(Blocks.VOID_AIR, blockAt(blocks, palette, 1, 0, 1));
        assertNull(blockAt(blocks, palette, 0, 0, 1));
        Set<Block> paletteBlocks = new HashSet<>();
        for (Tag entry : palette) {
            paletteBlocks.add(NbtUtils.readBlockState(
                    BuiltInRegistries.BLOCK, (CompoundTag) entry).getBlock());
        }
        assertEquals(Set.of(Blocks.CAVE_AIR, Blocks.STONE, Blocks.VOID_AIR), paletteBlocks);

        // Destination region: dirt at a recorded position is overwritten by
        // the snapshot, and cave air at an omitted position must be replaced
        // with exact vanilla air because omitted positions mean vanilla air.
        RestoreTestWorld destination = new RestoreTestWorld();
        destination.blocks.put(origin.offset(1, 0, 0), Blocks.DIRT.defaultBlockState());
        destination.blocks.put(origin.offset(0, 0, 1), Blocks.CAVE_AIR.defaultBlockState());
        destination.blocks.put(origin.offset(0, 1, 0), Blocks.DIRT.defaultBlockState());

        BuildSnapshot.restore(destination.level, origin, size, snapshot);

        // Retained air-like records are re-placed exactly.
        assertEquals(Blocks.CAVE_AIR.defaultBlockState(),
                destination.level.getBlockState(origin));
        assertEquals(Blocks.STONE.defaultBlockState(),
                destination.level.getBlockState(origin.offset(1, 0, 0)));
        assertEquals(Blocks.VOID_AIR.defaultBlockState(),
                destination.level.getBlockState(origin.offset(1, 0, 1)));
        // Omitted positions come back as exact vanilla air — whether the
        // destination held a solid block or another air-like state there.
        BlockState omittedAirLike = destination.level.getBlockState(origin.offset(0, 0, 1));
        assertTrue(BuildSnapshot.isExactVanillaAir(omittedAirLike));
        assertEquals(Blocks.AIR.defaultBlockState(), omittedAirLike);
        BlockState omittedSolid = destination.level.getBlockState(origin.offset(0, 1, 0));
        assertTrue(BuildSnapshot.isExactVanillaAir(omittedSolid));
        assertEquals(Blocks.AIR.defaultBlockState(), omittedSolid);
    }

    @Test
    void multiPaletteCompactionRetainsCaveAirAndPlacementFollowsEachPalette() throws IOException {
        // State index 0 is exact vanilla air in both palettes, index 1 is
        // cave air in palette 0 but exact air in palette 1, and index 2 is
        // stone or dirt.  Only the record which is exact vanilla air in
        // every palette may be compacted away.
        CompoundTag dense = structureTag(
                new Vec3i(3, 1, 1),
                List.of(stateTag(Blocks.AIR), stateTag(Blocks.CAVE_AIR), stateTag(Blocks.STONE)),
                List.of(
                        blockRecord(0, 0, 0, 0, null),
                        blockRecord(1, 0, 0, 1, null),
                        blockRecord(2, 0, 0, 2, null)));
        dense.remove("palette");
        ListTag palettes = new ListTag();
        palettes.add(paletteOf(
                stateTag(Blocks.AIR), stateTag(Blocks.CAVE_AIR), stateTag(Blocks.STONE)));
        palettes.add(paletteOf(
                stateTag(Blocks.AIR), stateTag(Blocks.AIR), stateTag(Blocks.DIRT)));
        dense.put("palettes", palettes);

        StructureTemplate template = new StructureTemplate();
        template.load(BuiltInRegistries.BLOCK, dense);
        byte[] encoded = BuildSnapshot.write(template);
        CompoundTag sparse = BuildSnapshot.readTag(encoded);

        ListTag blocks = sparse.getList("blocks").orElseThrow();
        assertEquals(2, blocks.size());
        assertEquals(2, sparse.getList("palettes").orElseThrow().size());
        // Vanilla's StructureTemplate.save() rebuilds every palette and
        // renumbers state indices (blocks are regrouped by collision category,
        // sorted by position, and ids are assigned in that encounter order),
        // so raw indices are not stable across a write.  Assert the retained
        // positions instead: only the record which is exact vanilla air in
        // every palette is compacted away, while the cave-air record (retained
        // because palette 0 places cave air there) and the stone/dirt record
        // survive.  The placement checks below verify each palette resolves
        // the retained records to the intended states.
        Set<BlockPos> retained = new HashSet<>();
        for (Tag blockTag : blocks) {
            CompoundTag block = (CompoundTag) blockTag;
            ListTag pos = block.getList("pos").orElseThrow();
            retained.add(new BlockPos(
                    pos.getInt(0).orElseThrow(),
                    pos.getInt(1).orElseThrow(),
                    pos.getInt(2).orElseThrow()));
        }
        assertEquals(Set.of(new BlockPos(1, 0, 0), new BlockPos(2, 0, 0)), retained);

        // Placement still resolves the shared indices per palette: palette 0
        // places cave air and stone, palette 1 places exact air and dirt.
        StructureTemplate decoded = BuildSnapshot.decode(encoded, BuiltInRegistries.BLOCK);
        for (int paletteIndex = 0; paletteIndex < 2; paletteIndex++) {
            Map<BlockPos, BlockState> world = new HashMap<>();
            StructurePlaceSettings settings = new StructurePlaceSettings()
                    .setRandom(fixedRandom(paletteIndex))
                    .setKnownShape(true)
                    .setIgnoreEntities(true);
            assertTrue(decoded.placeInWorld(
                    worldLevel(world), BlockPos.ZERO, BlockPos.ZERO, settings,
                    fixedRandom(paletteIndex), 3));
            if (paletteIndex == 0) {
                assertEquals(Blocks.CAVE_AIR.defaultBlockState(), world.get(new BlockPos(1, 0, 0)));
                assertEquals(Blocks.STONE.defaultBlockState(), world.get(new BlockPos(2, 0, 0)));
            } else {
                assertEquals(Blocks.AIR.defaultBlockState(), world.get(new BlockPos(1, 0, 0)));
                assertEquals(Blocks.DIRT.defaultBlockState(), world.get(new BlockPos(2, 0, 0)));
            }
            // The compacted vanilla-air position is not placed at all; a
            // sparse restore clears it to exact vanilla air.
            assertNull(world.get(new BlockPos(0, 0, 0)));
        }
    }

    @Test
    void captureRejectsBlockEntityOnCaveAir() {
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(2, 2, 2);
        RestoreTestWorld world = new RestoreTestWorld();
        // Cave air is air for physics but a real block which cannot host a
        // block entity; no restore could re-place such an entity, so capture
        // must fail with an actionable error.
        world.blocks.put(origin, Blocks.CAVE_AIR.defaultBlockState());
        BlockEntity stray = ((EntityBlock) Blocks.CHEST).newBlockEntity(
                origin, Blocks.CHEST.defaultBlockState());
        world.blockEntities.put(origin, stray);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> BuildSnapshot.capture(world.level, origin, size));
        assertTrue(error.getMessage().contains("cannot host a block entity"));
        assertTrue(error.getMessage().contains(origin.toShortString()));
    }

    @Test
    void restoreRejectsBlockEntityPayloadOnCaveAirState() throws IOException {
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(1, 1, 1);
        RestoreTestWorld world = new RestoreTestWorld();
        // A payload on a cave-air record could not be re-placed or rolled
        // back, so the block-entity preflight must reject it before any
        // destination write.
        CompoundTag snapshot = structureTag(size,
                List.of(stateTag(Blocks.CAVE_AIR)),
                List.of(blockRecord(0, 0, 0, 0, blockEntityTag())));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.restore(world.level, origin, size, encode(snapshot)));
        assertTrue(error.getMessage().contains("cannot register a block entity"));
        assertTrue(world.blocks.isEmpty());
        assertTrue(world.blockEntities.isEmpty());
        verify(world.level, never()).setBlock(any(BlockPos.class), any(BlockState.class), anyInt());
        verify(world.level, never()).setBlock(any(BlockPos.class), any(BlockState.class), anyInt(), anyInt());
    }

    @Test
    void compactionRetainsAirLikeRecordsWithBlockEntityPayloads() throws IOException {
        // A cave-air record is retained because it is not exact vanilla air.
        CompoundTag caveAir = structureTag(
                new Vec3i(1, 1, 1),
                List.of(stateTag(Blocks.CAVE_AIR)),
                List.of(blockRecord(0, 0, 0, 0, blockEntityTag())));
        StructureTemplate caveAirTemplate = new StructureTemplate();
        caveAirTemplate.load(BuiltInRegistries.BLOCK, caveAir);
        CompoundTag caveAirSparse = BuildSnapshot.readTag(BuildSnapshot.write(caveAirTemplate));
        assertEquals(1, caveAirSparse.getList("blocks").orElseThrow().size());

        // An exact-vanilla-air record is retained only because it carries a
        // block-entity payload; capture and restore reject such a record on
        // states which cannot host one, but compaction must not drop it.
        CompoundTag airWithPayload = structureTag(
                new Vec3i(1, 1, 1),
                List.of(stateTag(Blocks.AIR)),
                List.of(blockRecord(0, 0, 0, 0, blockEntityTag())));
        StructureTemplate airTemplate = new StructureTemplate();
        airTemplate.load(BuiltInRegistries.BLOCK, airWithPayload);
        CompoundTag airSparse = BuildSnapshot.readTag(BuildSnapshot.write(airTemplate));
        ListTag airBlocks = airSparse.getList("blocks").orElseThrow();
        assertEquals(1, airBlocks.size());
        assertTrue(airBlocks.getCompound(0).orElseThrow().contains("nbt"));
    }

    @Test
    void denseExportContainsEveryPositionWithExactVanillaAirForOmittedOnes() throws IOException {
        BlockPos origin = new BlockPos(0, 64, 0);
        Vec3i size = new Vec3i(2, 2, 2);

        // The sparse snapshot records stone, cave air, and void air and
        // omits every exact-vanilla-air position.
        RestoreTestWorld source = new RestoreTestWorld();
        source.blocks.put(origin, Blocks.STONE.defaultBlockState());
        source.blocks.put(origin.offset(1, 0, 0), Blocks.CAVE_AIR.defaultBlockState());
        source.blocks.put(origin.offset(0, 1, 1), Blocks.VOID_AIR.defaultBlockState());
        byte[] sparse = BuildSnapshot.capture(source.level, origin, size);
        CompoundTag sparseTag = BuildSnapshot.readTag(sparse);
        assertEquals(3, sparseTag.getList("blocks").orElseThrow().size());

        CompoundTag dense = BuildSnapshot.exportTag(sparse);
        ListTag denseBlocks = dense.getList("blocks").orElseThrow();
        // Dense export: every position of the requested volume has a record.
        assertEquals(8, denseBlocks.size());
        ListTag palette = singlePaletteOf(dense);

        // Retained records survive unchanged, including the air-like states.
        assertEquals(Blocks.STONE, blockAt(denseBlocks, palette, 0, 0, 0));
        assertEquals(Blocks.CAVE_AIR, blockAt(denseBlocks, palette, 1, 0, 0));
        assertEquals(Blocks.VOID_AIR, blockAt(denseBlocks, palette, 0, 1, 1));

        // Every omitted position is now an explicit record of exact vanilla
        // air — never cave air, void air, or another air-like state.
        Set<BlockPos> recorded = new HashSet<>();
        // Dense records use template-relative positions; the retained states
        // sit at (0,0,0), (1,0,0), and (0,1,1) relative to the origin.
        Set<BlockPos> retained = Set.of(
                new BlockPos(0, 0, 0),
                new BlockPos(1, 0, 0),
                new BlockPos(0, 1, 1));
        for (Tag blockTag : denseBlocks) {
            CompoundTag block = (CompoundTag) blockTag;
            ListTag pos = block.getList("pos").orElseThrow();
            BlockPos relative = new BlockPos(
                    pos.getInt(0).orElseThrow(),
                    pos.getInt(1).orElseThrow(),
                    pos.getInt(2).orElseThrow());
            assertTrue(recorded.add(relative), "duplicate dense record at " + relative);
            if (retained.contains(relative)) {
                continue;
            }
            int state = block.getInt("state").orElseThrow();
            BlockState filled = NbtUtils.readBlockState(
                    BuiltInRegistries.BLOCK, palette.getCompound(state).orElseThrow());
            assertTrue(BuildSnapshot.isExactVanillaAir(filled),
                    "omitted position " + relative + " must hold exact vanilla air");
            assertEquals(Blocks.AIR, filled.getBlock());
        }
        assertEquals(8, recorded.size());

        // The retained air-like states are still palette entries: dense
        // export never normalizes them away.
        Set<Block> paletteBlocks = new HashSet<>();
        for (Tag entry : palette) {
            paletteBlocks.add(NbtUtils.readBlockState(
                    BuiltInRegistries.BLOCK, (CompoundTag) entry).getBlock());
        }
        assertTrue(paletteBlocks.containsAll(
                Set.of(Blocks.STONE, Blocks.CAVE_AIR, Blocks.VOID_AIR)));
    }

    @Test
    void denseExportReusesCommonAirIndexAndPlacementRoundTripsPerPalette() throws IOException {
        // Index 0 is exact vanilla air in both palettes; index 1 is stone in
        // palette 0 and dirt in palette 1. Position (1,0,0) is omitted.
        CompoundTag sparse = structureTag(
                new Vec3i(2, 1, 1),
                List.of(),
                List.of(blockRecord(0, 0, 0, 1, null)));
        sparse.remove("palette");
        ListTag palettes = new ListTag();
        palettes.add(paletteOf(stateTag(Blocks.AIR), stateTag(Blocks.STONE)));
        palettes.add(paletteOf(stateTag(Blocks.AIR), stateTag(Blocks.DIRT)));
        sparse.put("palettes", palettes);
        byte[] encoded = encode(sparse);

        byte[] exported = BuildSnapshot.exportSchematic(encoded);
        CompoundTag dense = BuildSnapshot.readTag(exported);
        ListTag denseBlocks = dense.getList("blocks").orElseThrow();
        assertEquals(2, denseBlocks.size());

        // The common air index 0 is reused: no palette grows, and the new
        // record's index stays valid — and exact vanilla air — in every
        // palette.
        ListTag densePalettes = dense.getList("palettes").orElseThrow();
        assertEquals(2, densePalettes.size());
        for (int paletteIndex = 0; paletteIndex < 2; paletteIndex++) {
            ListTag palette = densePalettes.getList(paletteIndex).orElseThrow();
            assertEquals(2, palette.size());
            BlockState entry = NbtUtils.readBlockState(
                    BuiltInRegistries.BLOCK, palette.getCompound(0).orElseThrow());
            assertTrue(BuildSnapshot.isExactVanillaAir(entry));
        }
        assertEquals(0, stateAt(denseBlocks, 1, 0, 0));

        // Placement round trip: each palette resolves every record, and the
        // omitted position lands as exact vanilla air under both palettes.
        StructureTemplate decoded = BuildSnapshot.decode(exported, BuiltInRegistries.BLOCK);
        for (int paletteIndex = 0; paletteIndex < 2; paletteIndex++) {
            Map<BlockPos, BlockState> world = new HashMap<>();
            StructurePlaceSettings settings = new StructurePlaceSettings()
                    .setRandom(fixedRandom(paletteIndex))
                    .setKnownShape(true)
                    .setIgnoreEntities(true);
            assertTrue(decoded.placeInWorld(
                    worldLevel(world), BlockPos.ZERO, BlockPos.ZERO, settings,
                    fixedRandom(paletteIndex), 3));
            assertEquals(2, world.size());
            assertEquals(paletteIndex == 0 ? Blocks.STONE : Blocks.DIRT,
                    world.get(BlockPos.ZERO).getBlock());
            assertEquals(Blocks.AIR, world.get(new BlockPos(1, 0, 0)).getBlock());
        }
    }

    @Test
    void denseExportAppendsCommonAirWhenNoIndexIsAirInEveryPalette() throws IOException {
        // Neither palette has vanilla air, so the dense fill must append one
        // common air entry at the same new index in every palette.
        CompoundTag sparse = structureTag(
                new Vec3i(2, 1, 1),
                List.of(),
                List.of(blockRecord(0, 0, 0, 0, null)));
        sparse.remove("palette");
        ListTag palettes = new ListTag();
        palettes.add(paletteOf(stateTag(Blocks.STONE)));
        palettes.add(paletteOf(stateTag(Blocks.DIRT)));
        sparse.put("palettes", palettes);
        byte[] encoded = encode(sparse);

        byte[] exported = BuildSnapshot.exportSchematic(encoded);
        CompoundTag dense = BuildSnapshot.readTag(exported);
        ListTag denseBlocks = dense.getList("blocks").orElseThrow();
        assertEquals(2, denseBlocks.size());
        assertEquals(1, stateAt(denseBlocks, 1, 0, 0));

        ListTag densePalettes = dense.getList("palettes").orElseThrow();
        assertEquals(2, densePalettes.size());
        for (int paletteIndex = 0; paletteIndex < 2; paletteIndex++) {
            ListTag palette = densePalettes.getList(paletteIndex).orElseThrow();
            // Padding and appending keep the new index valid in every
            // palette, and the appended entry is exact vanilla air.
            assertEquals(2, palette.size());
            BlockState appended = NbtUtils.readBlockState(
                    BuiltInRegistries.BLOCK, palette.getCompound(1).orElseThrow());
            assertTrue(BuildSnapshot.isExactVanillaAir(appended));
        }

        StructureTemplate decoded = BuildSnapshot.decode(exported, BuiltInRegistries.BLOCK);
        for (int paletteIndex = 0; paletteIndex < 2; paletteIndex++) {
            Map<BlockPos, BlockState> world = new HashMap<>();
            StructurePlaceSettings settings = new StructurePlaceSettings()
                    .setRandom(fixedRandom(paletteIndex))
                    .setKnownShape(true)
                    .setIgnoreEntities(true);
            assertTrue(decoded.placeInWorld(
                    worldLevel(world), BlockPos.ZERO, BlockPos.ZERO, settings,
                    fixedRandom(paletteIndex), 3));
            assertEquals(2, world.size());
            assertEquals(paletteIndex == 0 ? Blocks.STONE : Blocks.DIRT,
                    world.get(BlockPos.ZERO).getBlock());
            assertEquals(Blocks.AIR, world.get(new BlockPos(1, 0, 0)).getBlock());
        }
    }

    @Test
    void denseExportRetainsCaveAirAcrossPalettesAndNeverNormalizesIt() throws IOException {
        // Cave air at index 0 in both palettes is not exact vanilla air, so
        // the dense fill must append a separate exact-vanilla-air index
        // instead of reusing or normalizing the cave-air entry.
        CompoundTag sparse = structureTag(
                new Vec3i(2, 1, 1),
                List.of(),
                List.of(blockRecord(0, 0, 0, 0, null)));
        sparse.remove("palette");
        ListTag palettes = new ListTag();
        palettes.add(paletteOf(stateTag(Blocks.CAVE_AIR)));
        palettes.add(paletteOf(stateTag(Blocks.CAVE_AIR)));
        sparse.put("palettes", palettes);
        byte[] encoded = encode(sparse);

        byte[] exported = BuildSnapshot.exportSchematic(encoded);
        CompoundTag dense = BuildSnapshot.readTag(exported);
        ListTag denseBlocks = dense.getList("blocks").orElseThrow();
        assertEquals(2, denseBlocks.size());
        // The retained record keeps its cave-air index in every palette.
        assertEquals(0, stateAt(denseBlocks, 0, 0, 0));
        assertEquals(1, stateAt(denseBlocks, 1, 0, 0));

        ListTag densePalettes = dense.getList("palettes").orElseThrow();
        assertEquals(2, densePalettes.size());
        for (int paletteIndex = 0; paletteIndex < 2; paletteIndex++) {
            ListTag palette = densePalettes.getList(paletteIndex).orElseThrow();
            assertEquals(2, palette.size());
            BlockState retained = NbtUtils.readBlockState(
                    BuiltInRegistries.BLOCK, palette.getCompound(0).orElseThrow());
            assertEquals(Blocks.CAVE_AIR, retained.getBlock());
            assertFalse(BuildSnapshot.isExactVanillaAir(retained));
            BlockState appended = NbtUtils.readBlockState(
                    BuiltInRegistries.BLOCK, palette.getCompound(1).orElseThrow());
            assertTrue(BuildSnapshot.isExactVanillaAir(appended));
        }
    }

    @Test
    void denseExportGivesAnEmptyModernPaletteListItsOwnAirPalette() throws IOException {
        // An explicitly empty modern palette list is not rescued by a legacy
        // fallback: dense export keeps the modern representation vanilla
        // will use and gives it one exact-vanilla-air entry.
        CompoundTag tag = new CompoundTag();
        tag.put("size", intList(1, 1, 1));
        tag.put("blocks", new ListTag());
        tag.put("palettes", new ListTag());
        byte[] encoded = encode(tag);

        CompoundTag dense = BuildSnapshot.exportTag(encoded);
        assertFalse(dense.contains("palette"));
        ListTag palettes = dense.getList("palettes").orElseThrow();
        assertEquals(1, palettes.size());
        ListTag palette = palettes.getList(0).orElseThrow();
        assertEquals(1, palette.size());
        BlockState air = NbtUtils.readBlockState(
                BuiltInRegistries.BLOCK, palette.getCompound(0).orElseThrow());
        assertTrue(BuildSnapshot.isExactVanillaAir(air));
        ListTag blocks = dense.getList("blocks").orElseThrow();
        assertEquals(1, blocks.size());
        assertEquals(0, blocks.getCompound(0).orElseThrow().getInt("state").orElseThrow());
    }

    @Test
    void denseExportLimitsApplyToTheFullyExpandedTagNotTheSparseInput() throws IOException {
        // A sparse 4x1x1 snapshot with a single record is far below every
        // quota; dense expansion strictly grows it.
        CompoundTag sparse = structureTag(
                new Vec3i(4, 1, 1),
                List.of(stateTag(Blocks.STONE)),
                List.of(blockRecord(0, 0, 0, 0, null)));
        byte[] encoded = encode(sparse);
        int sparseSize = BuildSnapshot.readTag(encoded).sizeInBytes();
        int expandedSize = BuildSnapshot.exportTag(encoded).sizeInBytes();
        assertTrue(expandedSize > sparseSize,
                "dense expansion must grow the tag: " + sparseSize + " -> " + expandedSize);

        // The uncompressed dense-export quota is checked after expansion: a
        // limit the sparse input would pass still rejects the expanded tag.
        IllegalArgumentException expandedError = assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.exportTag(encoded, sparseSize));
        assertTrue(expandedError.getMessage().contains("Dense schematic export NBT is too large"));
        // The same injected uncompressed limit rejects the compressed path.
        assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.exportSchematic(encoded, Integer.MAX_VALUE, sparseSize));

        // The compressed dense-export quota bounds the gzip output.
        IllegalArgumentException compressedError = assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.exportSchematic(encoded, 1, Integer.MAX_VALUE));
        assertTrue(compressedError.getMessage().contains("Compressed structure data is too large"));

        // The default dense-export quotas are the documented separate bounds,
        // and this small tag exports cleanly under them.
        assertEquals(512 * 1024 * 1024, BuildSnapshot.MAX_EXPORT_NBT_BYTES);
        assertEquals(128 * 1024 * 1024, BuildSnapshot.MAX_EXPORT_COMPRESSED_BYTES);
        assertDoesNotThrow(() -> BuildSnapshot.exportSchematic(encoded));
    }

    @Test
    void zeroSizedTemplatesAreRejectedAtEveryBoundary() throws IOException {
        // write boundary: a zero-sized template is rejected like every other
        // non-positive dimension; decode and export validation reject the
        // same bytes, so no inconsistent zero-sized snapshot can exist.
        StructureTemplate empty = new StructureTemplate();
        assertEquals(Vec3i.ZERO, empty.getSize());
        IllegalArgumentException writeError = assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.write(empty));
        assertTrue(writeError.getMessage().contains("dimensions must be positive"));

        CompoundTag zeroSize = new CompoundTag();
        zeroSize.put("size", intList(0, 0, 0));
        zeroSize.put("blocks", new ListTag());
        zeroSize.put("palette", new ListTag());
        byte[] encodedZero = encode(zeroSize);
        IllegalArgumentException decodeError = assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.decode(encodedZero, BuiltInRegistries.BLOCK));
        assertTrue(decodeError.getMessage().contains("dimensions must be positive"));
        IllegalArgumentException exportError = assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.exportTag(encodedZero));
        assertTrue(exportError.getMessage().contains("dimensions must be positive"));

        // A single non-positive dimension is rejected the same way.
        assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.validateBlockVolume(new Vec3i(0, 1, 1)));
        CompoundTag oneBadDimension = new CompoundTag();
        oneBadDimension.put("size", intList(0, 1, 1));
        oneBadDimension.put("blocks", new ListTag());
        oneBadDimension.put("palette", new ListTag());
        IllegalArgumentException decodePartial = assertThrows(IllegalArgumentException.class,
                () -> BuildSnapshot.decode(encode(oneBadDimension), BuiltInRegistries.BLOCK));
        assertTrue(decodePartial.getMessage().contains("dimensions must be positive"));
    }

    /** Returns the palette state index a record places at a relative position. */
    private static int stateAt(ListTag blocks, int x, int y, int z) {
        for (Tag blockTag : blocks) {
            CompoundTag block = (CompoundTag) blockTag;
            ListTag pos = block.getList("pos").orElseThrow();
            if (pos.getInt(0).orElseThrow() != x
                    || pos.getInt(1).orElseThrow() != y
                    || pos.getInt(2).orElseThrow() != z) {
                continue;
            }
            return block.getInt("state").orElseThrow();
        }
        throw new AssertionError("No record at " + x + "," + y + "," + z);
    }

    private static CompoundTag structureTag(
            Vec3i size, List<CompoundTag> palette, List<CompoundTag> blocks
    ) {
        CompoundTag tag = new CompoundTag();
        tag.put("size", intList(size.getX(), size.getY(), size.getZ()));
        tag.put("palette", paletteOf(palette.toArray(CompoundTag[]::new)));
        ListTag blockList = new ListTag();
        blocks.forEach(blockList::add);
        tag.put("blocks", blockList);
        return tag;
    }

    private static CompoundTag stateTag(net.minecraft.world.level.block.Block block) {
        return NbtUtils.writeBlockState(block.defaultBlockState());
    }

    private static CompoundTag unknownStateTag() {
        CompoundTag tag = new CompoundTag();
        tag.putString("id", "minecraft:not_a_real_block");
        return tag;
    }

    private static CompoundTag blockRecord(int x, int y, int z, int state, CompoundTag nbt) {
        CompoundTag block = new CompoundTag();
        block.put("pos", intList(x, y, z));
        block.putInt("state", state);
        if (nbt != null) {
            block.put("nbt", nbt);
        }
        return block;
    }

    private static CompoundTag blockEntityTag() {
        CompoundTag tag = new CompoundTag();
        tag.putString("id", "minecraft:chest");
        return tag;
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

    /** Returns the block a record places at a relative position, or null. */
    private static Block blockAt(ListTag blocks, ListTag palette, int x, int y, int z) {
        for (Tag blockTag : blocks) {
            CompoundTag block = (CompoundTag) blockTag;
            ListTag pos = block.getList("pos").orElseThrow();
            if (pos.getInt(0).orElseThrow() != x
                    || pos.getInt(1).orElseThrow() != y
                    || pos.getInt(2).orElseThrow() != z) {
                continue;
            }
            int state = block.getInt("state").orElseThrow();
            return NbtUtils.readBlockState(
                    BuiltInRegistries.BLOCK, palette.getCompound(state).orElseThrow()).getBlock();
        }
        return null;
    }

    /**
     * Binds the data components a real game would bake for an item so unit
     * tests can construct {@link ItemStack}s and store container contents.
     * Components are normally bound while datapack data is baked
     * ({@code DataComponentInitializers}), which never runs here; without the
     * binding, the {@code ItemStack} constructors and
     * {@code Item.CODEC_WITH_BOUND_COMPONENTS} reject the unbound holder, and
     * without {@code MAX_STACK_SIZE} every stack would claim a maximum size
     * of one and {@code Container.setItem} would clamp its count.
     */
    private static void bindItemComponents(Item item) {
        Holder.Reference<Item> holder = item.builtInRegistryHolder();
        if (!holder.areComponentsBound()) {
            holder.bindComponents(DataComponentMap.builder()
                    .set(DataComponents.MAX_STACK_SIZE, 64)
                    .build());
        }
    }

    private static ListTag paletteOf(CompoundTag... states) {
        ListTag palette = new ListTag();
        for (CompoundTag state : states) {
            palette.add(state);
        }
        return palette;
    }

    private static byte[] encode(CompoundTag tag) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        NbtIo.writeCompressed(tag, output);
        return output.toByteArray();
    }

    private static CompoundTag tagWithStateAndPalettes(int state, int... paletteSizes) {
        CompoundTag tag = new CompoundTag();
        tag.put("size", intList(1, 1, 1));

        CompoundTag block = new CompoundTag();
        block.put("pos", intList(0, 0, 0));
        block.putInt("state", state);
        ListTag blocks = new ListTag();
        blocks.add(block);
        tag.put("blocks", blocks);

        ListTag palettes = new ListTag();
        for (int paletteSize : paletteSizes) {
            palettes.add(paletteOfSize(paletteSize));
        }
        tag.put("palettes", palettes);
        return tag;
    }

    private static CompoundTag tagWithEntity(
            double x, double y, double z, int blockX, int blockY, int blockZ
    ) {
        CompoundTag tag = tagWithStateAndPalettes(0, 1);
        CompoundTag entity = new CompoundTag();
        entity.put("pos", doubleList(x, y, z));
        entity.put("blockPos", intList(blockX, blockY, blockZ));
        entity.put("nbt", new CompoundTag());
        ListTag entities = new ListTag();
        entities.add(entity);
        tag.put("entities", entities);
        return tag;
    }

    private static ListTag doubleList(double... values) {
        ListTag result = new ListTag();
        for (double value : values) {
            result.add(DoubleTag.valueOf(value));
        }
        return result;
    }

    private static ListTag paletteOfSize(int size) {
        ListTag palette = new ListTag();
        for (int i = 0; i < size; i++) {
            palette.add(new CompoundTag());
        }
        return palette;
    }

    private static Level entityLevel() {
        Level level = mock(Level.class);
        AtomicInteger nextId = new AtomicInteger();
        when(level.getNextEntityId()).thenAnswer(invocation -> nextId.incrementAndGet());
        when(level.registryAccess()).thenReturn(
                RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
        return level;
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

    private static CompoundTag saveEntity(Entity entity, Level level) {
        TagValueOutput output = TagValueOutput.createWithContext(
                ProblemReporter.DISCARDING, level.registryAccess());
        assertTrue(entity.save(output));
        return output.buildResult();
    }

    private static RandomSource fixedRandom(int value) {
        return (RandomSource) Proxy.newProxyInstance(
                RandomSource.class.getClassLoader(),
                new Class<?>[]{RandomSource.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "nextInt" -> value;
                    case "toString" -> "Fixed random " + value;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(
                            "Unexpected random method: " + method);
                });
    }

    private static ServerLevelAccessor worldLevel(Map<BlockPos, BlockState> world) {
        return (ServerLevelAccessor) Proxy.newProxyInstance(
                ServerLevelAccessor.class.getClassLoader(),
                new Class<?>[]{ServerLevelAccessor.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "setBlock" -> {
                        world.put((BlockPos) args[0], (BlockState) args[1]);
                        yield true;
                    }
                    case "getBlockState" -> world.getOrDefault(
                            (BlockPos) args[0], Blocks.AIR.defaultBlockState());
                    case "getFluidState" -> world.getOrDefault(
                            (BlockPos) args[0], Blocks.AIR.defaultBlockState()).getFluidState();
                    case "updateNeighborsAt" -> null;
                    case "toString" -> "In-memory structure test world";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(
                            "Unexpected world method: " + method);
                });
    }

    private static ListTag intList(int... values) {
        ListTag result = new ListTag();
        for (int value : values) {
            result.add(IntTag.valueOf(value));
        }
        return result;
    }

    /**
     * An in-memory {@link ServerLevel} which is faithful enough for the full
     * restore path: block reads and writes hit a map, block entities hit a
     * second map, chunk loading and the section-based block scan used by
     * capture are backed by synthetic chunk/section mocks, and two sets let a
     * test simulate failed or silently dropped block writes.
     *
     * <p>With {@code autoCreateBlockEntities}, block writes also emulate the
     * block-entity lifecycle of {@code LevelChunk.setBlockState}: a landed
     * state which can host an entity gets a freshly created entity (wrapped in
     * a spy so tests can count {@code loadWithComponents} calls), an existing
     * entity which is valid for the new state is kept, and a state which
     * cannot host one discards the stale entity.</p>
     *
     * <p>Entity insertion emulates {@code ServerLevel}'s API: unique entity
     * ids from {@code getNextEntityId}, a recursive insertion which refuses a
     * whole tree when any member's UUID is already loaded but otherwise adds
     * root and passengers through a forEach which ignores each individual
     * failure. {@link #dropPassengerInsertions} exposes that ignored-failure
     * mode so a test can check the restore detects a partial insertion.</p>
     */
    private static final class RestoreTestWorld {
        final Map<BlockPos, BlockState> blocks = new HashMap<>();
        final Map<BlockPos, BlockEntity> blockEntities = new HashMap<>();
        /** Positions where setBlock reports failure and changes nothing. */
        final Set<BlockPos> rejectedWrites = new HashSet<>();
        /** Positions where setBlock reports success but changes nothing. */
        final Set<BlockPos> silentWrites = new HashSet<>();
        /** Entities registered through the emulated insertion API, keyed by entity id. */
        final Map<Integer, Entity> registeredEntities = new HashMap<>();
        /** Roots passed to the emulated insertion API, in call order. */
        final List<Entity> insertedRoots = new ArrayList<>();
        /** UUIDs the emulated level already treats as loaded; a tree containing one is refused. */
        final Set<UUID> loadedEntityUuids = new HashSet<>();
        /**
         * Entities which already live in the emulated level before any
         * insertion.  Region queries ({@code getEntities}) filter this list by
         * the supplied predicate and by intersection with the queried AABB, and
         * {@code getEntity(UUID)} resolves against it, so a test can place a
         * live entity inside or outside a region and observe preflight UUID and
         * boundary behaviour faithfully.
         */
        final List<Entity> liveEntities = new ArrayList<>();
        /**
         * Emulates vanilla ignoring each individual passenger-add failure:
         * inserted trees register only their root while the insertion still
         * reports success.
         */
        boolean dropPassengerInsertions;
        /**
         * Invoked after every successful block write which changes a block,
         * with the written position and the landed state.  A test emulates
         * the vanilla side-effect entity spawns of a block write — a dropped
         * item from a replaced redstone wire, a scheduled falling block, ...
         * — by registering the spawned entity through {@link #liveEntities}
         * here, so the post-write sweeps of a clear, a restore, and a
         * rollback can be observed faithfully.
         */
        java.util.function.BiConsumer<BlockPos, BlockState> onBlockWrite = (pos, state) -> { };
        /** Whether block writes emulate LevelChunk.setBlockState's entity lifecycle. */
        final boolean autoCreateBlockEntities;
        final ServerLevel level;
        private final AtomicInteger nextEntityId = new AtomicInteger();

        RestoreTestWorld() {
            this(false);
        }

        RestoreTestWorld(boolean autoCreateBlockEntities) {
            this.autoCreateBlockEntities = autoCreateBlockEntities;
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
            // section-index translation and the section range bounds must be
            // stubbed explicitly to match the stubbed dimension.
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
            // LevelWriter's three-argument setBlock is an inherited default
            // which the mock intercepts; stub it alongside the four-argument
            // override so every call style reaches the same write logic.
            when(level.setBlock(any(BlockPos.class), any(BlockState.class), anyInt()))
                    .thenAnswer(invocation -> writeBlock(
                            invocation.getArgument(0), invocation.getArgument(1)));
            when(level.setBlock(any(BlockPos.class), any(BlockState.class), anyInt(), anyInt()))
                    .thenAnswer(invocation -> writeBlock(
                            invocation.getArgument(0), invocation.getArgument(1)));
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
            when(level.getEntities(nullable(Entity.class), any(AABB.class), any()))
                    .thenAnswer(invocation -> {
                        AABB queryBounds = invocation.getArgument(1);
                        Predicate<? super Entity> predicate = invocation.getArgument(2);
                        List<Entity> matched = new ArrayList<>();
                        for (Entity entity : liveEntities) {
                            if (predicate.test(entity)
                                    && queryBounds.intersects(entity.getBoundingBox())) {
                                matched.add(entity);
                            }
                        }
                        return matched;
                    });
            doReturn(List.of()).when(level).getEntities(
                    any(EntityTypeTest.class), any(AABB.class), any(Predicate.class));
            doReturn(List.of()).when(level).getEntitiesOfClass(
                    any(Class.class), any(AABB.class), any(Predicate.class));

            // Entity insertion emulation.  Entity constructors draw their ids
            // from getNextEntityId, so the id source must be unique per
            // entity; the registration map backs getEntity(int), which the
            // restore's per-member verification loop resolves through.
            when(level.getNextEntityId()).thenAnswer(invocation -> nextEntityId.getAndIncrement());
            when(level.getEntity(anyInt())).thenAnswer(invocation ->
                    registeredEntities.get(invocation.<Integer>getArgument(0)));
            // Resolve a UUID against the pre-existing live entities first, then
            // against anything registered through the insertion API, so a
            // preflight UUID-collision check sees the same view the level would.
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
                    .thenAnswer(invocation -> tryAddFreshEntityWithPassengers(invocation.getArgument(0)));
        }

        /**
         * Emulates {@code ServerLevel.tryAddFreshEntityWithPassengers}: the
         * whole tree is preflighted against the loaded UUIDs and refused as a
         * unit on any collision; otherwise the tree is added through a
         * forEach which ignores each individual failure.  {@link
         * #dropPassengerInsertions} exposes the ignored-failure mode vanilla
         * can produce: the root registers while every passenger is silently
         * dropped.
         */
        private boolean tryAddFreshEntityWithPassengers(Entity root) {
            List<Entity> tree = root.getSelfAndPassengers().toList();
            insertedRoots.add(root);
            for (Entity member : tree) {
                if (loadedEntityUuids.contains(member.getUUID())) {
                    return false;
                }
            }
            if (dropPassengerInsertions) {
                registeredEntities.put(root.getId(), root);
                liveEntities.add(root);
            } else {
                for (Entity member : tree) {
                    registeredEntities.put(member.getId(), member);
                }
                // A successfully inserted tree is live in the level, so a
                // region query observes it exactly like the real level does;
                // the post-write sweeps must therefore see and keep it.
                liveEntities.addAll(tree);
            }
            return true;
        }

        private boolean writeBlock(BlockPos pos, BlockState state) {
            if (rejectedWrites.contains(pos)) {
                return false;
            }
            if (!silentWrites.contains(pos)) {
                blocks.put(pos.immutable(), state);
                if (autoCreateBlockEntities) {
                    emulateBlockEntityLifecycle(pos, state);
                }
                // Vanilla side effects of a landed block write (entity
                // spawns from neighbor updates and the like) happen here.
                onBlockWrite.accept(pos.immutable(), state);
            }
            return true;
        }

        /**
         * Mirrors {@code LevelChunk.setBlockState}: a landed state which can
         * host a block entity gets a freshly created entity unless one which
         * is valid for the state already exists, and a state which cannot host
         * one discards any stale entity.  Created entities are spied so a test
         * can count how often the payload is loaded into them.
         */
        private void emulateBlockEntityLifecycle(BlockPos pos, BlockState state) {
            BlockPos key = pos.immutable();
            if (state.hasBlockEntity()) {
                BlockEntity existingEntity = blockEntities.get(key);
                if (existingEntity == null || !existingEntity.getType().isValid(state)) {
                    if (state.getBlock() instanceof EntityBlock entityBlock) {
                        BlockEntity created = entityBlock.newBlockEntity(key, state);
                        if (created != null) {
                            blockEntities.put(key, spy(created));
                        }
                    }
                }
            } else {
                blockEntities.remove(key);
            }
        }
    }
}
