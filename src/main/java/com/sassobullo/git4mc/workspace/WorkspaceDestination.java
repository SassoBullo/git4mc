package com.sassobullo.git4mc.workspace;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;

import java.util.List;
import java.util.Objects;

/**
 * Task 40: the resolved live workspace destination of one repository — the
 * exact {@link ServerLevel} and bounded region which carry its content.
 *
 * <p>The workspace manager resolves exactly one destination per repository
 * before any content operation.  A present {@link DimensionMetadata}
 * assignment is authoritative and selects the repository's pool dimension and
 * bounds (carried in the {@code pool} field); only a repository without a
 * pool assignment falls back to the legacy shared-workspace layout, and the
 * legacy region of a pool-assigned repository is never read or written.  The
 * record itself is inert data plus the dimension-agnostic {@link BuildSnapshot}
 * overload selection — every safety guarantee (dimension identity, bounds,
 * overflow, Y range, world border, server thread) is validated by the
 * resolver before a destination is returned, so the capture and restore
 * helpers here operate on an already-validated level and region.</p>
 */
public record WorkspaceDestination(
        ServerLevel level, WorkspaceLayout.Region region, PoolDestination pool
) {
    public WorkspaceDestination {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(region, "region");
    }

    /** A legacy shared-workspace destination over the layout-assigned region. */
    public static WorkspaceDestination legacy(ServerLevel level, WorkspaceLayout.Region region) {
        return new WorkspaceDestination(level, region, null);
    }

    /** A pool destination: the entry's bounds rendered as a region. */
    public static WorkspaceDestination pool(ServerLevel level, PoolDestination destination) {
        Objects.requireNonNull(destination, "destination");
        return new WorkspaceDestination(level, destination.region(), destination);
    }

    /** Whether this destination comes from a dimension-pool assignment. */
    public boolean poolAssigned() {
        return pool != null;
    }

    /**
     * Captures the destination region, omitting {@code ignoredBlocks}.  The
     * pool path uses the dimension-agnostic origin/size overload — the legacy
     * region overload enforces the shared-workspace dimension — because the
     * resolver already validated this destination against its level, and the
     * origin/size path repeats the volume, overflow, and Y-range checks.
     */
    public byte[] capture(List<Block> ignoredBlocks) {
        return capture(ignoredBlocks, EntityPreset.NONE);
    }

    /**
     * Task 48: capture with the repository's entity capture preset applied on
     * top of the block exclusion, with the same overload split as
     * {@link #capture(List)}: a {@code null} preset is treated as
     * {@link EntityPreset#NONE}.
     */
    public byte[] capture(List<Block> ignoredBlocks, EntityPreset entityPreset) {
        return pool == null
                ? BuildSnapshot.capture(level, region, ignoredBlocks, entityPreset)
                : BuildSnapshot.capture(level, region.origin(), region.size(),
                        ignoredBlocks, entityPreset);
    }

    /**
     * Restores a snapshot into the destination region, with the same
     * overload split as {@link #capture}: the pool path bypasses the
     * legacy-dimension check of the region overload and relies on the
     * resolver's validation plus the origin/size path's own checks.
     */
    public void restore(byte[] data) {
        if (pool == null) {
            BuildSnapshot.restore(level, region, data);
        } else {
            BuildSnapshot.restore(level, region.origin(), region.size(), data);
        }
    }
}