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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task 30 (GitHub issue #1): the per-repository block ignore store.
 *
 * <p>The store is deliberately registry-free and world-free — pure durable
 * state below the save's {@code data/git4mc/} directory — so these tests run
 * without a Minecraft bootstrap and cover the full contract: sorted
 * deterministic v1 rows, per-repository isolation, idempotent no-ops that
 * never rewrite the file, row removal when the last identifier goes,
 * loud failure on structurally malformed state, in-memory rollback on a
 * failed persist, and the storage-boundary identifier validation which
 * never consults the block registry (resolution happens at the command/GUI
 * boundary, and capture skips identifiers which no longer resolve).</p>
 */
class BlockIgnoreStoreTest {
    private static final String HEADER = "# git4mc block ignore rules v1";

    @TempDir
    Path tempDir;

    @Test
    void roundTripsSortedDeterministicRowsAndRestoresAfterRestart() throws IOException {
        Path stateFile = tempDir.resolve(BlockIgnoreStore.STATE_FILE_NAME);
        BlockIgnoreStore store = new BlockIgnoreStore(stateFile);

        // Insertion order must not leak into the persisted state: rows and
        // identifiers are sorted so the file is deterministic.
        store.add("demo", "minecraft:stone");
        store.add("demo", "minecraft:dirt");
        store.add("other", "minecraft:cobblestone");
        store.add("demo", "minecraft:glass");
        store.add("demo", "minecraft:bedrock");

        assertEquals(List.of("minecraft:bedrock", "minecraft:dirt", "minecraft:glass",
                "minecraft:stone"), store.ignoredBlocks("demo"));
        assertEquals(List.of("minecraft:cobblestone"), store.ignoredBlocks("other"));
        assertTrue(store.isIgnored("demo", "minecraft:stone"));
        assertFalse(store.isIgnored("other", "minecraft:stone"));
        // A null identifier is simply not ignored; queries stay lenient.
        assertFalse(store.isIgnored("demo", null));

        // The persisted v1 format: header, then one tab-separated row per
        // repository with a non-empty list, sorted by repository name,
        // identifiers joined with ';' in sorted order.
        List<String> lines = Files.readAllLines(stateFile, StandardCharsets.UTF_8);
        assertEquals(List.of(
                HEADER,
                "demo\tminecraft:bedrock;minecraft:dirt;minecraft:glass;minecraft:stone",
                "other\tminecraft:cobblestone"), lines);

        // A fresh store below the same file — a server restart — restores
        // exactly the same state.
        BlockIgnoreStore restarted = new BlockIgnoreStore(stateFile);
        assertEquals(List.of("minecraft:bedrock", "minecraft:dirt", "minecraft:glass",
                "minecraft:stone"), restarted.ignoredBlocks("demo"));
        assertEquals(List.of("minecraft:cobblestone"), restarted.ignoredBlocks("other"));
        assertTrue(restarted.isIgnored("demo", "minecraft:bedrock"));
        // A repository which ignores nothing reports an empty list.
        assertTrue(restarted.ignoredBlocks("unknown").isEmpty());
    }

    @Test
    void noOpMutationsNeverRewriteTheStateFile() throws Exception {
        Path stateFile = tempDir.resolve(BlockIgnoreStore.STATE_FILE_NAME);
        BlockIgnoreStore store = new BlockIgnoreStore(stateFile);
        store.add("demo", "minecraft:stone");
        String persisted = Files.readString(stateFile, StandardCharsets.UTF_8);
        FileTime writtenAt = Files.getLastModifiedTime(stateFile);

        // Let the clock move so a hidden rewrite would change the timestamp.
        Thread.sleep(5);

        // Adding an already ignored identifier is an idempotent no-op.
        store.add("demo", "minecraft:stone");
        // Removing an identifier the repository does not ignore is a no-op.
        store.remove("demo", "minecraft:dirt");
        // Clearing a repository without a list is a no-op.
        store.clear("nolist");

        assertEquals(persisted, Files.readString(stateFile, StandardCharsets.UTF_8));
        assertEquals(writtenAt, Files.getLastModifiedTime(stateFile));
        // The no-op clear never created a file for the listless repository.
        assertFalse(Files.exists(tempDir.resolve("nolist")));
        assertEquals(List.of("minecraft:stone"), store.ignoredBlocks("demo"));
    }

    @Test
    void removingTheLastIdentifierDropsTheRowEntirely() throws IOException {
        Path stateFile = tempDir.resolve(BlockIgnoreStore.STATE_FILE_NAME);
        BlockIgnoreStore store = new BlockIgnoreStore(stateFile);
        store.add("demo", "minecraft:stone");
        store.add("other", "minecraft:dirt");

        store.remove("demo", "minecraft:stone");

        assertTrue(store.ignoredBlocks("demo").isEmpty());
        // The empty row never round-trips: only the other repository remains.
        assertEquals(List.of(HEADER, "other\tminecraft:dirt"),
                Files.readAllLines(stateFile, StandardCharsets.UTF_8));
        // And the surviving row is untouched after a restart.
        BlockIgnoreStore restarted = new BlockIgnoreStore(stateFile);
        assertTrue(restarted.ignoredBlocks("demo").isEmpty());
        assertEquals(List.of("minecraft:dirt"), restarted.ignoredBlocks("other"));
    }

    @Test
    void repositoriesAreFullyIsolated() {
        BlockIgnoreStore store = new BlockIgnoreStore();
        store.add("demo", "minecraft:stone");
        store.add("other", "minecraft:dirt");

        store.clear("demo");

        assertEquals(List.of(), store.ignoredBlocks("demo"));
        assertEquals(List.of("minecraft:dirt"), store.ignoredBlocks("other"));
        assertFalse(store.isIgnored("demo", "minecraft:stone"));
        assertTrue(store.isIgnored("other", "minecraft:dirt"));
    }

    @Test
    void invalidIdentifiersAndRepositoryNamesAreRejectedBeforeAnyStateChange() throws IOException {
        Path stateFile = tempDir.resolve(BlockIgnoreStore.STATE_FILE_NAME);
        BlockIgnoreStore store = new BlockIgnoreStore(stateFile);

        // Storage-bound shape violations (never a registry check).
        assertThrows(IllegalArgumentException.class, () -> store.add("demo", ""));
        assertThrows(IllegalArgumentException.class, () -> store.add("demo", " minecraft:stone"));
        assertThrows(IllegalArgumentException.class, () -> store.add("demo", "minecraft:st one"));
        assertThrows(IllegalArgumentException.class, () -> store.add("demo", "a\tb"));
        assertThrows(IllegalArgumentException.class, () -> store.add("demo", "minecraft:stone;minecraft:dirt"));
        assertThrows(IllegalArgumentException.class, () -> store.add("demo", "stone\u0000"));
        assertThrows(IllegalArgumentException.class, () -> store.add("demo", "a".repeat(129)));
        // The 128-character storage bound itself is accepted.
        store.add("demo", "a".repeat(128));
        // Unsafe repository names are rejected like everywhere else.
        assertThrows(IllegalArgumentException.class, () -> store.add("", "minecraft:stone"));
        assertThrows(IllegalArgumentException.class, () -> store.add(".hidden", "minecraft:stone"));
        assertThrows(IllegalArgumentException.class, () -> store.add("a/b", "minecraft:stone"));
        assertThrows(IllegalArgumentException.class, () -> store.add("a\\b", "minecraft:stone"));
        assertThrows(IllegalArgumentException.class, () -> store.add("bad name", "minecraft:stone"));
        // The remove boundary validates the same shape so a typo surfaces
        // instead of silently no-oping.
        assertThrows(IllegalArgumentException.class, () -> store.remove("demo", "minecraft:st one"));

        // None of the rejected mutations changed the state: only the valid
        // 128-character identifier was stored.
        assertEquals(List.of("a".repeat(128)), store.ignoredBlocks("demo"));
        assertEquals(List.of(HEADER, "demo\t" + "a".repeat(128)),
                Files.readAllLines(stateFile, StandardCharsets.UTF_8));
    }

    @Test
    void staleIdentifiersAreStoredAndRemovableWithoutRegistryAccess() {
        // The store never consults the block registry: an identifier which
        // no longer resolves to a real block is stored like any other, and
        // the remove boundary can clean it up without a registry check.
        // (Capture skips unresolvable identifiers with a warning instead.)
        BlockIgnoreStore store = new BlockIgnoreStore();
        store.add("demo", "minecraft:not_a_real_block");

        assertTrue(store.isIgnored("demo", "minecraft:not_a_real_block"));
        store.remove("demo", "minecraft:not_a_real_block");
        assertTrue(store.ignoredBlocks("demo").isEmpty());
    }

    @Test
    void structurallyMalformedStateFailsLoudlyInsteadOfResetting() throws IOException {
        // Every malformed shape fails explicitly at construction, mirroring
        // the task 18 metadata contract: a corrupt file is never silently
        // replaced by an empty list.
        assertStateFails("# git4mc block ignore rules v9\n");
        assertStateFails("demo\tminecraft:stone\n");
        assertStateFails(HEADER + "\ndemo\n");
        assertStateFails(HEADER + "\ndemo\tminecraft:stone\textra\n");
        assertStateFails(HEADER + "\ndemo\tminecraft:stone\ndemo\tminecraft:dirt\n");
        assertStateFails(HEADER + "\ndemo\tminecraft:stone;minecraft:stone\n");
        assertStateFails(HEADER + "\ndemo\tminecraft:stone;;minecraft:dirt\n");
        assertStateFails(HEADER + "\n.hidden\tminecraft:stone\n");
        assertStateFails(HEADER + "\ndemo\t" + "a".repeat(129) + "\n");
    }

    @Test
    void anEmptyIdFieldIsToleratedAndNeverRoundTripsAsARow() throws IOException {
        // An empty id field means "ignores nothing": it is tolerated on
        // load (hand-edited state) but never persisted as a row.
        Path stateFile = tempDir.resolve(BlockIgnoreStore.STATE_FILE_NAME);
        Files.writeString(stateFile, HEADER + "\ndemo\t\nother\tminecraft:dirt\n",
                StandardCharsets.UTF_8);
        BlockIgnoreStore store = new BlockIgnoreStore(stateFile);

        assertTrue(store.ignoredBlocks("demo").isEmpty());
        assertEquals(List.of("minecraft:dirt"), store.ignoredBlocks("other"));

        store.add("demo", "minecraft:stone");
        assertEquals(List.of(HEADER,
                "demo\tminecraft:stone",
                "other\tminecraft:dirt"), Files.readAllLines(stateFile, StandardCharsets.UTF_8));
    }

    @Test
    void aFailedPersistRollsTheInMemoryEntryBack() throws IOException {
        // Point the state file below a regular file: the durable write can
        // never create its parent directory, so persist fails deterministically.
        Path blocker = Files.writeString(tempDir.resolve("not-a-directory"), "");
        BlockIgnoreStore store = new BlockIgnoreStore(blocker.resolve(BlockIgnoreStore.STATE_FILE_NAME));

        // The first mutation must fail loudly ...
        assertThrows(UncheckedIOException.class, () -> store.add("demo", "minecraft:stone"));
        // ... and the in-memory state rolled back to the durable (empty) state.
        assertTrue(store.ignoredBlocks("demo").isEmpty());
        // A second repository's failed persist rolls back the same way.
        assertThrows(UncheckedIOException.class, () -> store.add("other", "minecraft:dirt"));
        assertTrue(store.ignoredBlocks("other").isEmpty());
    }

    @Test
    void stateFileConventionsResolvePredictably() throws IOException {
        // The in-memory store has no state file at all.
        BlockIgnoreStore memory = new BlockIgnoreStore();
        assertTrue(memory.stateFile().isEmpty());
        memory.add("demo", "minecraft:stone");
        assertEquals(List.of("minecraft:stone"), memory.ignoredBlocks("demo"));

        // The save's state directory resolves the conventional file name.
        BlockIgnoreStore belowDirectory = BlockIgnoreStore.forStateDirectory(tempDir);
        assertEquals(tempDir.resolve(BlockIgnoreStore.STATE_FILE_NAME),
                belowDirectory.stateFile().orElseThrow());

        // An existing directory passed as the state file itself resolves the
        // same conventional name inside it.
        Path nestedDirectory = Files.createDirectories(tempDir.resolve("nested"));
        BlockIgnoreStore nested = new BlockIgnoreStore(nestedDirectory);
        assertEquals(nestedDirectory.resolve(BlockIgnoreStore.STATE_FILE_NAME),
                nested.stateFile().orElseThrow());

        // An explicit file path is used verbatim.
        Path explicit = tempDir.resolve("custom.tsv");
        assertEquals(explicit, new BlockIgnoreStore(explicit).stateFile().orElseThrow());

        assertThrows(NullPointerException.class, () -> BlockIgnoreStore.forStateDirectory(null));
    }

    private void assertStateFails(String contents) throws IOException {
        Path stateFile = tempDir.resolve("malformed.tsv");
        Files.writeString(stateFile, contents, StandardCharsets.UTF_8);
        assertThrows(IllegalStateException.class, () -> new BlockIgnoreStore(stateFile));
    }
}