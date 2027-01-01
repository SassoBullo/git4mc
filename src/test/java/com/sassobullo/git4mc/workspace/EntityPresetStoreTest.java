package com.sassobullo.git4mc.workspace;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task 48: the per-repository entity capture preset store, mirroring the
 * {@link BlockIgnoreStore} persistence contract: default
 * {@link EntityPreset#NONE} for every repository which has not chosen
 * another preset, sorted deterministic v1 rows, a {@code none} row which
 * never round-trips, idempotent no-ops that never rewrite the file, loud
 * failure on structurally malformed state with line information, atomic-only
 * writes with in-memory rollback on a failed persist, and live pickup of
 * externally edited state.
 */
class EntityPresetStoreTest {
    private static final String HEADER = "# git4mc entity presets v1";

    @TempDir
    Path tempDir;

    @Test
    void unknownRepositoriesDefaultToNoneAndSelectionsRoundTripAcrossRestart()
            throws IOException {
        Path stateFile = tempDir.resolve(EntityPresetStore.STATE_FILE_NAME);
        EntityPresetStore store = new EntityPresetStore(stateFile);

        // Every repository which has not chosen a preset — including every
        // pre-task-48 repository — defaults to none.
        assertEquals(EntityPreset.NONE, store.preset("demo"));
        assertEquals(EntityPreset.NONE, store.preset("unknown"));

        // Insertion order must not leak into the persisted state: rows are
        // sorted by repository name so the file is deterministic.
        store.set("zeta", EntityPreset.ITEMS);
        store.set("demo", EntityPreset.ALL);
        store.set("alpha", EntityPreset.ITEMS);

        // The persisted v1 format: version header, then one tab-separated
        // row per repository whose preset is NOT the default, sorted by
        // repository name.
        assertEquals(List.of(
                HEADER,
                "alpha\titems",
                "demo\tall",
                "zeta\titems"), Files.readAllLines(stateFile, StandardCharsets.UTF_8));

        // A fresh store below the same file — a server restart — restores
        // exactly the same state; a repository without a row stays none.
        EntityPresetStore restarted = new EntityPresetStore(stateFile);
        assertEquals(EntityPreset.ITEMS, restarted.preset("alpha"));
        assertEquals(EntityPreset.ALL, restarted.preset("demo"));
        assertEquals(EntityPreset.ITEMS, restarted.preset("zeta"));
        assertEquals(EntityPreset.NONE, restarted.preset("unknown"));
    }

    @Test
    void selectingNoneDropsTheRowAndNeverRoundTripsIt() throws IOException {
        Path stateFile = tempDir.resolve(EntityPresetStore.STATE_FILE_NAME);
        EntityPresetStore store = new EntityPresetStore(stateFile);
        store.set("demo", EntityPreset.ITEMS);
        store.set("other", EntityPreset.ALL);

        // Selecting none supersedes the previous selection and drops the row:
        // the default has no persisted representation.
        store.set("demo", EntityPreset.NONE);

        assertEquals(EntityPreset.NONE, store.preset("demo"));
        assertEquals(EntityPreset.ALL, store.preset("other"));
        assertEquals(List.of(HEADER, "other\tall"),
                Files.readAllLines(stateFile, StandardCharsets.UTF_8));

        // And a hand-edited explicit 'none' row is tolerated on load like the
        // block store's empty id field, but it never round-trips as a row.
        Files.writeString(stateFile, HEADER + "\ndemo\tnone\nother\tall\n",
                StandardCharsets.UTF_8);
        EntityPresetStore restarted = new EntityPresetStore(stateFile);
        assertEquals(EntityPreset.NONE, restarted.preset("demo"));
        restarted.set("demo", EntityPreset.ITEMS);
        assertEquals(List.of(HEADER, "demo\titems", "other\tall"),
                Files.readAllLines(stateFile, StandardCharsets.UTF_8));
    }

    @Test
    void clearIsEquivalentToSelectingNone() throws IOException {
        Path stateFile = tempDir.resolve(EntityPresetStore.STATE_FILE_NAME);
        EntityPresetStore store = new EntityPresetStore(stateFile);
        store.set("demo", EntityPreset.ALL);

        store.clear("demo");

        assertEquals(EntityPreset.NONE, store.preset("demo"));
        assertEquals(List.of(HEADER), Files.readAllLines(stateFile, StandardCharsets.UTF_8));
        // Clearing a repository which already has no stored preset is an
        // idempotent no-op and never creates a file of its own.
        store.clear("nolist");
        assertEquals(List.of(HEADER), Files.readAllLines(stateFile, StandardCharsets.UTF_8));
    }

    @Test
    void noOpMutationsNeverRewriteTheStateFile() throws Exception {
        Path stateFile = tempDir.resolve(EntityPresetStore.STATE_FILE_NAME);
        EntityPresetStore store = new EntityPresetStore(stateFile);
        store.set("demo", EntityPreset.ITEMS);
        String persisted = Files.readString(stateFile, StandardCharsets.UTF_8);
        FileTime writtenAt = Files.getLastModifiedTime(stateFile);

        // Let the clock move so a hidden rewrite would change the timestamp.
        Thread.sleep(5);

        // Re-selecting the current preset is an idempotent no-op ...
        store.set("demo", EntityPreset.ITEMS);
        // ... and so is clearing a repository which already has no preset.
        store.clear("nolist");
        // Selecting none for a repository without a stored preset is the
        // same no-op.
        store.set("nolist", EntityPreset.NONE);

        assertEquals(persisted, Files.readString(stateFile, StandardCharsets.UTF_8));
        assertEquals(writtenAt, Files.getLastModifiedTime(stateFile));
        assertFalse(Files.exists(tempDir.resolve("nolist")));
        assertEquals(EntityPreset.ITEMS, store.preset("demo"));
    }

    @Test
    void aFailedPersistRollsTheInMemoryEntryBack() throws IOException {
        // Point the state file below a regular file: the durable write can
        // never create its parent directory, so persist fails deterministically.
        Path blocker = Files.writeString(tempDir.resolve("not-a-directory"), "");
        EntityPresetStore store =
                new EntityPresetStore(blocker.resolve(EntityPresetStore.STATE_FILE_NAME));

        // The first mutation must fail loudly ...
        assertThrows(UncheckedIOException.class,
                () -> store.set("demo", EntityPreset.ITEMS));
        // ... and the in-memory state rolled back to the durable (empty)
        // state: the repository still reports the default.
        assertEquals(EntityPreset.NONE, store.preset("demo"));
        // A later selection for the same repository fails the same way and
        // keeps the rolled-back default.
        assertThrows(UncheckedIOException.class,
                () -> store.set("demo", EntityPreset.ALL));
        assertEquals(EntityPreset.NONE, store.preset("demo"));
        // A second repository's failed persist rolls back the same way.
        assertThrows(UncheckedIOException.class,
                () -> store.set("other", EntityPreset.ALL));
        assertEquals(EntityPreset.NONE, store.preset("other"));
    }

    @Test
    void externallyEditedStateIsPickedUpByReload() throws IOException {
        Path stateFile = tempDir.resolve(EntityPresetStore.STATE_FILE_NAME);
        EntityPresetStore store = new EntityPresetStore(stateFile);
        store.set("demo", EntityPreset.ITEMS);

        // An external editor rewrites the state: demo drops out and another
        // repository gains a preset.
        Files.writeString(stateFile, HEADER + "\nother\tall\n", StandardCharsets.UTF_8);

        // Every read reloads the file when it is present, so the externally
        // edited state is observed without a restart.
        assertEquals(EntityPreset.NONE, store.preset("demo"));
        assertEquals(EntityPreset.ALL, store.preset("other"));
    }

    @Test
    void atomicOnlyWritesLeaveNoTemporaryFilesBehind() throws IOException {
        Path stateFile = tempDir.resolve(EntityPresetStore.STATE_FILE_NAME);
        EntityPresetStore store = new EntityPresetStore(stateFile);

        store.set("demo", EntityPreset.ITEMS);
        store.set("other", EntityPreset.ALL);
        store.set("demo", EntityPreset.NONE);

        // Only the conventional state file remains: every persist is a
        // temporary file plus ATOMIC_MOVE with best-effort cleanup.
        try (Stream<Path> entries = Files.list(tempDir)) {
            List<String> names = entries.map(path -> path.getFileName().toString()).sorted()
                    .toList();
            assertEquals(List.of(EntityPresetStore.STATE_FILE_NAME), names);
        }
    }

    @Test
    void repositoriesAreFullyIsolated() {
        EntityPresetStore store = new EntityPresetStore();
        store.set("demo", EntityPreset.ITEMS);
        store.set("other", EntityPreset.ALL);

        store.clear("demo");

        assertEquals(EntityPreset.NONE, store.preset("demo"));
        assertEquals(EntityPreset.ALL, store.preset("other"));
    }

    @Test
    void invalidRepositoryNamesAndNullPresetsAreRejectedBeforeAnyStateChange()
            throws IOException {
        Path stateFile = tempDir.resolve(EntityPresetStore.STATE_FILE_NAME);
        EntityPresetStore store = new EntityPresetStore(stateFile);

        // Unsafe repository names are rejected like everywhere else.
        assertThrows(IllegalArgumentException.class,
                () -> store.set("", EntityPreset.ITEMS));
        assertThrows(IllegalArgumentException.class,
                () -> store.set(".hidden", EntityPreset.ITEMS));
        assertThrows(IllegalArgumentException.class,
                () -> store.set("a/b", EntityPreset.ITEMS));
        assertThrows(IllegalArgumentException.class,
                () -> store.set("a\\b", EntityPreset.ITEMS));
        assertThrows(IllegalArgumentException.class,
                () -> store.set("bad name", EntityPreset.ITEMS));
        assertThrows(IllegalArgumentException.class, () -> store.preset(""));
        // A null preset is rejected explicitly.
        assertThrows(NullPointerException.class, () -> store.set("demo", null));
        // No state was created by any rejected mutation.
        assertFalse(Files.exists(stateFile));
    }

    @Test
    void structurallyMalformedStateFailsLoudlyWithLineInformation() throws IOException {
        // Every malformed shape fails explicitly with the state file and the
        // offending line number, mirroring the block store contract: a
        // corrupt file is never silently replaced by the default.
        assertStateFails("# git4mc entity presets v9\n", 1, "expected header");
        assertStateFails("demo\titems\n", 1, "expected header");
        assertStateFails(HEADER + "\ndemo\n", 2, "expected 2 tab-separated fields");
        assertStateFails(HEADER + "\ndemo\titems\textra\n", 2, "expected 2 tab-separated fields");
        assertStateFails(HEADER + "\ndemo\tanimals\n", 2, "Unknown entity preset 'animals'");
        assertStateFails(HEADER + "\n.hidden\titems\n", 2, "invalid repository name");
        assertStateFails(HEADER + "\ndemo\titems\ndemo\tall\n", 3, "duplicate repository");
    }

    @Test
    void stateFileConventionsResolvePredictably() throws IOException {
        // The in-memory store has no state file at all.
        EntityPresetStore memory = new EntityPresetStore();
        assertTrue(memory.stateFile().isEmpty());
        memory.set("demo", EntityPreset.ITEMS);
        assertEquals(EntityPreset.ITEMS, memory.preset("demo"));

        // The save's state directory resolves the conventional file name.
        EntityPresetStore belowDirectory = EntityPresetStore.forStateDirectory(tempDir);
        assertEquals(tempDir.resolve(EntityPresetStore.STATE_FILE_NAME),
                belowDirectory.stateFile().orElseThrow());

        // An existing directory passed as the state file itself resolves the
        // same conventional name inside it.
        Path nestedDirectory = Files.createDirectories(tempDir.resolve("nested"));
        EntityPresetStore nested = new EntityPresetStore(nestedDirectory);
        assertEquals(nestedDirectory.resolve(EntityPresetStore.STATE_FILE_NAME),
                nested.stateFile().orElseThrow());

        // An explicit file path is used verbatim.
        Path explicit = tempDir.resolve("custom.tsv");
        assertEquals(explicit, new EntityPresetStore(explicit).stateFile().orElseThrow());

        assertThrows(NullPointerException.class, () -> EntityPresetStore.forStateDirectory(null));
    }

    private void assertStateFails(String contents, int expectedLine, String expectedFragment)
            throws IOException {
        Path stateFile = tempDir.resolve("malformed.tsv");
        Files.writeString(stateFile, contents, StandardCharsets.UTF_8);
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> new EntityPresetStore(stateFile));
        assertTrue(error.getMessage().contains(stateFile.toString()),
                "the failure must name the state file: " + error.getMessage());
        assertTrue(error.getMessage().contains("at line " + expectedLine),
                "the failure must name the offending line: " + error.getMessage());
        assertTrue(error.getMessage().contains(expectedFragment),
                "the failure must carry the reason '" + expectedFragment + "': "
                        + error.getMessage());
    }
}
