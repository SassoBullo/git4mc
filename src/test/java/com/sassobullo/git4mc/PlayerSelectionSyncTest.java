package com.sassobullo.git4mc;

import com.sassobullo.git4mc.workspace.DimensionMetadata;
import com.sassobullo.git4mc.workspace.PlayerRepositorySelection;
import com.sassobullo.git4mc.workspace.WorkspaceLayout;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Task 27: the dimension-lifecycle synchronization of the runtime
 * per-player selection store.  These tests cover the pure resolution rule
 * (assigned pool dimensions select, everything else clears, ambiguity never
 * guesses), independent per-player selections, join/respawn/teleport/
 * disconnect behavior, server-stop resets, fail-safe metadata errors, and
 * store reachability for tasks 28/29.  Players and levels are Mockito
 * mocks over real {@code ResourceKey}/{@code Identifier} dimension keys and
 * a real {@code DimensionMetadata} store, following the mocked-server
 * pattern of {@code Git4McGuiRepositoryIconTest}.  No live world, level, or
 * server bootstrap is involved beyond the shared static registries.
 */
class PlayerSelectionSyncTest {
    private static final UUID ALICE = UUID.nameUUIDFromBytes(
            "player-alice".getBytes(StandardCharsets.UTF_8));
    private static final UUID BOB = UUID.nameUUIDFromBytes(
            "player-bob".getBytes(StandardCharsets.UTF_8));

    private static final Identifier OVERWORLD =
            Identifier.fromNamespaceAndPath("minecraft", "overworld");
    private static final Identifier UNKNOWN =
            Identifier.fromNamespaceAndPath("some_mod", "some_dimension");

    @TempDir
    Path tempDir;

    private MinecraftServer server;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach
    void setUp() {
        // The sync store is static (Git4McTextInput pattern): reset before
        // and after every test so cases never observe leaked selections.
        PlayerSelectionSync.clearAll();
        server = mock(MinecraftServer.class);
        when(server.getWorldPath(LevelResource.DATA)).thenReturn(tempDir);
    }

    @AfterEach
    void tearDown() {
        Git4McCommands.close(server);
        PlayerSelectionSync.clearAll();
    }

    // --- helpers -------------------------------------------------------

    private DimensionMetadata metadata() {
        return Git4McCommands.service(server).dimensionMetadata();
    }

    private ServerPlayer player(UUID uuid, ServerLevel level) {
        ServerPlayer player = mock(ServerPlayer.class);
        when(player.getUUID()).thenReturn(uuid);
        when(player.level()).thenReturn(level);
        return player;
    }

    private ServerLevel levelAt(Identifier dimension) {
        ServerLevel level = mock(ServerLevel.class);
        when(level.dimension()).thenReturn(ResourceKey.create(Registries.DIMENSION, dimension));
        when(level.getServer()).thenReturn(server);
        return level;
    }

    /** The first pool index no metadata entry claims. */
    private Identifier unassignedPoolDimension() {
        List<DimensionMetadata.Entry> entries = metadata().entries();
        for (int index = 0; index < DimensionMetadata.POOL_SIZE; index++) {
            Identifier candidate = DimensionMetadata.dimensionId(index);
            boolean claimed = entries.stream()
                    .anyMatch(entry -> entry.dimensionId().equals(candidate));
            if (!claimed) {
                return candidate;
            }
        }
        throw new AssertionError("no unassigned pool dimension available");
    }

    // --- acceptance: independent per-player selections ------------------

    @Test
    void twoPlayersInDifferentPoolDimensionsSelectIndependently() {
        DimensionMetadata metadata = metadata();
        metadata.assign("alpha");
        metadata.assign("beta");
        Identifier alphaDimension = metadata.entryIfPresent("alpha").orElseThrow().dimensionId();
        Identifier betaDimension = metadata.entryIfPresent("beta").orElseThrow().dimensionId();
        assertNotEquals(alphaDimension, betaDimension);

        ServerPlayer alice = player(ALICE, levelAt(alphaDimension));
        ServerPlayer bob = player(BOB, levelAt(betaDimension));
        PlayerSelectionSync.onJoin(alice, server);
        PlayerSelectionSync.onJoin(bob, server);

        assertEquals(Optional.of("alpha"), PlayerSelectionSync.selection().repositoryFor(ALICE));
        assertEquals(Optional.of("beta"), PlayerSelectionSync.selection().repositoryFor(BOB));

        // One player's dimension change must not affect the other.
        PlayerSelectionSync.onDimensionChange(alice, levelAt(betaDimension));
        assertEquals(Optional.of("beta"), PlayerSelectionSync.selection().repositoryFor(ALICE));
        assertEquals(Optional.of("beta"), PlayerSelectionSync.selection().repositoryFor(BOB));

        // Clearing one player's dimension (overworld) leaves the other alone.
        PlayerSelectionSync.onDimensionChange(bob, levelAt(OVERWORLD));
        assertEquals(Optional.of("beta"), PlayerSelectionSync.selection().repositoryFor(ALICE));
        assertEquals(Optional.empty(), PlayerSelectionSync.selection().repositoryFor(BOB));
    }

    // --- acceptance: join resolves the defined state --------------------

    @Test
    void joinResolvesOnlyAssignedPoolDimensions() {
        metadata().assign("alpha");
        Identifier alphaDimension = metadata().entryIfPresent("alpha").orElseThrow().dimensionId();

        // An assigned pool dimension selects its repository.
        PlayerSelectionSync.onJoin(player(ALICE, levelAt(alphaDimension)), server);
        assertEquals(Optional.of("alpha"), PlayerSelectionSync.selection().repositoryFor(ALICE));

        // An unassigned pool dimension, the overworld, the legacy workspace,
        // and an unknown dimension all produce a cleared selection.
        PlayerSelectionSync.onJoin(player(BOB, levelAt(unassignedPoolDimension())), server);
        assertEquals(Optional.empty(), PlayerSelectionSync.selection().repositoryFor(BOB));

        PlayerSelectionSync.onJoin(player(BOB, levelAt(OVERWORLD)), server);
        assertEquals(Optional.empty(), PlayerSelectionSync.selection().repositoryFor(BOB));

        PlayerSelectionSync.onJoin(player(BOB, levelAt(WorkspaceLayout.DIMENSION_ID)), server);
        assertEquals(Optional.empty(), PlayerSelectionSync.selection().repositoryFor(BOB));

        PlayerSelectionSync.onJoin(player(BOB, levelAt(UNKNOWN)), server);
        assertEquals(Optional.empty(), PlayerSelectionSync.selection().repositoryFor(BOB));
        // Alice's selection survives all of Bob's joins.
        assertEquals(Optional.of("alpha"), PlayerSelectionSync.selection().repositoryFor(ALICE));
    }

    // --- acceptance: respawn and manual dimension change ----------------

    @Test
    void respawnUpdatesSelectionFromTheNewPlayerDimension() {
        DimensionMetadata metadata = metadata();
        metadata.assign("alpha");
        metadata.assign("beta");
        Identifier alphaDimension = metadata.entryIfPresent("alpha").orElseThrow().dimensionId();
        Identifier betaDimension = metadata.entryIfPresent("beta").orElseThrow().dimensionId();

        PlayerSelectionSync.onJoin(player(ALICE, levelAt(alphaDimension)), server);
        assertEquals(Optional.of("alpha"), PlayerSelectionSync.selection().repositoryFor(ALICE));

        // A same-dimension respawn keeps the selection (idempotent re-resolution).
        PlayerSelectionSync.onRespawn(player(ALICE, levelAt(alphaDimension)));
        assertEquals(Optional.of("alpha"), PlayerSelectionSync.selection().repositoryFor(ALICE));

        // A cross-dimension respawn follows the new player's dimension.
        PlayerSelectionSync.onRespawn(player(ALICE, levelAt(betaDimension)));
        assertEquals(Optional.of("beta"), PlayerSelectionSync.selection().repositoryFor(ALICE));

        // Respawning outside the pool clears the selection.
        PlayerSelectionSync.onRespawn(player(ALICE, levelAt(OVERWORLD)));
        assertEquals(Optional.empty(), PlayerSelectionSync.selection().repositoryFor(ALICE));
    }

    @Test
    void manualDimensionChangeUpdatesOrClearsTheSelection() {
        DimensionMetadata metadata = metadata();
        metadata.assign("alpha");
        metadata.assign("beta");
        Identifier alphaDimension = metadata.entryIfPresent("alpha").orElseThrow().dimensionId();
        Identifier betaDimension = metadata.entryIfPresent("beta").orElseThrow().dimensionId();

        ServerPlayer alice = player(ALICE, levelAt(alphaDimension));
        PlayerSelectionSync.onJoin(alice, server);

        // A manual /execute in ... tp style change to another pool dimension.
        PlayerSelectionSync.onDimensionChange(alice, levelAt(betaDimension));
        assertEquals(Optional.of("beta"), PlayerSelectionSync.selection().repositoryFor(ALICE));

        // Repeated same-dimension events are idempotent.
        PlayerSelectionSync.onDimensionChange(alice, levelAt(betaDimension));
        assertEquals(Optional.of("beta"), PlayerSelectionSync.selection().repositoryFor(ALICE));
        assertEquals(1, PlayerSelectionSync.selection().snapshot().size());

        // Moving to the legacy workspace clears rather than mis-selecting.
        PlayerSelectionSync.onDimensionChange(alice, levelAt(WorkspaceLayout.DIMENSION_ID));
        assertEquals(Optional.empty(), PlayerSelectionSync.selection().repositoryFor(ALICE));
    }

    // --- acceptance: disconnect leaves no stale entries -----------------

    @Test
    void disconnectRemovesTheUuidWithoutStaleEntries() {
        metadata().assign("alpha");
        Identifier alphaDimension = metadata().entryIfPresent("alpha").orElseThrow().dimensionId();

        ServerPlayer alice = player(ALICE, levelAt(alphaDimension));
        ServerPlayer bob = player(BOB, levelAt(alphaDimension));
        PlayerSelectionSync.onJoin(alice, server);
        PlayerSelectionSync.onJoin(bob, server);
        assertTrue(PlayerSelectionSync.selection().snapshot().containsKey(ALICE));
        assertTrue(PlayerSelectionSync.selection().snapshot().containsKey(BOB));

        PlayerSelectionSync.onDisconnect(alice);
        assertEquals(Optional.empty(), PlayerSelectionSync.selection().repositoryFor(ALICE));
        assertFalse(PlayerSelectionSync.selection().snapshot().containsKey(ALICE));
        // Bob's selection is untouched.
        assertEquals(Optional.of("alpha"), PlayerSelectionSync.selection().repositoryFor(BOB));

        // Disconnecting twice (or a null player) is a safe no-op.
        assertDoesNotThrow(() -> PlayerSelectionSync.onDisconnect(alice));
        assertDoesNotThrow(() -> PlayerSelectionSync.onDisconnect(null));
        assertEquals(1, PlayerSelectionSync.selection().snapshot().size());
    }

    // --- acceptance: server stop resets state ---------------------------

    @Test
    void serverStopResetsAllSelections() {
        DimensionMetadata metadata = metadata();
        metadata.assign("alpha");
        metadata.assign("beta");
        Identifier alphaDimension = metadata.entryIfPresent("alpha").orElseThrow().dimensionId();
        Identifier betaDimension = metadata.entryIfPresent("beta").orElseThrow().dimensionId();

        PlayerSelectionSync.onJoin(player(ALICE, levelAt(alphaDimension)), server);
        PlayerSelectionSync.onJoin(player(BOB, levelAt(betaDimension)), server);
        assertEquals(2, PlayerSelectionSync.selection().snapshot().size());

        // What the SERVER_STOPPED hook triggers.
        PlayerSelectionSync.clearAll();
        assertTrue(PlayerSelectionSync.selection().snapshot().isEmpty());
        assertEquals(Optional.empty(), PlayerSelectionSync.selection().repositoryFor(ALICE));
        assertEquals(Optional.empty(), PlayerSelectionSync.selection().repositoryFor(BOB));

        // A re-join after the reset derives a fresh selection.
        PlayerSelectionSync.onJoin(player(ALICE, levelAt(alphaDimension)), server);
        assertEquals(Optional.of("alpha"), PlayerSelectionSync.selection().repositoryFor(ALICE));
    }

    // --- the pure resolution rule ---------------------------------------

    @Test
    void resolverIsPureAndNeverGuessesOnAmbiguity() {
        List<DimensionMetadata.Entry> entries = List.of(
                new DimensionMetadata.Entry("alpha", 3, DimensionMetadata.Bounds.defaultBounds()),
                new DimensionMetadata.Entry("beta", 7, DimensionMetadata.Bounds.defaultBounds()));
        Identifier alphaDimension = DimensionMetadata.dimensionId(3);

        assertEquals(Optional.of("alpha"),
                PlayerSelectionSync.resolveRepository(alphaDimension, entries));
        assertEquals(Optional.of("beta"),
                PlayerSelectionSync.resolveRepository(DimensionMetadata.dimensionId(7), entries));

        // Non-pool and unknown dimensions match nothing.
        assertEquals(Optional.empty(), PlayerSelectionSync.resolveRepository(OVERWORLD, entries));
        assertEquals(Optional.empty(),
                PlayerSelectionSync.resolveRepository(WorkspaceLayout.DIMENSION_ID, entries));
        assertEquals(Optional.empty(), PlayerSelectionSync.resolveRepository(UNKNOWN, entries));

        // Degenerate inputs clear instead of throwing or guessing.
        assertEquals(Optional.empty(), PlayerSelectionSync.resolveRepository(alphaDimension, List.of()));
        assertEquals(Optional.empty(), PlayerSelectionSync.resolveRepository(alphaDimension, null));
        assertEquals(Optional.empty(), PlayerSelectionSync.resolveRepository(null, entries));

        // Ambiguity (two entries claiming one dimension) never selects.  The
        // metadata loader rejects duplicate pool indices, so this is
        // defensive, but the rule must stay safe if state is ever edited.
        List<DimensionMetadata.Entry> ambiguous = List.of(
                new DimensionMetadata.Entry("alpha", 3, DimensionMetadata.Bounds.defaultBounds()),
                new DimensionMetadata.Entry("beta", 3, DimensionMetadata.Bounds.defaultBounds()));
        assertEquals(Optional.empty(),
                PlayerSelectionSync.resolveRepository(alphaDimension, ambiguous));
    }

    // --- fail-safe metadata errors ---------------------------------------

    @Test
    void metadataFailureClearsInsteadOfGuessing() throws IOException {
        // Corrupt the state file so service (and therefore metadata)
        // creation fails explicitly.
        Path stateDirectory = tempDir.resolve("git4mc");
        Files.createDirectories(stateDirectory);
        Files.writeString(stateDirectory.resolve("dimension-metadata.tsv"),
                "this is not a valid metadata header\n", StandardCharsets.UTF_8);

        ServerPlayer alice = player(ALICE, levelAt(DimensionMetadata.dimensionId(5)));
        assertDoesNotThrow(() -> PlayerSelectionSync.onJoin(alice, server));
        assertEquals(Optional.empty(), PlayerSelectionSync.selection().repositoryFor(ALICE));

        // A missing server also fails safe instead of throwing into the
        // event dispatch.
        assertDoesNotThrow(() -> PlayerSelectionSync.onJoin(
                player(BOB, levelAt(DimensionMetadata.dimensionId(5))), null));
        assertEquals(Optional.empty(), PlayerSelectionSync.selection().repositoryFor(BOB));

        // Defensive null handling on the remaining hooks.
        assertDoesNotThrow(() -> PlayerSelectionSync.onJoin(null, server));
        assertDoesNotThrow(() -> PlayerSelectionSync.onRespawn(null));
        assertDoesNotThrow(() -> PlayerSelectionSync.onDimensionChange(
                player(ALICE, levelAt(DimensionMetadata.dimensionId(5))), null));
    }

    // --- store reachability for tasks 28/29 ------------------------------

    @Test
    void selectionStoreIsReachableForLaterTasks() {
        PlayerRepositorySelection store = PlayerSelectionSync.selection();
        assertSame(store, PlayerSelectionSync.selection());

        // Tasks 28/29 can read (and the store remains writable) through the
        // plain static accessor without touching service or command wiring.
        store.select(ALICE, "alpha");
        assertEquals(Optional.of("alpha"), store.repositoryFor(ALICE));

        PlayerSelectionSync.clearAll();
        assertTrue(store.snapshot().isEmpty());
    }
}
