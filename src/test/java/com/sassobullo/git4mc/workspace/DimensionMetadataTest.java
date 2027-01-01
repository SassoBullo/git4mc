package com.sassobullo.git4mc.workspace;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task 18: the save-backed dimension metadata model, extended by task 24
 * with the per-repository display icon and by task 35 with the foundation
 * material.  These tests cover round trips, deterministic stable IDs, pool
 * exhaustion, duplicate/invalid/malformed state, bounds validation, the
 * task 35 material and bounds setters, atomic-only writes, the read-only
 * compatibility with the legacy {@code workspace-layout.tsv} assignments,
 * and the v1→v2→v3 field compatibility.  No world, level, or dimension
 * resource is involved.
 */
class DimensionMetadataTest {
    private static final String STATE_FILE_NAME = "dimension-metadata.tsv";
    private static final String HEADER = "# git4mc dimension metadata v3";
    private static final String LEGACY_V2_HEADER = "# git4mc dimension metadata v2";
    private static final String LEGACY_HEADER = "# git4mc dimension metadata v1";

    @TempDir
    Path tempDir;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private DimensionMetadata metadataIn(String name) throws IOException {
        Path directory = tempDir.resolve(name);
        Files.createDirectories(directory);
        return DimensionMetadata.forStateDirectory(directory);
    }

    @Test
    void assignmentsRoundTripThroughASecondInstance() throws IOException {
        DimensionMetadata first = metadataIn("round-trip");
        DimensionMetadata.Entry demo = first.assign("demo");
        DimensionMetadata.Entry another = first.assign("another");
        // The deterministic hash of "another" must not collide with "demo" for
        // this assertion to be meaningful; probing handles collisions anyway.
        assertNotEquals(demo.poolIndex(), another.poolIndex());
        assertEquals(demo, first.assign("demo"));

        DimensionMetadata reloaded = metadataIn("round-trip");
        assertEquals(List.of(another, demo), reloaded.entries());

        // The persisted format is deterministic: v3 header first, then
        // entries in repository-name order; an unset icon and an unset
        // foundation material are empty fields.
        Path stateFile = reloaded.stateFile().orElseThrow();
        List<String> lines = Files.readAllLines(stateFile, StandardCharsets.UTF_8);
        assertEquals(HEADER, lines.get(0));
        assertEquals(3, lines.size());
        assertEquals(another.poolIndex() + "\tanother\t0\t0\t0\t64\t256\t64\t\t", lines.get(1));
        assertEquals(demo.poolIndex() + "\tdemo\t0\t0\t0\t64\t256\t64\t\t", lines.get(2));
    }

    @Test
    void customBoundsRoundTripThroughTheStateFile() throws IOException {
        Path directory = tempDir.resolve("custom-bounds");
        Files.createDirectories(directory);
        Files.writeString(directory.resolve(STATE_FILE_NAME), HEADER + "\n"
                + "7\tshifted\t10\t20\t30\t2\t3\t4\t\t\n", StandardCharsets.UTF_8);

        DimensionMetadata metadata = DimensionMetadata.forStateDirectory(directory);
        DimensionMetadata.Entry entry = metadata.entryIfPresent("shifted").orElseThrow();
        assertEquals(7, entry.poolIndex());
        assertEquals(new BlockPos(10, 20, 30), entry.bounds().origin());
        assertEquals(new Vec3i(2, 3, 4), entry.bounds().size());
        // An empty icon field is the default representation; an empty
        // material field is the default bedrock foundation.
        assertNull(entry.icon());
        assertNull(entry.material());
    }

    @Test
    void legacyV2StateRemainsReadableWithDefaultMaterial() throws IOException {
        // Task 35: v2 rows stay readable exactly as they are — the entry
        // carries no material field, so it loads with the default bedrock
        // foundation, and the first persist rewrites the state in v3 form.
        Path directory = tempDir.resolve("legacy-v2");
        Files.createDirectories(directory);
        Files.writeString(directory.resolve(STATE_FILE_NAME), LEGACY_V2_HEADER + "\n"
                + "3\tdemo\t0\t0\t0\t64\t256\t64\tminecraft:stone\n", StandardCharsets.UTF_8);

        DimensionMetadata metadata = DimensionMetadata.forStateDirectory(directory);
        DimensionMetadata.Entry demo = metadata.entryIfPresent("demo").orElseThrow();
        assertEquals(3, demo.poolIndex());
        assertEquals(DimensionMetadata.Bounds.defaultBounds(), demo.bounds());
        assertEquals("minecraft:stone", demo.icon());
        assertNull(demo.material());

        metadata.setIcon("demo", "minecraft:dirt");
        List<String> lines = Files.readAllLines(metadata.stateFile().orElseThrow(),
                StandardCharsets.UTF_8);
        assertEquals(HEADER, lines.get(0));
        // The rewritten v3 row keeps the icon and appends the empty material
        // field.
        assertEquals("3\tdemo\t0\t0\t0\t64\t256\t64\tminecraft:dirt\t", lines.get(1));

        DimensionMetadata reloaded = DimensionMetadata.forStateDirectory(directory);
        assertNull(reloaded.entryIfPresent("demo").orElseThrow().material());
    }

    @Test
    void assignmentIsIdempotentAndDeterministicAcrossStores() throws IOException {
        DimensionMetadata first = metadataIn("deterministic-a");
        DimensionMetadata.Entry assigned = first.assign("demo");
        assertEquals(assigned, first.assign("demo"));
        assertEquals(DimensionMetadata.hashPoolIndex("demo"), assigned.poolIndex());

        // A completely separate store below another directory must derive the
        // same stable ID for the same repository name.
        DimensionMetadata second = metadataIn("deterministic-b");
        assertEquals(assigned.poolIndex(), second.assign("demo").poolIndex());

        // And the assignment survives a reload without being re-randomized.
        assertEquals(assigned, metadataIn("deterministic-a").entryIfPresent("demo").orElseThrow());
    }

    @Test
    void dimensionIdsFollowThePoolNaming() {
        assertEquals(64, DimensionMetadata.POOL_SIZE);
        assertEquals(Identifier.fromNamespaceAndPath("git4mc", "workspace_00"),
                DimensionMetadata.dimensionId(0));
        assertEquals(Identifier.fromNamespaceAndPath("git4mc", "workspace_07"),
                DimensionMetadata.dimensionId(7));
        assertEquals(Identifier.fromNamespaceAndPath("git4mc", "workspace_63"),
                DimensionMetadata.dimensionId(63));
        assertThrows(IllegalArgumentException.class, () -> DimensionMetadata.dimensionId(-1));
        assertThrows(IllegalArgumentException.class, () -> DimensionMetadata.dimensionId(64));

        int hash = DimensionMetadata.hashPoolIndex("demo");
        assertTrue(hash >= 0 && hash < DimensionMetadata.POOL_SIZE);
        assertEquals(hash, DimensionMetadata.hashPoolIndex("demo"));
    }

    @Test
    void poolUsesEveryIndexAndFailsExplicitlyWhenFull() throws IOException {
        DimensionMetadata metadata = metadataIn("pool-full");
        List<Integer> indices = new ArrayList<>();
        for (int i = 0; i < DimensionMetadata.POOL_SIZE; i++) {
            indices.add(metadata.assign(String.format("repo-%02d", i)).poolIndex());
        }
        // 64 unique in-range indices over 64 slots means every pool entry is used.
        List<Integer> sorted = indices.stream().sorted().toList();
        for (int i = 0; i < DimensionMetadata.POOL_SIZE; i++) {
            assertEquals(i, sorted.get(i).intValue());
        }

        // The 65th repository must fail explicitly rather than fall back to
        // the shared workspace dimension.
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> metadata.assign("repo-64"));
        assertTrue(failure.getMessage().contains("pool is full"), failure.getMessage());

        // The refused assignment left the durable state untouched.
        DimensionMetadata reloaded = metadataIn("pool-full");
        assertEquals(64, reloaded.entries().size());
        assertFalse(reloaded.isAssigned("repo-64"));
    }

    @Test
    void duplicateRepositoriesAndPoolIndicesAreRejectedOnLoad() throws IOException {
        Path duplicateRepository = tempDir.resolve("duplicate-repository");
        Files.createDirectories(duplicateRepository);
        Files.writeString(duplicateRepository.resolve(STATE_FILE_NAME), HEADER + "\n"
                + "0\tdemo\t0\t0\t0\t64\t256\t64\t\t\n"
                + "1\tdemo\t0\t0\t0\t64\t256\t64\t\t\n", StandardCharsets.UTF_8);
        IllegalStateException repositoryFailure = assertThrows(IllegalStateException.class,
                () -> DimensionMetadata.forStateDirectory(duplicateRepository));
        assertTrue(repositoryFailure.getMessage().contains("duplicate"),
                repositoryFailure.getMessage());
        assertTrue(repositoryFailure.getMessage().contains("line 3"),
                repositoryFailure.getMessage());

        Path duplicateIndex = tempDir.resolve("duplicate-index");
        Files.createDirectories(duplicateIndex);
        Files.writeString(duplicateIndex.resolve(STATE_FILE_NAME), HEADER + "\n"
                + "3\tdemo\t0\t0\t0\t64\t256\t64\t\t\n"
                + "3\tanother\t0\t0\t0\t64\t256\t64\t\t\n", StandardCharsets.UTF_8);
        IllegalStateException indexFailure = assertThrows(IllegalStateException.class,
                () -> DimensionMetadata.forStateDirectory(duplicateIndex));
        assertTrue(indexFailure.getMessage().contains("duplicate"), indexFailure.getMessage());
    }

    @Test
    void malformedStateFailsExplicitly() throws IOException {
        String[][] malformed = {
            {"wrong header", "# git4mc dimension metadata v9\n"},
            {"entry without header", "0\tdemo\t0\t0\t0\t64\t256\t64\t\t\n"},
            {"too few fields", HEADER + "\n0\tdemo\t0\t0\t0\t64\t256\n"},
            {"too many fields", HEADER + "\n0\tdemo\t0\t0\t0\t64\t256\t64\tminecraft:stone\t9\textra\n"},
            {"v3 row without material field", HEADER + "\n0\tdemo\t0\t0\t0\t64\t256\t64\t\n"},
            {"legacy v2 row without icon field", LEGACY_V2_HEADER + "\n0\tdemo\t0\t0\t0\t64\t256\t64\n"},
            {"legacy v1 row with icon field", LEGACY_HEADER + "\n0\tdemo\t0\t0\t0\t64\t256\t64\t\n"},
            {"non-numeric pool index", HEADER + "\nabc\tdemo\t0\t0\t0\t64\t256\t64\t\t\n"},
            {"pool index too large", HEADER + "\n64\tdemo\t0\t0\t0\t64\t256\t64\t\t\n"},
            {"negative pool index", HEADER + "\n-1\tdemo\t0\t0\t0\t64\t256\t64\t\t\n"},
            {"invalid repository name", HEADER + "\n0\tbad name\t0\t0\t0\t64\t256\t64\t\t\n"},
            {"path-like repository name", HEADER + "\n0\ta/b\t0\t0\t0\t64\t256\t64\t\t\n"},
            {"non-numeric bound", HEADER + "\n0\tdemo\tx\t0\t0\t0\t64\t256\t64\t\t\n"},
            {"zero width", HEADER + "\n0\tdemo\t0\t0\t0\t0\t256\t64\t\t\n"},
            {"negative height", HEADER + "\n0\tdemo\t0\t0\t0\t64\t-1\t64\t\t\n"},
            {"zero length", HEADER + "\n0\tdemo\t0\t0\t0\t64\t256\t0\t\t\n"},
            {"icon with whitespace", HEADER + "\n0\tdemo\t0\t0\t0\t64\t256\t64\tbad icon\t\n"},
            {"icon with control character", HEADER + "\n0\tdemo\t0\t0\t0\t64\t256\t64\tbad\u0001icon\t\n"},
            {"icon too long", HEADER + "\n0\tdemo\t0\t0\t0\t64\t256\t64\t"
                    + "x".repeat(DimensionMetadata.MAX_ICON_LENGTH + 1) + "\t\n"},
            {"material with whitespace", HEADER + "\n0\tdemo\t0\t0\t0\t64\t256\t64\t\tbad material\n"},
            {"material with control character", HEADER + "\n0\tdemo\t0\t0\t0\t64\t256\t64\t\tbad\u0001material\n"},
            {"material too long", HEADER + "\n0\tdemo\t0\t0\t0\t64\t256\t64\t\t"
                    + "x".repeat(DimensionMetadata.MAX_MATERIAL_LENGTH + 1) + "\n"},
        };
        for (int i = 0; i < malformed.length; i++) {
            Path directory = tempDir.resolve("malformed-" + i);
            Files.createDirectories(directory);
            Files.writeString(directory.resolve(STATE_FILE_NAME), malformed[i][1],
                    StandardCharsets.UTF_8);
            IllegalStateException failure = assertThrows(IllegalStateException.class,
                    () -> DimensionMetadata.forStateDirectory(directory),
                    malformed[i][0]);
            assertTrue(failure.getMessage().contains("Invalid dimension metadata state"),
                    malformed[i][0] + ": " + failure.getMessage());
            assertTrue(failure.getMessage().contains("line"),
                    malformed[i][0] + ": " + failure.getMessage());
        }
    }

    @Test
    void stateThatIsNotARegularFileFailsExplicitly() throws IOException {
        // Construct while the state file is absent, then corrupt it into a
        // directory: the next operation must reject it loudly instead of
        // silently resetting the metadata.
        DimensionMetadata metadata = DimensionMetadata.forStateDirectory(tempDir);
        Path stateFile = tempDir.resolve(STATE_FILE_NAME);
        Files.createDirectories(stateFile);
        Files.writeString(stateFile.resolve("keep.txt"), "original state");

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> metadata.assign("demo"));
        assertTrue(failure.getMessage().contains("not a regular file"), failure.getMessage());

        assertEquals("original state", Files.readString(stateFile.resolve("keep.txt")));
        assertTrue(noTemporaryFilesIn(tempDir, ".dimension-metadata-"));
    }

    @Test
    void boundsMustBePositive() {
        DimensionMetadata.Bounds defaults = DimensionMetadata.Bounds.defaultBounds();
        assertEquals(new BlockPos(0, 0, 0), defaults.origin());
        assertEquals(new Vec3i(64, 256, 64), defaults.size());

        assertThrows(IllegalArgumentException.class, () -> new DimensionMetadata.Bounds(
                new BlockPos(0, 0, 0), new Vec3i(0, 256, 64)));
        assertThrows(IllegalArgumentException.class, () -> new DimensionMetadata.Bounds(
                new BlockPos(0, 0, 0), new Vec3i(64, -1, 64)));
        assertThrows(IllegalArgumentException.class, () -> new DimensionMetadata.Bounds(
                new BlockPos(0, 0, 0), new Vec3i(64, 256, 0)));
        assertThrows(IllegalArgumentException.class, () -> new DimensionMetadata.Entry(
                "demo", 64, DimensionMetadata.Bounds.defaultBounds()));
        assertThrows(IllegalArgumentException.class, () -> new DimensionMetadata.Entry(
                "demo", -1, DimensionMetadata.Bounds.defaultBounds()));
    }

    @Test
    void clearRemovesOnlyTheMatchingAssignment() throws IOException {
        DimensionMetadata metadata = metadataIn("clear");
        metadata.assign("demo");
        DimensionMetadata.Entry another = metadata.assign("another");

        // Clearing an unassigned repository is a no-op.
        metadata.clear("ghost");
        assertEquals(2, metadata.entries().size());

        metadata.clear("demo");
        List<DimensionMetadata.Entry> remaining = metadataIn("clear").entries();
        assertEquals(List.of(another), remaining);

        // A reassignment after clearing is valid again and keeps pool entries
        // distinct; no world data moved at any point.
        DimensionMetadata.Entry reassigned = metadata.assign("demo");
        assertNotEquals(another.poolIndex(), reassigned.poolIndex());
        assertTrue(reassigned.poolIndex() >= 0 && reassigned.poolIndex() < DimensionMetadata.POOL_SIZE);
        assertEquals(DimensionMetadata.Bounds.defaultBounds(), reassigned.bounds());
    }

    @Test
    void repositoryNamesAreValidated() throws IOException {
        DimensionMetadata metadata = metadataIn("names");
        for (String invalid : new String[] {null, "", "   ", ".hidden", "a/b", "a\\b", "bad name"}) {
            assertThrows(IllegalArgumentException.class, () -> metadata.assign(invalid));
            assertThrows(IllegalArgumentException.class, () -> metadata.entryIfPresent(invalid));
            assertThrows(IllegalArgumentException.class, () -> metadata.clear(invalid));
            assertThrows(IllegalArgumentException.class,
                    () -> metadata.setIcon(invalid, "minecraft:stone"));
            // Task 44: clearIcon was removed; only setIcon mutates icons.
        }
        assertTrue(metadata.entries().isEmpty());
    }

    @Test
    void legacyV1StateRemainsReadableWithDefaultIcons() throws IOException {
        Path directory = tempDir.resolve("legacy-v1");
        Files.createDirectories(directory);
        Files.writeString(directory.resolve(STATE_FILE_NAME), LEGACY_HEADER + "\n"
                + "3\tdemo\t0\t0\t0\t64\t256\t64\n"
                + "5\tanother\t1\t2\t3\t8\t9\t10\n", StandardCharsets.UTF_8);

        DimensionMetadata metadata = DimensionMetadata.forStateDirectory(directory);
        // v1 entries stay readable unchanged; a missing icon is the default.
        DimensionMetadata.Entry demo = metadata.entryIfPresent("demo").orElseThrow();
        assertEquals(3, demo.poolIndex());
        assertEquals(DimensionMetadata.Bounds.defaultBounds(), demo.bounds());
        assertNull(demo.icon());
        DimensionMetadata.Entry another = metadata.entryIfPresent("another").orElseThrow();
        assertEquals(5, another.poolIndex());
        assertEquals(new Vec3i(8, 9, 10), another.bounds().size());
        assertNull(another.icon());

        // Reassigning is idempotent and keeps the legacy indices.
        assertEquals(demo, metadata.assign("demo"));

        // Setting an icon rewrites the state in v3 form; the untouched
        // repository keeps the default icon, the default material, and its
        // legacy assignment.
        metadata.setIcon("demo", "minecraft:stone");
        Path stateFile = metadata.stateFile().orElseThrow();
        List<String> lines = Files.readAllLines(stateFile, StandardCharsets.UTF_8);
        assertEquals(HEADER, lines.get(0));
        assertEquals(3, lines.size());
        // Entries are persisted in repository-name order: another first,
        // demo second — the rewritten demo row carries the icon and the
        // empty default material field.
        assertEquals("3\tdemo\t0\t0\t0\t64\t256\t64\tminecraft:stone\t", lines.get(2));

        DimensionMetadata reloaded = DimensionMetadata.forStateDirectory(directory);
        assertEquals("minecraft:stone", reloaded.entryIfPresent("demo").orElseThrow().icon());
        DimensionMetadata.Entry reloadedAnother = reloaded.entryIfPresent("another").orElseThrow();
        assertNull(reloadedAnother.icon());
        assertEquals(5, reloadedAnother.poolIndex());
        assertEquals(new Vec3i(8, 9, 10), reloadedAnother.bounds().size());
    }

    @Test
    void iconRoundTripsThroughTheStateFile() throws IOException {
        DimensionMetadata metadata = metadataIn("icon-round-trip");
        metadata.assign("demo");
        metadata.assign("another");

        metadata.setIcon("demo", "minecraft:stone");
        // The persisted v3 row appends the icon field and the unset material
        // field (an empty field, which loads back as the default bedrock).
        Path stateFile = metadata.stateFile().orElseThrow();
        List<String> lines = Files.readAllLines(stateFile, StandardCharsets.UTF_8);
        String demoLine = lines.stream()
                .filter(line -> line.contains("\tdemo\t"))
                .findFirst().orElseThrow();
        assertTrue(demoLine.endsWith("\tminecraft:stone\t"), demoLine);

        DimensionMetadata reloaded = metadataIn("icon-round-trip");
        assertEquals("minecraft:stone", reloaded.entryIfPresent("demo").orElseThrow().icon());
        assertNull(reloaded.entryIfPresent("another").orElseThrow().icon());

        // Task 44: the reset/clear operation was removed entirely.  Setting a
        // new icon replaces the previous one in place, and a repository whose
        // icon is replaced keeps its pool assignment.
        metadata.setIcon("demo", "minecraft:dirt");
        DimensionMetadata afterReplace = metadataIn("icon-round-trip");
        assertEquals("minecraft:dirt",
                afterReplace.entryIfPresent("demo").orElseThrow().icon());
        assertEquals(DimensionMetadata.hashPoolIndex("demo"),
                afterReplace.entryIfPresent("demo").orElseThrow().poolIndex());
    }

    @Test
    void setIconAssignsDeterministicallyWhenTheRepositoryIsUnassigned() throws IOException {
        DimensionMetadata metadata = metadataIn("icon-assign");
        DimensionMetadata.Entry entry = metadata.setIcon("demo", "minecraft:dirt");
        assertEquals(DimensionMetadata.hashPoolIndex("demo"), entry.poolIndex());
        assertEquals(DimensionMetadata.Bounds.defaultBounds(), entry.bounds());
        assertEquals("minecraft:dirt", entry.icon());

        // A plain assignment afterwards returns the same entry, icon included.
        DimensionMetadata.Entry assigned = metadataIn("icon-assign").assign("demo");
        assertEquals(entry, assigned);
    }

    @Test
    void setIconRejectsInvalidValuesWithoutChangingState() throws IOException {
        DimensionMetadata metadata = metadataIn("icon-invalid");
        metadata.setIcon("demo", "minecraft:stone");
        byte[] before = Files.readAllBytes(metadata.stateFile().orElseThrow());

        assertThrows(NullPointerException.class, () -> metadata.setIcon("demo", null));
        for (String invalid : new String[] {
                "", " ", "has space", "tab\tseparated", "newline\n", "bell\u0007",
                "x".repeat(DimensionMetadata.MAX_ICON_LENGTH + 1)}) {
            assertThrows(IllegalArgumentException.class,
                    () -> metadata.setIcon("demo", invalid), "icon: '" + invalid + "'");
        }
        // The saved setting and the durable file are untouched.
        assertEquals("minecraft:stone", metadata.entryIfPresent("demo").orElseThrow().icon());
        assertArrayEquals(before, Files.readAllBytes(metadata.stateFile().orElseThrow()));
    }

    @Test
    void setIconFailsExplicitlyWhenThePoolIsFull() throws IOException {
        DimensionMetadata metadata = metadataIn("icon-pool-full");
        for (int i = 0; i < DimensionMetadata.POOL_SIZE; i++) {
            metadata.assign(String.format("repo-%02d", i));
        }
        // Setting an icon for an unassigned repository consumes a pool slot,
        // so it must fail explicitly like any other assignment.
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> metadata.setIcon("repo-64", "minecraft:stone"));
        assertTrue(failure.getMessage().contains("pool is full"), failure.getMessage());

        DimensionMetadata reloaded = metadataIn("icon-pool-full");
        assertEquals(64, reloaded.entries().size());
        assertFalse(reloaded.isAssigned("repo-64"));
    }

    // --- task 35: foundation material and variable bounds -------------------

    @Test
    void foundationMaterialRoundTripsThroughTheStateFile() throws IOException {
        DimensionMetadata metadata = metadataIn("material-round-trip");
        // Task 35: setting the material for an unassigned repository assigns
        // it deterministically, like the icon setter.
        DimensionMetadata.Entry entry = metadata.setFoundationMaterial(
                "demo", "minecraft:polished_andesite");
        assertEquals(DimensionMetadata.hashPoolIndex("demo"), entry.poolIndex());
        assertEquals("minecraft:polished_andesite", entry.material());
        assertNull(entry.icon());
        assertEquals(DimensionMetadata.Bounds.defaultBounds(), entry.bounds());

        // The persisted v3 row appends the material field.
        List<String> lines = Files.readAllLines(metadata.stateFile().orElseThrow(),
                StandardCharsets.UTF_8);
        assertEquals(HEADER, lines.get(0));
        assertTrue(lines.get(1).endsWith("\tminecraft:polished_andesite"), lines.get(1));

        // A fresh store below the same save — a server restart — restores
        // the material.
        DimensionMetadata reloaded = metadataIn("material-round-trip");
        assertEquals("minecraft:polished_andesite",
                reloaded.entryIfPresent("demo").orElseThrow().material());

        // Setting a new material replaces the previous one in place and
        // keeps the pool assignment.
        metadata.setFoundationMaterial("demo", "minecraft:dirt");
        DimensionMetadata afterReplace = metadataIn("material-round-trip");
        DimensionMetadata.Entry replaced = afterReplace.entryIfPresent("demo").orElseThrow();
        assertEquals("minecraft:dirt", replaced.material());
        assertEquals(DimensionMetadata.hashPoolIndex("demo"), replaced.poolIndex());
    }

    @Test
    void theNoPlatformSentinelRoundTripsThroughTheStateFile() throws IOException {
        DimensionMetadata metadata = metadataIn("no-platform-round-trip");
        // Task 35 design change (2027-01-01): the reserved sentinel passes
        // validation like any other identifier — the registry is never
        // consulted here — and persists in the v3 material field.
        DimensionMetadata.Entry entry = metadata.setFoundationMaterial(
                "demo", DimensionMetadata.NO_PLATFORM_MATERIAL);
        assertEquals(DimensionMetadata.NO_PLATFORM_MATERIAL, entry.material());
        assertTrue(DimensionMetadata.isNoPlatform(entry.material()));

        List<String> lines = Files.readAllLines(metadata.stateFile().orElseThrow(),
                StandardCharsets.UTF_8);
        assertEquals(HEADER, lines.get(0));
        assertTrue(lines.get(1).endsWith("\t" + DimensionMetadata.NO_PLATFORM_MATERIAL),
                lines.get(1));

        // A fresh store below the same save — a server restart — restores
        // the sentinel.
        DimensionMetadata reloaded = metadataIn("no-platform-round-trip");
        assertEquals(DimensionMetadata.NO_PLATFORM_MATERIAL,
                reloaded.entryIfPresent("demo").orElseThrow().material());

        // Switching back to a real material replaces the sentinel in place
        // and keeps the pool assignment.
        metadata.setFoundationMaterial("demo", "minecraft:stone");
        DimensionMetadata afterReplace = metadataIn("no-platform-round-trip");
        DimensionMetadata.Entry replaced = afterReplace.entryIfPresent("demo").orElseThrow();
        assertEquals("minecraft:stone", replaced.material());
        assertFalse(DimensionMetadata.isNoPlatform(replaced.material()));
        assertEquals(DimensionMetadata.hashPoolIndex("demo"), replaced.poolIndex());
    }

    @Test
    void setFoundationMaterialRejectsInvalidValuesWithoutChangingState() throws IOException {
        DimensionMetadata metadata = metadataIn("material-invalid");
        metadata.setFoundationMaterial("demo", "minecraft:stone");
        byte[] before = Files.readAllBytes(metadata.stateFile().orElseThrow());

        assertThrows(NullPointerException.class,
                () -> metadata.setFoundationMaterial("demo", null));
        for (String invalid : new String[] {
                "", " ", "has space", "tab\tseparated", "newline\n", "bell\u0007",
                "x".repeat(DimensionMetadata.MAX_MATERIAL_LENGTH + 1)}) {
            assertThrows(IllegalArgumentException.class,
                    () -> metadata.setFoundationMaterial("demo", invalid),
                    "material: '" + invalid + "'");
        }
        // The saved setting and the durable file are untouched.
        assertEquals("minecraft:stone",
                metadata.entryIfPresent("demo").orElseThrow().material());
        assertArrayEquals(before, Files.readAllBytes(metadata.stateFile().orElseThrow()));
    }

    @Test
    void setBoundsValidatesConfigurationBeforeChangingState() throws IOException {
        DimensionMetadata metadata = metadataIn("bounds-setter");
        metadata.assign("demo");
        byte[] before = Files.readAllBytes(metadata.stateFile().orElseThrow());

        assertThrows(NullPointerException.class, () -> metadata.setBounds("demo", null));
        // The origin stays within the workspace dimension's Y range.
        assertThrows(IllegalArgumentException.class, () -> metadata.setBounds("demo",
                new DimensionMetadata.Bounds(new BlockPos(0, -1, 0),
                        new Vec3i(64, 256, 64))));
        // The bounds must fit within the dimension Y range.
        assertThrows(IllegalArgumentException.class, () -> metadata.setBounds("demo",
                new DimensionMetadata.Bounds(new BlockPos(0, 1, 0),
                        new Vec3i(64, 256, 64))));
        // The horizontal footprint stays within the maximum footprint.
        assertThrows(IllegalArgumentException.class, () -> metadata.setBounds("demo",
                new DimensionMetadata.Bounds(new BlockPos(0, 0, 0),
                        new Vec3i(BuildSnapshot.MAX_FOOTPRINT + 1, 256, 64))));
        // The block volume stays within the maximum volume.
        assertThrows(IllegalArgumentException.class, () -> metadata.setBounds("demo",
                new DimensionMetadata.Bounds(new BlockPos(0, 0, 0),
                        new Vec3i(BuildSnapshot.MAX_FOOTPRINT, 257,
                                BuildSnapshot.MAX_FOOTPRINT))));
        // The saved bounds and the durable file are untouched.
        assertEquals(DimensionMetadata.Bounds.defaultBounds(),
                metadata.entryIfPresent("demo").orElseThrow().bounds());
        assertArrayEquals(before, Files.readAllBytes(metadata.stateFile().orElseThrow()));
    }

    @Test
    void setBoundsRoundTripsAndAssignsDeterministically() throws IOException {
        DimensionMetadata metadata = metadataIn("bounds-round-trip");
        // Task 35: setting bounds for an unassigned repository assigns it
        // deterministically, like the icon setter.
        DimensionMetadata.Bounds configured = new DimensionMetadata.Bounds(
                new BlockPos(16, 4, -32), new Vec3i(96, 128, 80));
        DimensionMetadata.Entry entry = metadata.setBounds("demo", configured);
        assertEquals(DimensionMetadata.hashPoolIndex("demo"), entry.poolIndex());
        assertEquals(configured, entry.bounds());

        DimensionMetadata reloaded = metadataIn("bounds-round-trip");
        assertEquals(configured, reloaded.entryIfPresent("demo").orElseThrow().bounds());

        // Changing the bounds keeps the pool assignment and every other field.
        metadata.setBounds("demo", DimensionMetadata.Bounds.defaultBounds());
        DimensionMetadata afterReset = metadataIn("bounds-round-trip");
        DimensionMetadata.Entry reset = afterReset.entryIfPresent("demo").orElseThrow();
        assertEquals(DimensionMetadata.Bounds.defaultBounds(), reset.bounds());
        assertEquals(DimensionMetadata.hashPoolIndex("demo"), reset.poolIndex());
    }

    @Test
    void failedIconPersistPropagatesAndLeavesNoInMemoryEntry() throws IOException {
        // A state file whose parent path is a regular file cannot be created;
        // the icon write must fail loudly without leaving in-memory state.
        Path blocker = tempDir.resolve("icon-blocker");
        Files.writeString(blocker, "not a directory");
        DimensionMetadata metadata = new DimensionMetadata(blocker.resolve(STATE_FILE_NAME));

        UncheckedIOException failure = assertThrows(UncheckedIOException.class,
                () -> metadata.setIcon("demo", "minecraft:stone"));
        assertTrue(failure.getCause() instanceof IOException, String.valueOf(failure.getCause()));
        assertTrue(metadata.entries().isEmpty());
        assertTrue(noTemporaryFilesIn(tempDir, ".dimension-metadata-"));
    }

    @Test
    void existingLayoutStateStaysReadableAndUntouched() throws IOException {
        // Stand in for <save>/data/git4mc with the legacy layout below its
        // conventional repositories/.git4mc location.
        Path dataDirectory = tempDir.resolve("data");
        Path repositoryRoot = dataDirectory.resolve("repositories");
        Files.createDirectories(repositoryRoot);
        WorkspaceLayout layout = WorkspaceLayout.forRepositoryRoot(repositoryRoot);
        layout.regionFor("demo");
        layout.regionFor("another");
        Path layoutFile = layout.stateFile().orElseThrow();
        byte[] layoutBefore = Files.readAllBytes(layoutFile);

        DimensionMetadata metadata = DimensionMetadata.forStateDirectory(dataDirectory);
        DimensionMetadata.Entry demo = metadata.assign("demo");
        DimensionMetadata.Entry another = metadata.assign("another");

        // The legacy layout is never rewritten or deleted by the new model.
        assertArrayEquals(layoutBefore, Files.readAllBytes(layoutFile));
        assertEquals(2, layout.regions().size());
        assertTrue(layout.isAssigned("demo"));
        assertTrue(layout.isAssigned("another"));

        // The new metadata is a separate, authoritative file below the state
        // directory with its own deterministic assignments.
        assertEquals(dataDirectory.resolve(STATE_FILE_NAME), metadata.stateFile().orElseThrow());
        assertEquals(2, metadata.entries().size());
        assertNotEquals(demo.poolIndex(), another.poolIndex());
        assertEquals(DimensionMetadata.dimensionId(demo.poolIndex()), demo.dimensionId());
        assertEquals(DimensionMetadata.Bounds.defaultBounds(), demo.bounds());
        assertEquals(DimensionMetadata.Bounds.defaultBounds(), another.bounds());
    }

    @Test
    void writesAreAtomicAndLeaveNoTemporaryFiles() throws IOException {
        DimensionMetadata metadata = metadataIn("atomic");
        metadata.assign("demo");
        metadata.assign("another");

        assertTrue(noTemporaryFilesIn(tempDir.resolve("atomic"), ".dimension-metadata-"));
        Path stateFile = metadata.stateFile().orElseThrow();
        assertTrue(Files.isRegularFile(stateFile));
    }

    @Test
    void failedPersistPropagatesAndRollsBackTheInMemoryAssignment() throws IOException {
        // A state file whose parent path is a regular file cannot be created;
        // the write must fail loudly and leave no in-memory assignment behind.
        Path blocker = tempDir.resolve("blocker");
        Files.writeString(blocker, "not a directory");
        DimensionMetadata metadata = new DimensionMetadata(blocker.resolve(STATE_FILE_NAME));

        UncheckedIOException failure = assertThrows(UncheckedIOException.class,
                () -> metadata.assign("demo"));
        assertTrue(failure.getCause() instanceof IOException, String.valueOf(failure.getCause()));

        assertTrue(metadata.entries().isEmpty());
        assertEquals("not a directory", Files.readString(blocker));
        assertTrue(noTemporaryFilesIn(tempDir, ".dimension-metadata-"));
        // The store stays usable for a query without an assignment.
        assertDoesNotThrow(() -> metadata.entryIfPresent("demo"));
        assertTrue(metadata.entryIfPresent("demo").isEmpty());
    }

    private static boolean noTemporaryFilesIn(Path directory, String prefix) throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            return files.noneMatch(path -> path.getFileName().toString().startsWith(prefix));
        }
    }
}
