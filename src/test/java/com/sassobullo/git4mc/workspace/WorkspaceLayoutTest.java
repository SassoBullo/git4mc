package com.sassobullo.git4mc.workspace;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.border.WorldBorder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WorkspaceLayoutTest {
    @TempDir
    Path tempDir;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void persistentAssignmentsSurviveANewLayoutInstance() {
        Path stateFile = tempDir.resolve("workspace-layout.tsv");
        WorkspaceLayout first = new WorkspaceLayout(stateFile);
        WorkspaceLayout.Region assigned = first.regionFor("demo");
        first.regionFor("another");

        WorkspaceLayout reloaded = new WorkspaceLayout(stateFile);
        assertEquals(assigned, reloaded.regions().stream()
                .filter(region -> region.repository().equals("demo"))
                .findFirst().orElseThrow());
        assertEquals(List.of("another", "demo"), reloaded.regions().stream()
                .map(WorkspaceLayout.Region::repository).toList());
    }

    @Test
    void slotsUseABoundedTwoDimensionalGrid() {
        assertEquals(65_536, WorkspaceLayout.SLOT_COUNT);
        assertEquals(256, WorkspaceLayout.GRID_COLUMNS);
        assertEquals(128, WorkspaceLayout.REGION_STRIDE);

        WorkspaceLayout.Region first = WorkspaceLayout.regionForSlot("demo", 0);
        WorkspaceLayout.Region nextRow = WorkspaceLayout.regionForSlot("demo", 256);
        WorkspaceLayout.Region last = WorkspaceLayout.regionForSlot("demo", WorkspaceLayout.MAX_SLOT);

        assertEquals(new BlockPos(0, 0, 0), first.origin());
        assertEquals(new BlockPos(0, 0, 128), nextRow.origin());
        assertEquals(new BlockPos(255 * 128, 0, 255 * 128), last.origin());

        // The default vanilla border is centred at zero and extends to
        // +/-29,999,984.  Every generated corner must remain well inside it.
        assertTrue(last.max().getX() < 29_999_984);
        assertTrue(last.max().getZ() < 29_999_984);
    }

    @Test
    void slotQueriesAndHashesStayInRange() {
        WorkspaceLayout layout = new WorkspaceLayout();
        assertTrue(layout.slotIfAssigned("demo").isEmpty());
        assertFalse(layout.isAssigned("demo"));

        int slot = WorkspaceLayout.hashSlot("demo");
        assertTrue(slot >= 0 && slot < WorkspaceLayout.SLOT_COUNT);
        assertThrows(IllegalArgumentException.class,
                () -> WorkspaceLayout.regionForSlot("demo", WorkspaceLayout.SLOT_COUNT));
    }

    @Test
    void assignmentReleaseOnlyReleasesTheMatchingAssignment() {
        WorkspaceLayout layout = new WorkspaceLayout();
        WorkspaceLayout.Region assigned = layout.regionFor("demo");
        assertEquals(assigned.slot(), layout.slotIfAssigned("demo").orElseThrow());

        int otherSlot = (assigned.slot() + 1) % WorkspaceLayout.SLOT_COUNT;
        layout.releaseAssignment("demo", otherSlot);
        assertTrue(layout.isAssigned("demo"));

        layout.releaseAssignment("demo", assigned.slot());
        assertTrue(layout.slotIfAssigned("demo").isEmpty());
    }

    @Test
    void worldBorderValidationIncludesTheEntireMaximumBlock() {
        WorldBorder border = new WorldBorder();
        border.setCenter(0, 0);
        border.setSize(99);
        border.setSafeZone(0);
        WorkspaceLayout.Region inside = new WorkspaceLayout.Region(
                "demo", 0, new BlockPos(48, 0, 0), new Vec3i(1, 256, 1));
        WorkspaceLayout.Region edge = new WorkspaceLayout.Region(
                "demo", 0, new BlockPos(49, 0, 0), new Vec3i(1, 256, 1));

        assertDoesNotThrow(() -> WorkspaceLayout.validateWorldBorder(inside, border));
        // Both integer corners pass, but block 49 occupies 49..50 while the
        // fractional border ends at 49.5.
        assertTrue(border.isWithinBounds(edge.origin()));
        assertTrue(border.isWithinBounds(edge.max()));
        assertThrows(IllegalArgumentException.class,
                () -> WorkspaceLayout.validateWorldBorder(edge, border));
    }

    @Test
    void worldBorderValidationRejectsOutsideRegionsAndMissingBorders() {
        WorldBorder border = new WorldBorder();
        border.setCenter(0, 0);
        border.setSize(100);
        WorkspaceLayout.Region inside = new WorkspaceLayout.Region(
                "demo", 0, new BlockPos(-10, 0, -10), new Vec3i(20, 256, 20));
        WorkspaceLayout.Region outside = new WorkspaceLayout.Region(
                "demo", 0, new BlockPos(40, 0, 40), new Vec3i(20, 256, 20));

        assertDoesNotThrow(() -> WorkspaceLayout.validateWorldBorder(inside, border));
        assertThrows(IllegalArgumentException.class,
                () -> WorkspaceLayout.validateWorldBorder(outside, border));
        assertThrows(IllegalStateException.class,
                () -> WorkspaceLayout.validateWorldBorder(inside, null));
    }

    @Test
    void regionCoordinateCalculationsDoNotOverflow() {
        WorkspaceLayout.Region region = new WorkspaceLayout.Region(
                "demo", 0,
                new BlockPos(Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE),
                new Vec3i(2, 2, 2));

        assertThrows(ArithmeticException.class, region::max);
        assertThrows(ArithmeticException.class, region::end);
        assertThrows(ArithmeticException.class, region::spawn);
        assertTrue(region.contains(
                new BlockPos(Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE)));
        assertTrue(region.contains((double) Integer.MAX_VALUE, (double) Integer.MAX_VALUE,
                (double) Integer.MAX_VALUE));

        WorkspaceLayout.Region lastBlock = new WorkspaceLayout.Region(
                "demo", 0, new BlockPos(Integer.MAX_VALUE - 1, 0, 0), new Vec3i(1, 1, 1));
        assertEquals(new BlockPos(Integer.MAX_VALUE - 1, 0, 0), lastBlock.max());
        assertEquals(new BlockPos(Integer.MAX_VALUE, 1, 1), lastBlock.end());
    }

    @Test
    void regionValidationReportsADimensionMismatch() {
        Level level = mock(Level.class);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        WorkspaceLayout.Region region = new WorkspaceLayout.Region(
                "demo", 0, new BlockPos(0, 0, 0), WorkspaceLayout.REGION_SIZE);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> WorkspaceLayout.validateRegion(level, region));
        assertEquals("Region 'demo' does not belong to workspace dimension "
                + WorkspaceLayout.DIMENSION_ID, error.getMessage());
    }
}
