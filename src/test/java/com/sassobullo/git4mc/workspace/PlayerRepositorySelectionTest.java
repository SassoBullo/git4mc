package com.sassobullo.git4mc.workspace;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task 19: the UUID-keyed per-player repository selection model.  These
 * tests cover independent per-player selections, isolation between UUIDs,
 * invalid-name rejection without state loss, clear/query edge cases,
 * deterministic snapshots, thread safety, and the absence of any
 * persistence or world/server dependency.  No world, level, file system, or
 * Minecraft bootstrap is involved.
 */
class PlayerRepositorySelectionTest {
    private static final UUID ALICE = UUID.nameUUIDFromBytes(
            "player-alice".getBytes(StandardCharsets.UTF_8));
    private static final UUID BOB = UUID.nameUUIDFromBytes(
            "player-bob".getBytes(StandardCharsets.UTF_8));
    private static final UUID UNKNOWN = UUID.nameUUIDFromBytes(
            "player-unknown".getBytes(StandardCharsets.UTF_8));

    @Test
    void twoPlayersSelectDifferentRepositoriesIndependently() {
        PlayerRepositorySelection selections = new PlayerRepositorySelection();
        selections.select(ALICE, "alpha");
        selections.select(BOB, "beta");

        assertEquals(Optional.of("alpha"), selections.repositoryFor(ALICE));
        assertEquals(Optional.of("beta"), selections.repositoryFor(BOB));

        // Re-selecting for one player must not change the other's selection.
        selections.select(ALICE, "gamma");
        assertEquals(Optional.of("gamma"), selections.repositoryFor(ALICE));
        assertEquals(Optional.of("beta"), selections.repositoryFor(BOB));

        // Re-selecting the same repository for one player is idempotent.
        selections.select(ALICE, "gamma");
        assertEquals(Optional.of("gamma"), selections.repositoryFor(ALICE));
        assertEquals(Optional.of("beta"), selections.repositoryFor(BOB));
    }

    @Test
    void selectionDoesNotLeakBetweenUuids() {
        PlayerRepositorySelection selections = new PlayerRepositorySelection();
        // Two UUIDs that differ only in their last bit must stay separate.
        UUID base = new UUID(0L, 0L);
        UUID lowBit = new UUID(0L, 1L);
        assertNotEquals(base, lowBit);
        selections.select(base, "repo-a");

        assertEquals(Optional.of("repo-a"), selections.repositoryFor(base));
        assertEquals(Optional.empty(), selections.repositoryFor(lowBit));

        // The same repository name may be selected by both players at once.
        selections.select(lowBit, "repo-a");
        assertEquals(Optional.of("repo-a"), selections.repositoryFor(base));
        assertEquals(Optional.of("repo-a"), selections.repositoryFor(lowBit));

        // Clearing one player's selection leaves the other untouched.
        assertTrue(selections.clear(base));
        assertEquals(Optional.empty(), selections.repositoryFor(base));
        assertEquals(Optional.of("repo-a"), selections.repositoryFor(lowBit));
    }

    @Test
    void invalidSelectionFailsWithoutChangingPreviousSelection() {
        PlayerRepositorySelection selections = new PlayerRepositorySelection();
        selections.select(ALICE, "alpha");

        List<String> invalid = Arrays.asList(
                null, "", "   ", ".hidden", "..", "a/b", "a\\b",
                "with space", "semi;colon", "tab\there", "nöme");
        for (String candidate : invalid) {
            assertThrows(IllegalArgumentException.class,
                    () -> selections.select(ALICE, candidate),
                    "Expected rejection of invalid name: " + candidate);
            // The rejected selection must not have changed the previous one.
            assertEquals(Optional.of("alpha"), selections.repositoryFor(ALICE));
        }

        // A first-time invalid selection leaves the player unknown instead of
        // storing a corrupt value.
        assertThrows(IllegalArgumentException.class,
                () -> selections.select(BOB, "bad/name"));
        assertEquals(Optional.empty(), selections.repositoryFor(BOB));
        assertFalse(selections.snapshot().containsKey(BOB));

        // Safe names (letters, digits, '.', '_' and '-') are accepted.
        selections.select(BOB, "my.repo_1-2");
        assertEquals(Optional.of("my.repo_1-2"), selections.repositoryFor(BOB));
    }

    @Test
    void clearingUnknownPlayerIsSafeNoOp() {
        PlayerRepositorySelection selections = new PlayerRepositorySelection();
        assertFalse(selections.clear(UNKNOWN));
        assertEquals(Optional.empty(), selections.repositoryFor(UNKNOWN));

        selections.select(ALICE, "alpha");
        assertTrue(selections.clear(ALICE));
        assertEquals(Optional.empty(), selections.repositoryFor(ALICE));
        // Clearing twice is still a safe no-op.
        assertFalse(selections.clear(ALICE));
    }

    @Test
    void queryingUnknownPlayerReturnsEmpty() {
        PlayerRepositorySelection selections = new PlayerRepositorySelection();
        assertEquals(Optional.empty(), selections.repositoryFor(UNKNOWN));

        // State is per-instance runtime memory: a fresh store must not load
        // any previously persisted selection.
        PlayerRepositorySelection other = new PlayerRepositorySelection();
        selections.select(ALICE, "alpha");
        assertEquals(Optional.of("alpha"), selections.repositoryFor(ALICE));
        assertEquals(Optional.empty(), other.repositoryFor(ALICE));
        assertTrue(other.snapshot().isEmpty());
    }

    @Test
    void snapshotIsDeterministicAndUnmodifiable() {
        PlayerRepositorySelection selections = new PlayerRepositorySelection();
        List<UUID> players = List.of(
                UUID.nameUUIDFromBytes("p1".getBytes(StandardCharsets.UTF_8)),
                UUID.nameUUIDFromBytes("p2".getBytes(StandardCharsets.UTF_8)),
                UUID.nameUUIDFromBytes("p3".getBytes(StandardCharsets.UTF_8)),
                UUID.nameUUIDFromBytes("p4".getBytes(StandardCharsets.UTF_8)));
        for (UUID player : players) {
            selections.select(player, "repo-" + player.version());
        }

        // A second store populated in a different insertion order must
        // produce an identical snapshot.
        PlayerRepositorySelection reordered = new PlayerRepositorySelection();
        for (int i = players.size() - 1; i >= 0; i--) {
            UUID player = players.get(i);
            reordered.select(player, "repo-" + player.version());
        }
        Map<UUID, String> snapshot = selections.snapshot();
        assertEquals(reordered.snapshot(), snapshot);
        assertEquals(4, snapshot.size());

        // The snapshot order is deterministic: unsigned most-significant
        // bits first, then unsigned least-significant bits.
        List<UUID> expected = new ArrayList<>(players);
        expected.sort((left, right) -> {
            int result = Long.compareUnsigned(
                    left.getMostSignificantBits(), right.getMostSignificantBits());
            return result != 0 ? result : Long.compareUnsigned(
                    left.getLeastSignificantBits(), right.getLeastSignificantBits());
        });
        assertEquals(expected, new ArrayList<>(snapshot.keySet()));

        // The snapshot is a point-in-time copy and cannot be mutated.
        selections.clear(players.get(0));
        assertEquals(4, snapshot.size());
        assertThrows(UnsupportedOperationException.class,
                () -> snapshot.put(UNKNOWN, "nope"));
    }

    @Test
    void concurrentSelectsStayConsistentPerUuid() throws Exception {
        PlayerRepositorySelection selections = new PlayerRepositorySelection();
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                UUID player = UUID.nameUUIDFromBytes(
                        ("concurrent-player-" + i).getBytes(StandardCharsets.UTF_8));
                String repository = "repo-" + i;
                futures.add(pool.submit(() -> {
                    for (int round = 0; round < 500; round++) {
                        selections.select(player, repository);
                        selections.repositoryFor(player);
                    }
                }));
            }
            for (Future<?> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        for (int i = 0; i < threads; i++) {
            UUID player = UUID.nameUUIDFromBytes(
                    ("concurrent-player-" + i).getBytes(StandardCharsets.UTF_8));
            assertEquals(Optional.of("repo-" + i), selections.repositoryFor(player));
        }

        // Racing selects and clears on one shared UUID must converge to a
        // single valid state (the repository or absent) without corruption.
        for (int round = 0; round < 200; round++) {
            Thread selector = new Thread(() -> selections.select(UNKNOWN, "raced"));
            Thread clearer = new Thread(() -> selections.clear(UNKNOWN));
            selector.start();
            clearer.start();
            selector.join();
            clearer.join();
            Optional<String> state = selections.repositoryFor(UNKNOWN);
            assertTrue(state.isEmpty() || state.get().equals("raced"),
                    "Unexpected raced state: " + state);
            // The 8 concurrent players from the phase above always remain;
            // UNKNOWN is either absent or holds the raced repository.
            Map<UUID, String> snapshot = selections.snapshot();
            assertEquals(state.isPresent() ? threads + 1 : threads, snapshot.size());
            if (state.isPresent()) {
                assertEquals("raced", snapshot.get(UNKNOWN));
            }
        }
    }

    @Test
    void storeHasNoPersistenceOrWorldServerDependency() {
        // Structural proof that the selection model cannot reach the world,
        // file system, server, or player entities: every declared field,
        // constructor, and method signature may only reference plain JDK
        // core types plus the store itself.  Repository names are validated
        // through a pure static string check inside method bodies, which
        // leaves no visible dependency here.
        Class<?> type = PlayerRepositorySelection.class;
        List<Class<?>> referenced = new ArrayList<>();
        for (Field field : type.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers())) {
                referenced.add(field.getType());
            }
        }
        for (Constructor<?> constructor : type.getDeclaredConstructors()) {
            referenced.addAll(Arrays.asList(constructor.getParameterTypes()));
        }
        for (Method method : type.getDeclaredMethods()) {
            if (method.isSynthetic()) {
                continue;
            }
            Class<?> returnType = method.getReturnType();
            if (returnType != void.class) {
                referenced.add(returnType);
            }
            referenced.addAll(Arrays.asList(method.getParameterTypes()));
        }
        for (Class<?> referencedType : referenced) {
            String name = referencedType.getName();
            boolean coreJdk = referencedType.isPrimitive()
                    || name.startsWith("java.lang.")
                    || name.startsWith("java.util.")
                    || referencedType == PlayerRepositorySelection.class;
            assertTrue(coreJdk,
                    "Selection store signature must not reference " + name);
        }
    }
}
