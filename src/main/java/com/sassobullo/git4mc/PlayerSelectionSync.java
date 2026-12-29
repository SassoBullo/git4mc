package com.sassobullo.git4mc;

import com.sassobullo.git4mc.workspace.DimensionMetadata;
import com.sassobullo.git4mc.workspace.PlayerRepositorySelection;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Task 27: keeps the runtime {@link PlayerRepositorySelection} store in sync
 * with each player's current dimension, without touching command or GUI
 * routing (tasks 28/29), {@code WorkspaceManager}, the persisted
 * server-global active repository, or any shipped resource.
 *
 * <p>Resolution rule (pure, see {@link #resolveRepository}): a dimension
 * selects a repository only when it equals exactly one metadata entry's
 * {@link DimensionMetadata.Entry#dimensionId()}.  The overworld/display
 * dimensions, the legacy {@code git4mc:workspace}, unassigned pool
 * dimensions, and unknown dimensions match nothing and therefore clear the
 * selection; ambiguity never guesses.</p>
 *
 * <p>Event coverage (discovered in fabric-api 0.170.0+26.3; no mixins were
 * added and no per-tick diff is needed):
 * <ul>
 *   <li>Join and disconnect: {@code ServerPlayConnectionEvents.JOIN} and
 *       {@code DISCONNECT} (fabric-networking-api-v1
 *       6.4.6+4db312d15d).</li>
 *   <li>Dimension change/teleport of any cause: {@code
 *       ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL}
 *       (fabric-entity-events-v1 6.0.8+12f409e25d).  Its mixin injects at
 *       the tail of {@code ServerPlayer.triggerDimensionChangeTriggers},
 *       and every 26.3 dimension-change path funnels through there:
 *       {@code Entity.teleportTo(ServerLevel, ...)} builds a
 *       {@code TeleportTransition} and calls {@code
 *       ServerPlayer.teleport(TeleportTransition)}, which invokes
 *       {@code triggerDimensionChangeTriggers} unconditionally at its end.
 *       {@code /tp}, {@code /execute in ... tp}, portals, ender eyes, and
 *       {@code WorkspaceManager}'s player relocation all take this path.
 *       The event also fires for same-dimension teleports; re-resolving is
 *       idempotent, so no filtering is required.</li>
 *   <li>Respawn: 26.3 {@code PlayerList.respawn} constructs a new
 *       {@code ServerPlayer} instead of teleporting the old one, so Fabric
 *       additionally fires {@code ServerPlayerEvents.AFTER_RESPAWN} (tail
 *       of {@code PlayerList.respawn}) and {@code
 *       AFTER_PLAYER_CHANGE_LEVEL} when the respawn changed level.  The
 *       mixin passes the respawn parameter (old player) first and the
 *       returned new player second, verified against the
 *       fabric-entity-events-v1 6.0.8+12f409e25d bytecode; the new player
 *       carries the respawn dimension.  {@code Player.getUUID()} is the
 *       stable GameProfile UUID across respawns.</li>
 * </ul>
 * </p>
 *
 * <p>Ownership/lifetime: this follows the {@link Git4McTextInput} static
 * pattern.  One in-memory store per JVM, reset on {@code SERVER_STOPPED} so
 * nothing leaks across server restarts or singleplayer re-entry; the
 * selection is never persisted independently (task 19's roadmap invariant).
 * Tasks 28/29 read the store through {@link #selection()} — a plain static
 * accessor with no dependency on the service or command wiring, so there is
 * no circular dependency.  The metadata needed for resolution is obtained
 * lazily through the existing {@code Git4McCommands.service(server)}
 * wiring; a failing service degrades to a cleared selection instead of
 * breaking event dispatch.</p>
 *
 * <p>Threading: every hook runs on the server thread (Fabric server events
 * are), and the store itself is thread-safe.  This class performs no world
 * writes, no file writes, and no disk persistence of selection.</p>
 */
public final class PlayerSelectionSync {
    private static final PlayerRepositorySelection SELECTIONS = new PlayerRepositorySelection();

    private PlayerSelectionSync() {
    }

    /** The live runtime selection store, readable by tasks 28/29. */
    public static PlayerRepositorySelection selection() {
        return SELECTIONS;
    }

    /** Registers all lifecycle hooks. Call once from mod initialization. */
    public static void register() {
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) ->
                onJoin(handler.player, server));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
                onDisconnect(handler.player));
        ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((player, origin, current) ->
                onDimensionChange(player, current));
        // Fabric fires AFTER_RESPAWN as (oldPlayer, newPlayer, alive): the
        // PlayerList.respawn tail mixin passes the respawn parameter first
        // and the returned new ServerPlayer second (bytecode-verified for
        // fabric-entity-events-v1 6.0.8+12f409e25d).  The new player object
        // carries the respawn dimension and the same profile UUID.
        ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) ->
                onRespawn(newPlayer));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> clearAll());
    }

    /** Server-thread entry point: a player finished joining. */
    static void onJoin(ServerPlayer player, MinecraftServer server) {
        if (player == null) {
            return;
        }
        sync(player.getUUID(), dimensionOf(player.level()), metadataFor(server));
    }

    /** Server-thread entry point: a teleport or portal moved the player. */
    static void onDimensionChange(ServerPlayer player, ServerLevel newLevel) {
        if (player == null || newLevel == null) {
            return;
        }
        sync(player.getUUID(), dimensionOf(newLevel), metadataFor(newLevel.getServer()));
    }

    /** Server-thread entry point: respawn created the new player object. */
    static void onRespawn(ServerPlayer newPlayer) {
        if (newPlayer == null || newPlayer.level() == null) {
            return;
        }
        sync(newPlayer.getUUID(), dimensionOf(newPlayer.level()),
                metadataFor(newPlayer.level().getServer()));
    }

    /** Server-thread entry point: the player disconnected. */
    static void onDisconnect(ServerPlayer player) {
        if (player == null) {
            return;
        }
        SELECTIONS.clear(player.getUUID());
    }

    /** Removes every runtime selection; called when a server stops. */
    static void clearAll() {
        for (UUID player : SELECTIONS.snapshot().keySet()) {
            SELECTIONS.clear(player);
        }
    }

    /**
     * Resolves {@code dimension} against the metadata entries and applies
     * the result: selects the matching repository or clears the selection.
     * Any failure (unreadable metadata, invalid stored name) fails safe to
     * a cleared selection — never a guessed repository.
     */
    static void sync(UUID player, Identifier dimension, DimensionMetadata metadata) {
        Objects.requireNonNull(player, "player");
        try {
            applyResolution(player, resolveRepository(dimension,
                    metadata == null ? List.of() : metadata.entries()));
        } catch (RuntimeException e) {
            Git4Mc.LOGGER.warn("git4mc player selection sync failed for {}; clearing selection",
                    player, e);
            SELECTIONS.clear(player);
        }
    }

    /**
     * The pure resolution rule (task 27): a dimension selects a repository
     * only when it equals exactly one entry's {@code dimensionId()}.  The
     * overworld/display dimensions, the legacy {@code git4mc:workspace},
     * unassigned pool dimensions, and unknown dimensions match nothing and
     * therefore clear.  Multiple matches (defensive; the metadata loader
     * rejects duplicate pool indices) also clear rather than guess.
     */
    static Optional<String> resolveRepository(
            Identifier dimension, List<DimensionMetadata.Entry> entries
    ) {
        if (dimension == null) {
            return Optional.empty();
        }
        String repository = null;
        if (entries != null) {
            for (DimensionMetadata.Entry entry : entries) {
                if (entry != null && dimension.equals(entry.dimensionId())) {
                    if (repository != null) {
                        return Optional.empty();
                    }
                    repository = entry.repository();
                }
            }
        }
        return Optional.ofNullable(repository);
    }

    private static void applyResolution(UUID player, Optional<String> repository) {
        if (repository.isPresent()) {
            SELECTIONS.select(player, repository.get());
        } else {
            SELECTIONS.clear(player);
        }
    }

    private static Identifier dimensionOf(ServerLevel level) {
        return level == null ? null : level.dimension().identifier();
    }

    private static DimensionMetadata metadataFor(MinecraftServer server) {
        if (server == null) {
            return null;
        }
        try {
            return Git4McCommands.service(server).dimensionMetadata();
        } catch (RuntimeException e) {
            // A broken or missing service must not break selection sync or
            // the surrounding event dispatch; sync fails safe to a cleared
            // selection.  Commands and GUIs retry service creation lazily.
            Git4Mc.LOGGER.warn(
                    "Could not resolve git4mc dimension metadata for player selection sync", e);
            return null;
        }
    }
}
