package com.sassobullo.git4mc.workspace;

import com.google.gson.JsonArray;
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
 * generator shape, and the shared dimension type declares the overworld
 * default clock with the legacy {@code min_y}/{@code height} bounds.  Plain
 * file scanning only; no world, level, or registry is involved.
 *
 * <p>Task 40 divergence: the pool generator additionally disables biome-feature
 * decoration ({@code "features": false}).  MC 26.3's data-driven {@code the_void}
 * biome carries the {@code void_start_platform} feature, and the flat generator
 * copies biome features when decoration is enabled, which would seed a stone
 * platform into the origin chunk of every pool region and break the empty-region
 * initialization contract.  The legacy {@code workspace.json} keeps its
 * documented 0.2.0 generator unchanged.</p>
 *
 * <p>Task 51 divergence: every dimension generates the {@code git4mc:workspace}
 * biome instead of {@code minecraft:the_void}.  MC 26.3's client rain renderer
 * skips columns whose biome precipitation is NONE and the_void disables
 * precipitation, so rain never rendered in repository dimensions.  The git4mc
 * biome mirrors the_void exactly — same sky color, water color, carvers, empty
 * natural-mob-spawn overlay, and the same feature list including
 * {@code void_start_platform} — with {@code has_precipitation: true}.  The
 * mirrored feature is why the pool's {@code features: false} divergence above
 * still applies.  Biomes bake at generation time: regions generated before
 * this change keep the_void and stay dry; only newly generated chunks and
 * dimensions receive rain.</p>
 */
class DimensionPoolResourcesTest {
    private static final Path RESOURCE_ROOT = Path.of("src/main/resources/data/git4mc");
    private static final Path DIMENSION_DIR = RESOURCE_ROOT.resolve("dimension");
    private static final Path DIMENSION_TYPE_FILE = RESOURCE_ROOT.resolve("dimension_type/workspace.json");
    private static final String DIMENSION_TYPE_ID = "git4mc:workspace";
    private static final String LEGACY_DIMENSION_FILE = "workspace.json";
    private static final Path BIOME_FILE = RESOURCE_ROOT.resolve("worldgen/biome/workspace.json");
    private static final String BIOME_ID = "git4mc:workspace";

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
        JsonObject legacyGenerator = requireMember(legacy, "generator", LEGACY_DIMENSION_FILE)
                .getAsJsonObject();
        // Task 40: the pool keeps the prototype-approved flat-void generator
        // shape but disables biome-feature decoration; MC 26.3's the_void biome
        // places void_start_platform through that path, which would seed a stone
        // platform into the origin chunk of every pool region.  Deriving the
        // expected generator from the legacy file keeps the 64 pool files in
        // sync with the legacy shape while pinning the documented divergence.
        JsonObject expectedPoolGenerator = legacyGenerator.deepCopy();
        expectedPoolGenerator.getAsJsonObject("settings").addProperty("features", false);

        for (int poolIndex = 0; poolIndex < DimensionMetadata.POOL_SIZE; poolIndex++) {
            String fileName = DimensionMetadata.dimensionId(poolIndex).getPath() + ".json";
            Path file = DIMENSION_DIR.resolve(fileName);
            JsonObject json = parseObject(file);
            assertEquals(DIMENSION_TYPE_ID, requireMember(json, "type", fileName).getAsString(),
                    fileName + " must reference the shared " + DIMENSION_TYPE_ID + " dimension type");
            JsonElement generator = requireMember(json, "generator", fileName);
            assertEquals(expectedPoolGenerator, generator,
                    fileName + " must reuse the legacy flat-void generator with biome-feature"
                            + " decoration disabled (task 40)");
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

    @Test
    void everyDimensionFileGeneratesThePrecipitatingWorkspaceBiome() throws IOException {
        List<String> files = new ArrayList<>();
        files.add(LEGACY_DIMENSION_FILE);
        for (int poolIndex = 0; poolIndex < DimensionMetadata.POOL_SIZE; poolIndex++) {
            files.add(DimensionMetadata.dimensionId(poolIndex).getPath() + ".json");
        }
        for (String fileName : files) {
            JsonObject json = parseObject(DIMENSION_DIR.resolve(fileName));
            JsonObject generator = requireMember(json, "generator", fileName).getAsJsonObject();
            JsonObject settings = requireMember(generator, "settings", fileName).getAsJsonObject();
            // Task 51: the client rain renderer skips columns whose biome
            // precipitation is NONE; the legacy minecraft:the_void disables
            // precipitation, which is why rain never rendered in repository
            // dimensions.  Every dimension must generate the git4mc biome
            // that mirrors the_void with precipitation enabled.
            assertEquals(BIOME_ID, requireMember(settings, "biome", fileName).getAsString(),
                    fileName + " must generate the " + BIOME_ID + " biome (task 51)");
        }
    }

    @Test
    void workspaceBiomeMirrorsTheVoidWithPrecipitationEnabled() throws IOException {
        assertTrue(Files.isRegularFile(BIOME_FILE),
                "The git4mc:workspace biome resource was removed");
        JsonObject json = parseObject(BIOME_FILE);
        assertTrue(requireMember(json, "has_precipitation", "biome/workspace.json").getAsBoolean(),
                "The workspace biome must enable precipitation so repository dimensions rain");
        assertEquals(0.5, requireMember(json, "temperature", "biome/workspace.json").getAsDouble(), 0.0001);
        assertEquals(0.5, requireMember(json, "downfall", "biome/workspace.json").getAsDouble(), 0.0001);

        // Visual parity with minecraft:the_void.
        JsonObject attributes = requireMember(json, "attributes", "biome/workspace.json").getAsJsonObject();
        assertEquals("#7ba4ff",
                requireMember(attributes, "minecraft:visual/sky_color", "biome/workspace.json").getAsString());
        JsonObject effects = requireMember(json, "effects", "biome/workspace.json").getAsJsonObject();
        assertEquals("#3f76e4", requireMember(effects, "water_color", "biome/workspace.json").getAsString());

        // No gameplay change: the natural-mob-spawn overlay stays empty and
        // carvers stay disabled.
        assertTrue(requireMember(json, "carvers", "biome/workspace.json").getAsJsonArray().isEmpty());
        JsonObject spawns = requireMember(attributes, "minecraft:gameplay/natural_mob_spawns",
                "biome/workspace.json").getAsJsonObject();
        assertEquals("overlay", requireMember(spawns, "modifier", "biome/workspace.json").getAsString());
        JsonObject argument = requireMember(spawns, "argument", "biome/workspace.json").getAsJsonObject();
        JsonObject byCategory = requireMember(argument, "spawns_by_category", "biome/workspace.json")
                .getAsJsonObject();
        for (String category : List.of("ambient", "axolotls", "creature", "misc", "monster",
                "underground_water_creature", "water_ambient", "water_creature")) {
            assertTrue(requireMember(byCategory, category, "biome/workspace.json").getAsJsonArray().isEmpty(),
                    "The spawn category " + category + " must stay empty");
        }

        // Feature parity: the_void's decoration list (void_start_platform in
        // the final slot) is mirrored, which is why pool dimensions keep
        // task 40's features:false divergence.
        JsonArray features = requireMember(json, "features", "biome/workspace.json").getAsJsonArray();
        assertEquals(11, features.size());
        for (int slot = 0; slot < features.size(); slot++) {
            JsonArray entries = features.get(slot).getAsJsonArray();
            if (slot == 10) {
                assertEquals(1, entries.size());
                assertEquals("minecraft:void_start_platform", entries.get(0).getAsString());
            } else {
                assertTrue(entries.isEmpty(), "Feature slot " + slot + " must stay empty");
            }
        }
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