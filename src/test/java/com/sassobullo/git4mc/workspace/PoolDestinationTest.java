package com.sassobullo.git4mc.workspace;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task 28: the pure per-player destination decision.  These tests need no
 * server, level, or file: {@link PoolDestination} is a world-free record, so
 * repository → dimension ID + bounds + preferred spawn + initialize-needed is
 * verified directly.
 */
class PoolDestinationTest {
    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void forEntryDerivesTheDimensionIdAndBoundsFromTheEntry() {
        DimensionMetadata.Entry entry =
                new DimensionMetadata.Entry("alpha", 7, DimensionMetadata.Bounds.defaultBounds());
        PoolDestination destination = PoolDestination.forEntry(entry, true);

        assertEquals("alpha", destination.repository());
        assertEquals(7, destination.poolIndex());
        assertEquals(DimensionMetadata.dimensionId(7), destination.dimensionId());
        assertEquals(entry.bounds(), destination.bounds());
        assertTrue(destination.initializeNeeded());
        // The legacy region-centre spawn over the default 64 × 256 × 64
        // bounds: horizontally centred, one block above the foundation.
        assertEquals(new BlockPos(32, 1, 32), destination.preferredSpawn());
    }

    @Test
    void preferredSpawnFollowsCustomBounds() {
        DimensionMetadata.Bounds bounds =
                new DimensionMetadata.Bounds(new BlockPos(16, 8, -32), new Vec3i(32, 64, 32));
        PoolDestination destination = PoolDestination.forEntry(
                new DimensionMetadata.Entry("gamma", 12, bounds), false);

        // origin + (size.x / 2, min(1, size.y - 1), size.z / 2) — exactly
        // WorkspaceLayout.Region.spawn() over the metadata bounds.
        assertEquals(new BlockPos(32, 9, -16), destination.preferredSpawn());
        assertFalse(destination.initializeNeeded());
    }

    @Test
    void oneBlockTallRegionSpawnsAtTheOriginLevel() {
        // Region.spawn() clamps to min(1, size.y - 1); the degenerate
        // one-block-tall case must not overflow or move below the origin.
        PoolDestination destination = PoolDestination.forEntry(
                new DimensionMetadata.Entry("tiny", 0,
                        new DimensionMetadata.Bounds(new BlockPos(0, 0, 0), new Vec3i(4, 1, 4))),
                true);
        assertEquals(new BlockPos(2, 0, 2), destination.preferredSpawn());
    }

    @Test
    void regionCarriesThePoolGeometryWithoutLegacySlotState() {
        DimensionMetadata.Bounds bounds =
                new DimensionMetadata.Bounds(new BlockPos(16, 8, -32), new Vec3i(32, 64, 32));
        WorkspaceLayout.Region region =
                PoolDestination.forEntry(new DimensionMetadata.Entry("gamma", 12, bounds), true)
                        .region();

        assertEquals("gamma", region.repository());
        // The pool index occupies the legacy slot field so the dimension-
        // agnostic region helpers apply unchanged.
        assertEquals(12, region.slot());
        assertEquals(bounds.origin(), region.origin());
        assertEquals(bounds.size(), region.size());
        assertEquals(new BlockPos(47, 71, -1), region.max());
        assertTrue(region.contains(new BlockPos(32, 9, -16)));
        assertFalse(region.contains(new BlockPos(48, 8, -32)));
    }

    @Test
    void canonicalConstructorRejectsInvalidInput() {
        DimensionMetadata.Bounds bounds = DimensionMetadata.Bounds.defaultBounds();
        assertThrows(IllegalArgumentException.class,
                () -> new PoolDestination("bad/name", 0,
                        DimensionMetadata.dimensionId(0), bounds, false));
        assertThrows(IllegalArgumentException.class,
                () -> new PoolDestination("alpha", DimensionMetadata.POOL_SIZE,
                        DimensionMetadata.dimensionId(0), bounds, false));
        assertThrows(NullPointerException.class,
                () -> new PoolDestination("alpha", 0, null, bounds, false));
        assertThrows(NullPointerException.class,
                () -> new PoolDestination("alpha", 0, DimensionMetadata.dimensionId(0), null, false));
        assertThrows(NullPointerException.class,
                () -> PoolDestination.forEntry(null, true));
    }
}
