package com.sassobullo.git4mc.workspace;

import com.sassobullo.git4mc.repo.RepoManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Runtime per-player repository selection state keyed by player UUID
 * (task 19).
 *
 * <p>This is deliberately <em>runtime-only</em> state, not a new
 * disk-persisted setting.  The roadmap invariant is that the repository
 * containing a player must equal the repository selected by that player;
 * persisting a selection independently could violate that invariant after a
 * restart or a manual dimension change.  The later lifecycle task must
 * reconstruct or clear each player's selection from their current dimension
 * on join, respawn, teleport, and disconnect.</p>
 *
 * <p>Console commands are not per-player: they keep using an explicit
 * repository argument or the existing server-global active repository until
 * the integration task defines compatibility.  The persisted
 * {@code active-repository} behavior in {@link WorkspaceManager} is
 * deliberately unchanged by this class.</p>
 *
 * <p>The store never accesses a world, file system, server, player entity,
 * commands, or GUI.  It only validates repository names with
 * {@link RepoManager#validateRepositoryName(String)} and keeps them in a
 * concurrent map, so it is safe to use from any thread.  Concurrent
 * {@code select} calls for the same player resolve last-writer-wins.</p>
 */
public final class PlayerRepositorySelection {
    private final ConcurrentMap<UUID, String> selections = new ConcurrentHashMap<>();

    /**
     * Selects {@code repository} for {@code player}, replacing any previous
     * selection for that UUID only.
     *
     * @throws NullPointerException if {@code player} is null
     * @throws IllegalArgumentException if {@code repository} is null, blank,
     *         or not a safe single path component (see
     *         {@link RepoManager#validateRepositoryName(String)}); the
     *         player's previous selection is left untouched in that case
     */
    public void select(UUID player, String repository) {
        Objects.requireNonNull(player, "player");
        // Validate before any mutation so a rejected name cannot change the
        // player's previous selection.
        String validRepository = RepoManager.validateRepositoryName(repository);
        selections.put(player, validRepository);
    }

    /**
     * Removes {@code player}'s selection.  Clearing an unknown player is a
     * safe no-op.
     *
     * @return {@code true} if a selection was removed, {@code false} if the
     *         player had no selection
     */
    public boolean clear(UUID player) {
        Objects.requireNonNull(player, "player");
        return selections.remove(player) != null;
    }

    /**
     * Returns the player's current repository selection, or empty when the
     * player has no selection (including unknown UUIDs).
     */
    public Optional<String> repositoryFor(UUID player) {
        Objects.requireNonNull(player, "player");
        return Optional.ofNullable(selections.get(player));
    }

    /**
     * Returns an unmodifiable snapshot of all current selections in a
     * deterministic order: UUIDs sorted by unsigned most-significant bits
     * first, then unsigned least-significant bits.  The snapshot is a point-in
     * time copy; later store mutations do not affect it.
     */
    public Map<UUID, String> snapshot() {
        List<UUID> ordered = new ArrayList<>(selections.keySet());
        ordered.sort(PlayerRepositorySelection::compareUuids);
        Map<UUID, String> snapshot = new LinkedHashMap<>();
        for (UUID player : ordered) {
            String repository = selections.get(player);
            if (repository != null) {
                // Skip entries cleared concurrently between the key copy and
                // this read so the snapshot never contains a null value.
                snapshot.put(player, repository);
            }
        }
        return Collections.unmodifiableMap(snapshot);
    }

    private static int compareUuids(UUID left, UUID right) {
        int result = Long.compareUnsigned(
                left.getMostSignificantBits(), right.getMostSignificantBits());
        if (result != 0) {
            return result;
        }
        return Long.compareUnsigned(
                left.getLeastSignificantBits(), right.getLeastSignificantBits());
    }
}
