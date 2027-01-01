package com.sassobullo.git4mc.schematic;

import com.sassobullo.git4mc.workspace.BuildSnapshot;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.blockscan.BlockMatcher;
import net.minecraft.world.level.blockscan.BlockStateConsumer;
import net.minecraft.world.level.dimension.DimensionType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SchematicExporterTest {
    @TempDir
    Path tempDir;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void appliesTheSameBoundedVolumeAsWorkspaceSnapshots() {
        // The legacy 64 × 256 × 64 region and the task 35 maximum supported
        // dimensions — the 256-block maximum footprint on both horizontal
        // axes over the full 256-block dimension height — both fit the
        // shared ceiling.
        assertDoesNotThrow(() -> SchematicExporter.validateBlockVolume(new Vec3i(64, 256, 64)));
        assertDoesNotThrow(() -> SchematicExporter.validateBlockVolume(new Vec3i(256, 256, 256)));
        // One block beyond the maximum footprint per horizontal axis, and a
        // volume beyond the maximum even within the footprint ceiling.
        assertThrows(IllegalArgumentException.class,
                () -> SchematicExporter.validateBlockVolume(new Vec3i(257, 256, 64)));
        assertThrows(IllegalArgumentException.class,
                () -> SchematicExporter.validateBlockVolume(new Vec3i(256, 257, 256)));
        assertThrows(IllegalArgumentException.class,
                () -> SchematicExporter.validateBlockVolume(
                        new Vec3i(Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE)));
        // Zero-sized volumes are rejected at the export boundary too, matching
        // the write/decode/export-validation rule in BuildSnapshot.
        assertThrows(IllegalArgumentException.class,
                () -> SchematicExporter.validateBlockVolume(new Vec3i(0, 1, 1)));
        assertThrows(IllegalArgumentException.class,
                () -> SchematicExporter.validateBlockVolume(Vec3i.ZERO));
    }

    @Test
    void exportsGzipCompressedVanillaStructureForRequestedRegion() throws IOException {
        BlockPos origin = new BlockPos(10, 64, 20);
        Map<BlockPos, Block> world = new HashMap<>();
        world.put(origin, Blocks.STONE);
        world.put(origin.offset(1, 0, 1), Blocks.DIRT);
        world.put(origin.offset(2, 0, 0), Blocks.GOLD_BLOCK);

        Level level = mockLevelWithBlocks(world);

        Path output = tempDir.resolve("region.nbt");
        assertSame(output, SchematicExporter.exportStructure(level, origin, 2, 1, 2, output));

        byte[] data = Files.readAllBytes(output);
        assertEquals(0x1f, data[0] & 0xff);
        assertEquals(0x8b, data[1] & 0xff);
        CompoundTag tag;
        try (InputStream input = new GZIPInputStream(new ByteArrayInputStream(data));
             DataInputStream nbtInput = new DataInputStream(input)) {
            tag = NbtIo.read(nbtInput, NbtAccounter.unlimitedHeap());
        }

        ListTag size = tag.getList("size").orElseThrow();
        assertEquals(2, size.getInt(0).orElseThrow());
        assertEquals(1, size.getInt(1).orElseThrow());
        assertEquals(2, size.getInt(2).orElseThrow());

        ListTag palette = tag.getList("palette").orElseThrow();
        Set<Block> paletteBlocks = new HashSet<>();
        for (Tag state : palette) {
            paletteBlocks.add(NbtUtils.readBlockState(
                    BuiltInRegistries.BLOCK, (CompoundTag) state).getBlock());
        }
        assertEquals(Set.of(Blocks.AIR, Blocks.STONE, Blocks.DIRT), paletteBlocks);

        Map<String, Block> capturedBlocks = new HashMap<>();
        for (Tag blockTag : tag.getList("blocks").orElseThrow()) {
            CompoundTag block = (CompoundTag) blockTag;
            ListTag pos = block.getList("pos").orElseThrow();
            int state = block.getInt("state").orElseThrow();
            Block blockType = NbtUtils.readBlockState(
                    BuiltInRegistries.BLOCK, palette.getCompound(state).orElseThrow()).getBlock();
            capturedBlocks.put(pos.getInt(0).orElseThrow() + ","
                    + pos.getInt(1).orElseThrow() + "," + pos.getInt(2).orElseThrow(), blockType);
        }
        assertEquals(Map.of(
                "0,0,0", Blocks.STONE,
                "0,0,1", Blocks.AIR,
                "1,0,0", Blocks.AIR,
                "1,0,1", Blocks.DIRT), capturedBlocks);
    }

    @Test
    void exportStructureDensifiesOmittedPositionsWithoutNormalizingAirLikeStates() throws IOException {
        BlockPos origin = new BlockPos(10, 64, 20);
        Map<BlockPos, Block> world = new HashMap<>();
        // Cave air is a real palette record; only exact vanilla air is omitted.
        world.put(origin, Blocks.CAVE_AIR);
        world.put(origin.offset(1, 0, 1), Blocks.STONE);

        Level level = mockLevelWithBlocks(world);
        Path output = tempDir.resolve("dense.nbt");
        SchematicExporter.exportStructure(level, origin, 2, 1, 2, output);

        byte[] data = Files.readAllBytes(output);
        CompoundTag tag;
        try (InputStream input = new GZIPInputStream(new ByteArrayInputStream(data));
             DataInputStream nbtInput = new DataInputStream(input)) {
            tag = NbtIo.read(nbtInput, NbtAccounter.unlimitedHeap());
        }

        // The sparse capture recorded only the cave air and the stone; the
        // dense export must additionally hold explicit records for the two
        // omitted positions, resolved as exact vanilla air.
        Map<String, Block> exported = new HashMap<>();
        ListTag palette = tag.getList("palette").orElseThrow();
        ListTag blocks = tag.getList("blocks").orElseThrow();
        assertEquals(4, blocks.size());
        for (Tag blockTag : blocks) {
            CompoundTag block = (CompoundTag) blockTag;
            ListTag pos = block.getList("pos").orElseThrow();
            int state = block.getInt("state").orElseThrow();
            BlockState placed = NbtUtils.readBlockState(
                    BuiltInRegistries.BLOCK, palette.getCompound(state).orElseThrow());
            String key = pos.getInt(0).orElseThrow() + ","
                    + pos.getInt(1).orElseThrow() + "," + pos.getInt(2).orElseThrow();
            assertNull(exported.put(key, placed.getBlock()), "duplicate record at " + key);
        }
        assertEquals(Set.of("0,0,0", "0,0,1", "1,0,0", "1,0,1"), exported.keySet());
        assertEquals(Blocks.CAVE_AIR, exported.get("0,0,0"));
        assertEquals(Blocks.STONE, exported.get("1,0,1"));
        assertEquals(Blocks.AIR, exported.get("0,0,1"));
        assertEquals(Blocks.AIR, exported.get("1,0,0"));
        // The retained air-like state is never normalized: the cave-air
        // record still resolves to cave air, not vanilla air, and only the
        // two omitted positions were filled.
        assertFalse(Blocks.CAVE_AIR.defaultBlockState().equals(Blocks.AIR.defaultBlockState()));
    }

    @Test
    void exportSnbtWritesDenseRecordsForEveryPosition() throws Exception {
        BlockPos origin = new BlockPos(10, 64, 20);
        Map<BlockPos, Block> world = new HashMap<>();
        world.put(origin, Blocks.CAVE_AIR);
        world.put(origin.offset(1, 0, 1), Blocks.STONE);

        Level level = mockLevelWithBlocks(world);
        Path output = tempDir.resolve("dense.snbt");
        assertSame(output, SchematicExporter.exportSnbt(level, origin, 2, 1, 2, output));

        // The sparse capture holds two records; the SNBT export is dense.
        byte[] sparse = BuildSnapshot.capture(level, origin, 2, 1, 2);
        CompoundTag sparseTag = BuildSnapshot.readTag(sparse);
        assertEquals(2, sparseTag.getList("blocks").orElseThrow().size());

        String snbt = Files.readString(output);
        CompoundTag parsed = NbtUtils.snbtToStructure(snbt);
        ListTag palette = parsed.getList("palette").orElseThrow();
        ListTag blocks = parsed.getList("blocks").orElseThrow();
        assertEquals(4, blocks.size());
        Set<String> positions = new HashSet<>();
        for (Tag blockTag : blocks) {
            CompoundTag block = (CompoundTag) blockTag;
            ListTag pos = block.getList("pos").orElseThrow();
            int state = block.getInt("state").orElseThrow();
            BlockState placed = NbtUtils.readBlockState(
                    BuiltInRegistries.BLOCK, palette.getCompound(state).orElseThrow());
            String key = pos.getInt(0).orElseThrow() + ","
                    + pos.getInt(1).orElseThrow() + "," + pos.getInt(2).orElseThrow();
            assertTrue(positions.add(key), "duplicate record at " + key);
            if (key.equals("0,0,0")) {
                assertEquals(Blocks.CAVE_AIR, placed.getBlock());
            } else if (key.equals("1,0,1")) {
                assertEquals(Blocks.STONE, placed.getBlock());
            } else {
                // Omitted positions are explicit exact-vanilla-air records.
                assertEquals(Blocks.AIR, placed.getBlock());
            }
        }
        assertEquals(Set.of("0,0,0", "0,0,1", "1,0,0", "1,0,1"), positions);
    }

    /**
     * A mock level backed by an in-memory block map. Vanilla's scanner
     * normally reads chunks; the matcher feeds the map to
     * {@code fillFromWorld} instead, applying the same state filter the real
     * scanner would.
     */
    private static Level mockLevelWithBlocks(Map<BlockPos, Block> world) {
        Level level = mock(Level.class);
        MinecraftServer server = mock(MinecraftServer.class);
        DimensionType dimensionType = mock(DimensionType.class);
        when(level.isClientSide()).thenReturn(false);
        when(level.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        when(level.dimensionType()).thenReturn(dimensionType);
        when(dimensionType.minY()).thenReturn(-64);
        when(dimensionType.height()).thenReturn(384);
        when(level.findBlocksIn(any(BlockPos.class), any(BlockPos.class))).thenAnswer(invocation -> {
            BlockPos from = invocation.getArgument(0);
            BlockPos to = invocation.getArgument(1);
            return new BlockMatcher(level) {
                @Override
                public boolean atLeastMatched(int count) {
                    return false;
                }

                @Override
                protected boolean anyMatched(Predicate<BlockState> predicate) {
                    return false;
                }

                @Override
                public void forEach(BiConsumer<BlockPos, BlockState> consumer) {
                    for (BlockPos pos : BlockPos.betweenClosed(from, to)) {
                        BlockState state = world.getOrDefault(pos, Blocks.AIR).defaultBlockState();
                        if (statePredicate.test(state)) {
                            consumer.accept(pos, state);
                        }
                    }
                }

                @Override
                public boolean forEachUntil(BlockStateConsumer consumer) {
                    return false;
                }
            };
        });
        when(level.getEntitiesOfClass(any(), any(), any())).thenReturn(List.of());
        when(level.getBlockState(any(BlockPos.class))).thenAnswer(invocation -> {
            BlockPos pos = invocation.getArgument(0);
            Block block = world.getOrDefault(pos, Blocks.AIR);
            return block.defaultBlockState();
        });
        return level;
    }
}
