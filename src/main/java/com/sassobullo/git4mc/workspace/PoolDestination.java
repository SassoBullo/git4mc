package com.sassobullo.git4mc.workspace;

import com.sassobullo.git4mc.repo.RepoManager;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;

import java.util.Objects;

/**
 * Task 28: the pure per-player destination decision — a repository's
 * {@link DimensionMetadata} entry resolved to its pool dimension ID, workspace
 * bounds, preferred safe-spawn position, and whether this is the repository's
 * first pool use (and therefore needs region initialization).
 *
 * <p>This record is deliberately world-, server-, and file-free so the
 * decision is testable without a live server.  The world-side work
 * ({@link WorkspaceManager#selectAndTeleport}) consumes it: it resolves the
 * destination level by {@link #dimensionId()}, initializes {@link #bounds()}
 * when {@link #initializeNeeded()}, and prefers {@link #preferredSpawn()} for
 * the teleport destination.</p>
 */
public record PoolDestination(
        String repository,
        int poolIndex,
        Identifier dimensionId,
        DimensionMetadata.Bounds bounds,
        boolean initializeNeeded
) {
    public PoolDestination {
        RepoManager.validateRepositoryName(repository);
        DimensionMetadata.validatePoolIndex(poolIndex);
        Objects.requireNonNull(dimensionId, "dimensionId");
        Objects.requireNonNull(bounds, "bounds");
    }

    /**
     * Builds the destination for a metadata entry.  {@code initializeNeeded}
     * marks the select-initializes-on-first-use pattern: the caller passes
     * {@code true} when the entry did not exist before it was assigned, so
     * the region still needs its foundation.
     */
    public static PoolDestination forEntry(DimensionMetadata.Entry entry, boolean initializeNeeded) {
        Objects.requireNonNull(entry, "entry");
        return new PoolDestination(entry.repository(), entry.poolIndex(), entry.dimensionId(),
                entry.bounds(), initializeNeeded);
    }

    /**
     * The preferred teleport destination: the legacy region-centre spawn
     * ({@link WorkspaceLayout.Region#spawn()}) over the metadata bounds —
     * horizontally centred, one block above the foundation level (or the
     * origin level for a one-block-tall region).
     */
    public BlockPos preferredSpawn() {
        return region().spawn();
    }

    /**
     * The dimension-agnostic geometry over the metadata bounds.  The pool
     * index occupies the legacy slot field so the existing region helpers
     * ({@code contains}, {@code max}, {@code spawn}) apply unchanged; pool
     * workspaces never read or write the legacy slot assignment file.
     */
    public WorkspaceLayout.Region region() {
        return new WorkspaceLayout.Region(repository, poolIndex, bounds.origin(), bounds.size());
    }
}
