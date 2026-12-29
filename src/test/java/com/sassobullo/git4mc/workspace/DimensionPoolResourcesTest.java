package com.sassobullo.git4mc.workspace;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task 26: the bundled dimension-pool resources must stay consistent with the
 * {@link DimensionMetadata} ID model.  Every pool index 0..63 has exactly one
 * dimension JSON below {@code src/main/resources/data/git4mc/dimension/}
 * named after {@code DimensionMetadata.dimensionId(index)}, the set contains
 * no unexpected or mis-padded files, each pool file references the shared
 * {@code git4mc:workspace} dimension type and reuses the legacy flat-void
 * generator, and the shared dimension type declares the overworld default
 * clock with the legacy {@code min_y}/{@code height} bounds.  Plain file
 * scanning only; no world, level, or registry is involved.
 */
class DimensionPoolResourcesTest {
    private static final Path RESOURCE_ROOT = Path.of("src/main/resources/data/git4mc");
    private static final Path DIMENSION_DIR = RESOURCE_ROOT.resolve("dimension");
    private static final Path DIMENSION_TYPE_FILE = RESOURCE_ROOT.resolve("dimension_type/workspace.json");
    private static final String DIMENSION_TYPE_ID = "git4mc:workspace";
    private static final String LEGACY_DIMENSION_FILE = "workspace.json";

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void everyMetadataPoolIdHasExactlyOneDimensionFile() throws IOException {
        for (int poolIndex = 0; poolIndex < DimensionMetadata.POOL_SIZE; poolIndex++) {
            String fileName = DimensionMetadata.dimensionId(poolIndex).getPath() + ".json";
            Path file = DIMENSION_DIR.resolve(fileName);
            assertTrue(Files.isRegularFile(file),
                    "Missing pool dimension resource " + file + " for "
                            + DimensionMetadata.dimensionId(poolIndex));
        }
    }

    @Test
    void dimensionDirectoryContainsOnlyThePoolAndLegacyFiles() throws IOException {
        List<String> expected = new ArrayList<>();
        expected.add(LEGACY_DIMENSION_FILE);
        for (int poolIndex = 0; poolIndex < DimensionMetadata.POOL_SIZE; poolIndex++) {
            expected.add(DimensionMetadata.dimensionId(poolIndex).getPath() + ".json");
        }

        List<String> actual;
        try (Stream<Path> entries = Files.list(DIMENSION_DIR)) {
            actual = entries.sorted().map(path -> path.getFileName().toString()).toList();
        }
        // Exact set equality rejects missing IDs, duplicates, mis-padded names
        // such as workspace_1.json, out-of-range indices, and stray files.
        List<String> sortedExpected = expected.stream().sorted().toList();
        assertEquals(sortedExpected, actual,
                "Bundled dimension resources must be exactly the legacy workspace.json plus "
                        + DimensionMetadata.POOL_SIZE + " zero-padded pool dimensions");
    }

    @Test
    void everyPoolFileReferencesTheSharedTypeAndGenerator() throws IOException {
        JsonObject legacy = parseObject(DIMENSION_DIR.resolve(LEGACY_DIMENSION_FILE));
        JsonElement legacyGenerator = requireMember(legacy, "generator", LEGACY_DIMENSION_FILE);

        for (int poolIndex = 0; poolIndex < DimensionMetadata.POOL_SIZE; poolIndex++) {
            String fileName = DimensionMetadata.dimensionId(poolIndex).getPath() + ".json";
            Path file = DIMENSION_DIR.resolve(fileName);
            JsonObject json = parseObject(file);
            assertEquals(DIMENSION_TYPE_ID, requireMember(json, "type", fileName).getAsString(),
                    fileName + " must reference the shared " + DIMENSION_TYPE_ID + " dimension type");
            // The pool reuses the prototype-approved flat-void generator shape;
            // structural equality keeps the 64 files in sync with the legacy one.
            assertEquals(legacyGenerator, requireMember(json, "generator", fileName),
                    fileName + " must reuse the legacy flat-void generator");
        }
    }

    @Test
    void legacyWorkspaceDimensionIsStillPresent() throws IOException {
        Path legacy = DIMENSION_DIR.resolve(LEGACY_DIMENSION_FILE);
        assertTrue(Files.isRegularFile(legacy), "The legacy git4mc:workspace dimension resource was removed");
        JsonObject json = parseObject(legacy);
        assertEquals(DIMENSION_TYPE_ID, requireMember(json, "type", LEGACY_DIMENSION_FILE).getAsString());
    }

    @Test
    void sharedDimensionTypeDeclaresOverworldClockAndLegacyBounds() throws IOException {
        assertTrue(Files.isRegularFile(DIMENSION_TYPE_FILE),
                "The shared git4mc:workspace dimension type resource was removed");
        JsonObject json = parseObject(DIMENSION_TYPE_FILE);
        // Task 25: without an explicit default_clock the dimension has no
        // clock at all; the pool shares the cheap overworld clock.
        assertEquals("minecraft:overworld",
                requireMember(json, "default_clock", "dimension_type/workspace.json").getAsString());
        // The workspace regions depend on the legacy 0..255 vertical bounds.
        assertEquals(0, requireMember(json, "min_y", "dimension_type/workspace.json").getAsInt());
        assertEquals(256, requireMember(json, "height", "dimension_type/workspace.json").getAsInt());
        assertEquals(256, requireMember(json, "logical_height", "dimension_type/workspace.json").getAsInt());
    }

    private static JsonObject parseObject(Path file) throws IOException {
        JsonElement root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
        assertTrue(root.isJsonObject(), file + " must contain a JSON object");
        return root.getAsJsonObject();
    }

    private static JsonElement requireMember(JsonObject json, String member, String fileName) {
        JsonElement value = json.get(member);
        assertTrue(value != null && !value.isJsonNull(), fileName + " is missing the '" + member + "' member");
        return value;
    }
}