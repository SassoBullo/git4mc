package com.sassobullo.git4mc;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import com.sassobullo.git4mc.gui.Git4McAnvilMenu;
import com.sassobullo.git4mc.workspace.DimensionMetadata;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.Vec3i;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityEquipment;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

/**
 * Task 35 (GitHub issue #7): the {@code foundation} command subtree — the
 * per-repository base configuration (foundation material, platform Y level,
 * and base size) behind the {@code /git4mc} and {@code /g4m} roots.
 *
 * <p>The explicit forms parse at the command boundary (the material argument
 * is a {@code BlockStateArgument}, like the block command, because the
 * unquoted string type rejects ':'), normalize the block against the registry,
 * and persist only the normalized registry ID.  The bare setter forms open
 * the anvil prompts the GUI uses; non-player sources are pointed at the
 * explicit forms.  Every ceiling is validated by the metadata store and
 * reported through the shared failure path — the UX never duplicates them.
 * These tests cover the round trip against a real service below a
 * {@code @TempDir} save path, the v3 persistence and restart restore, the
 * store validation errors, the anvil flows, the operator-level gate, the
 * alias parity, and the main help line.
 *
 * <p>Task 35 design change (2027-01-01): the reserved {@code none} material
 * token (the explicit {@code foundation material none} form and the anvil
 * answer) selects the {@link DimensionMetadata#NO_PLATFORM_MATERIAL}
 * sentinel, and the player {@code init} branch opens the creation prompts —
 * name, foundation material, base dimensions — before the repository and its
 * workspace are created, so the first foundation lay already uses the
 * configured material (or lays nothing).  These tests pin the sentinel
 * round trip, the creation-flow prompting and its cancel semantics, the
 * plain re-initialization of an assigned repository, the untouched console
 * behavior, and the shared creation helpers.</p>
 */
class Git4McFoundationCommandTest {
    private static final UUID PLAYER_UUID =
            UUID.fromString("24b1c9d0-0000-4000-8000-000000000035");
    private static final String STATE_FILE = "git4mc/dimension-metadata.tsv";

    @TempDir
    Path tempDir;

    private MinecraftServer server;
    private Git4McService service;
    private CommandBuildContext buildContext;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        bindFoundationGuiItemComponents();
    }

    /**
     * Binds empty data-component prototypes for the items the driven menus
     * render — the anvil placeholder paper (the {@code Git4McAnvilMenu}
     * pattern), mirroring {@code Git4McGuiRepositoryIconTest}.
     */
    private static void bindFoundationGuiItemComponents() {
        Set<Item> menuItems = Set.of(Items.PAPER);
        BuiltInRegistries.ITEM.listElements()
                .filter(reference -> menuItems.contains(reference.value()))
                .forEach(reference -> reference.bindComponents(DataComponentMap.EMPTY));
    }

    @BeforeEach
    void setUp() {
        server = mock(MinecraftServer.class);
        // Task 35 design change (2027-01-01): the creation flow initializes
        // the workspace through the manager, so the harness must look like
        // the server thread to the world-side guards.
        when(server.isSameThread()).thenReturn(true);
        when(server.getWorldPath(LevelResource.DATA)).thenReturn(tempDir);
        service = Git4McCommands.service(server);
        service.repositories().createRepository("demo");
        service.repositories().createRepository("other");
        // The flows parse block identifiers against the real built-in
        // registries, exactly like Commands.createValidationContext provides
        // for a running server.
        buildContext = Commands.createValidationContext(
                RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
    }

    @AfterEach
    void tearDown() {
        Git4McTextInput.clear();
        Git4McAnvilPrompt.clear();
        PlayerSelectionSync.selection().clear(PLAYER_UUID);
        Git4McCommands.close(server);
    }

    @Test
    void foundationCommandsRoundTripThroughTheRealService() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack console = consoleSource();

        // The show form reports the defaults of a freshly created repository.
        assertEquals(1, dispatcher.execute("git4mc foundation show demo", console));
        List<String> shown = sentText(console);
        assertTrue(shown.stream().anyMatch(line ->
                line.contains("Base configuration of 'demo':")), shown::toString);
        assertTrue(shown.stream().anyMatch(line ->
                line.equals("Foundation material: minecraft:bedrock (default)")));
        assertTrue(shown.stream().anyMatch(line -> line.equals("Foundation Y level: 0")));
        assertTrue(shown.stream().anyMatch(line -> line.equals("Base size: 64 x 256 x 64")));
        assertTrue(shown.stream().anyMatch(line ->
                line.contains("A material change takes effect on the next reset")),
                "show must communicate the reset semantics");

        // The explicit material form persists the registry-validated block
        // and never touches another repository.
        assertEquals(1, dispatcher.execute("git4mc foundation material minecraft:stone demo", console));
        assertTrue(sentText(console).stream().anyMatch(line ->
                line.contains("Set the foundation material of 'demo' to minecraft:stone.")));
        assertEquals(Optional.of("minecraft:stone"), service.foundationMaterial("demo"));
        assertEquals(Optional.empty(), service.foundationMaterial("other"),
                "the configuration persists per repository");

        // Block-state properties are dropped at the command boundary, exactly
        // like the display-icon and ignore boundaries.
        assertEquals(1, dispatcher.execute(
                "git4mc foundation material minecraft:oak_stairs[facing=north] demo", console));
        assertEquals(Optional.of("minecraft:oak_stairs"), service.foundationMaterial("demo"));

        // An unknown block is refused at the parse boundary, not persisted.
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute(
                "git4mc foundation material not_a_block demo", console));
        assertEquals(Optional.of("minecraft:oak_stairs"), service.foundationMaterial("demo"));

        // The size form sets the bounds size, keeping the origin; the level
        // form then moves the origin Y within the dimension range.
        assertEquals(1, dispatcher.execute("git4mc foundation size 32 128 32 demo", console));
        assertTrue(sentText(console).stream().anyMatch(line ->
                line.contains("Set the base size of 'demo' to 32 x 128 x 32")));
        assertEquals(new DimensionMetadata.Bounds(
                new BlockPos(0, 0, 0), new Vec3i(32, 128, 32)),
                service.workspaceBounds("demo").orElseThrow());

        assertEquals(1, dispatcher.execute("git4mc foundation level 64 demo", console));
        assertTrue(sentText(console).stream().anyMatch(line ->
                line.contains("Set the foundation Y level of 'demo' to 64")));
        assertEquals(new DimensionMetadata.Bounds(
                new BlockPos(0, 64, 0), new Vec3i(32, 128, 32)),
                service.workspaceBounds("demo").orElseThrow());
    }

    @Test
    void foundationValidationErrorsComeFromTheStoreAndLeaveTheConfigurationUntouched()
            throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack console = consoleSource();

        // A valid starting point: size 32 128 32 at origin Y 0.
        assertEquals(1, dispatcher.execute("git4mc foundation size 32 128 32 demo", console));

        // The dimension Y range ceiling: 200 + 128 exceeds 0..255.
        assertEquals(0, dispatcher.execute("git4mc foundation level 200 demo", console));
        assertTrue(failureText(console).stream().anyMatch(line ->
                line.contains("Bounds must fit within the workspace dimension Y range 0..255")));

        // The dimension floor: the origin Y must not go below 0.
        assertEquals(0, dispatcher.execute("git4mc foundation level -5 demo", console));
        assertTrue(failureText(console).stream().anyMatch(line ->
                line.contains("Bounds origin Y must not be below 0")));

        // The footprint ceiling: 257 exceeds the maximum footprint of 256.
        assertEquals(0, dispatcher.execute("git4mc foundation size 257 128 32 demo", console));
        assertTrue(failureText(console).stream().anyMatch(line ->
                line.contains("exceeds the maximum footprint of 256")));

        // The size components must be positive.
        assertEquals(0, dispatcher.execute("git4mc foundation size 0 128 32 demo", console));
        assertTrue(failureText(console).stream().anyMatch(line ->
                line.contains("positive")));

        // None of the refused answers changed the persisted configuration.
        assertEquals(new DimensionMetadata.Bounds(
                new BlockPos(0, 0, 0), new Vec3i(32, 128, 32)),
                service.workspaceBounds("demo").orElseThrow());
    }

    @Test
    void foundationConfigurationPersistsInV3StateAndRestoresAfterRestart()
            throws CommandSyntaxException, IOException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack console = consoleSource();

        assertEquals(1, dispatcher.execute("git4mc foundation material minecraft:stone demo", console));
        assertEquals(1, dispatcher.execute("git4mc foundation size 32 128 32 demo", console));

        // The v3 state row carries the configured bounds and the normalized
        // material (the icon field stays empty for a repository without one).
        List<String> lines = Files.readAllLines(tempDir.resolve(STATE_FILE), StandardCharsets.UTF_8);
        assertEquals("# git4mc dimension metadata v3", lines.get(0));
        String demoRow = lines.stream().filter(line -> line.contains("\tdemo\t"))
                .findFirst().orElseThrow();
        assertEquals(DimensionMetadata.hashPoolIndex("demo") + "\tdemo\t0\t0\t0\t32\t128\t32"
                + "\t\tminecraft:stone", demoRow);

        // A fresh service below the same save — a server restart — restores
        // the configuration.
        Git4McCommands.close(server);
        service = Git4McCommands.service(server);
        assertEquals(Optional.of("minecraft:stone"), service.foundationMaterial("demo"));
        assertEquals(new DimensionMetadata.Bounds(
                new BlockPos(0, 0, 0), new Vec3i(32, 128, 32)),
                service.workspaceBounds("demo").orElseThrow());
    }

    @Test
    void foundationBareFormsOpenAnvilPromptsForPlayers() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        PlayerSelectionSync.selection().select(PLAYER_UUID, "demo");
        ServerPlayer player = mockPlayer();
        CommandSourceStack playerSource = playerSource(player, server);

        // The bare show form reports the player's resolved repository
        // (task 29 routing) without opening any menu.
        assertEquals(1, dispatcher.execute("git4mc foundation", playerSource));
        assertTrue(sentText(playerSource).stream().anyMatch(line ->
                line.contains("Base configuration of 'demo':")));
        verify(player, never()).openMenu(any(MenuProvider.class));

        // The bare material form opens the anvil prompt (menu #0); a valid
        // block-state answer persists only the normalized registry ID.  The
        // prompt answers reach the player directly (the task 49 anvil
        // pattern), not the command source.
        assertEquals(1, dispatcher.execute("git4mc foundation material", playerSource));
        assertTrue(Git4McAnvilPrompt.isPending(player));
        submitAnvilValue(player, 0, "minecraft:oak_stairs[facing=north]");
        assertFalse(Git4McAnvilPrompt.isPending(player));
        assertEquals(Optional.of("minecraft:oak_stairs"), service.foundationMaterial("demo"));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Set the foundation material of 'demo' to minecraft:oak_stairs.")));

        // An unresolvable answer is rejected at the prompt boundary without
        // changing the setting (menu #1).
        assertEquals(1, dispatcher.execute("git4mc foundation material", playerSource));
        submitAnvilValue(player, 1, "minecraft:not_a_block");
        assertEquals(Optional.of("minecraft:oak_stairs"), service.foundationMaterial("demo"));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Invalid block state")));

        // The bare level form refuses non-numeric text with a clear message
        // (menu #2) and changes nothing.
        assertEquals(1, dispatcher.execute("git4mc foundation level", playerSource));
        submitAnvilValue(player, 2, "abc");
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("The foundation Y level must be a whole number")));
        assertEquals(DimensionMetadata.Bounds.defaultBounds(),
                service.workspaceBounds("demo").orElseThrow());

        // The bare size form (menu #3) sets the size; the bare level form
        // (menu #4) then moves the Y level within the dimension range.
        assertEquals(1, dispatcher.execute("git4mc foundation size", playerSource));
        submitAnvilValue(player, 3, "64 128 64");
        assertEquals(new DimensionMetadata.Bounds(
                new BlockPos(0, 0, 0), new Vec3i(64, 128, 64)),
                service.workspaceBounds("demo").orElseThrow());

        assertEquals(1, dispatcher.execute("git4mc foundation level", playerSource));
        submitAnvilValue(player, 4, "64");
        assertEquals(new DimensionMetadata.Bounds(
                new BlockPos(0, 64, 0), new Vec3i(64, 128, 64)),
                service.workspaceBounds("demo").orElseThrow());

        // A malformed size answer is refused (menu #5).
        assertEquals(1, dispatcher.execute("git4mc foundation size", playerSource));
        submitAnvilValue(player, 5, "64 128");
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Enter the base size as three whole numbers")));
    }

    @Test
    void bareFoundationFormsPointNonPlayerSourcesAtTheExplicitForms() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack console = consoleSource();

        // Non-player sources have no anvil: the bare forms fail with a
        // pointer at the explicit form instead.
        assertEquals(0, dispatcher.execute("git4mc foundation material", console));
        assertTrue(failureText(console).stream().anyMatch(line ->
                line.contains("/git4mc foundation material <block>|none [repo]")));
        assertEquals(0, dispatcher.execute("git4mc foundation level", console));
        assertTrue(failureText(console).stream().anyMatch(line ->
                line.contains("/git4mc foundation level <y> [repo]")));
        assertEquals(0, dispatcher.execute("git4mc foundation size", console));
        assertTrue(failureText(console).stream().anyMatch(line ->
                line.contains("/git4mc foundation size <x> <y> <z> [repo]")));
    }

    @Test
    void foundationCommandsStayOperatorGated() {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();

        // Every foundation form stays behind the unchanged operator-level
        // gate, under both roots.
        CommandSourceStack denied = mock(CommandSourceStack.class);
        when(denied.permissions()).thenReturn(PermissionSet.NO_PERMISSIONS);
        assertThrows(CommandSyntaxException.class,
                () -> dispatcher.execute("git4mc foundation", denied));
        assertThrows(CommandSyntaxException.class,
                () -> dispatcher.execute("git4mc foundation show demo", denied));
        assertThrows(CommandSyntaxException.class,
                () -> dispatcher.execute("git4mc foundation material minecraft:stone demo", denied));
        assertThrows(CommandSyntaxException.class,
                () -> dispatcher.execute("git4mc foundation level 64 demo", denied));
        assertThrows(CommandSyntaxException.class,
                () -> dispatcher.execute("git4mc foundation size 64 256 64 demo", denied));
        assertThrows(CommandSyntaxException.class,
                () -> dispatcher.execute("g4m foundation material", denied));
    }

    @Test
    void theAliasRootDispatchesTheFoundationSubtreeIdentically() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack console = consoleSource();

        // /g4m is a complete alias: the same subtree, the same messages.
        assertTrue(dispatcher.getRoot().getChild(Git4McCommands.COMMAND_NAME)
                .getChild("foundation").getChild("material") != null);
        assertTrue(dispatcher.getRoot().getChild(Git4McCommands.ALIAS_NAME)
                .getChild("foundation").getChild("material") != null);

        assertEquals(1, dispatcher.execute("g4m foundation material minecraft:stone demo", console));
        assertEquals(Optional.of("minecraft:stone"), service.foundationMaterial("demo"));
        assertTrue(sentText(console).stream().anyMatch(line ->
                line.contains("Set the foundation material of 'demo' to minecraft:stone.")));

        // The root suggests the foundation literal and its subcommands; the
        // repository argument suggests the repository names after the block.
        assertTrue(suggestionTexts(dispatcher, "git4mc ", console).contains("foundation"));
        assertTrue(suggestionTexts(dispatcher, "git4mc foundation ", console)
                .containsAll(List.of("show", "material", "level", "size")));
        assertTrue(suggestionTexts(dispatcher, "git4mc foundation material minecraft:stone ", console)
                .contains("demo"));
    }

    @Test
    void theMainHelpAdvertisesTheFoundationForms() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack console = consoleSource();

        assertEquals(1, dispatcher.execute("git4mc help", console));
        List<String> help = sentText(console);
        assertTrue(help.stream().anyMatch(line -> line.equals(
                        "/git4mc foundation show | material <block>|none | level <y> | size <x> <y> <z>")),
                "the main help must list the foundation forms: " + help);
        assertTrue(help.stream().anyMatch(line ->
                        line.contains("Base configuration: a material change takes effect")),
                "the main help must describe the base-configuration semantics: " + help);
    }

    @Test
    void theNoneLiteralFormPersistsTheNoPlatformSentinel() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack console = consoleSource();

        // The explicit 'none' literal persists the reserved no-platform
        // sentinel — the command counterpart of the GUI "No platform" item.
        assertEquals(1, dispatcher.execute("git4mc foundation material none demo", console));
        assertTrue(sentText(console).stream().anyMatch(line ->
                        line.contains("Set the foundation of 'demo' to no platform")),
                "the no-platform message must say no layer is laid");
        assertEquals(Optional.of(DimensionMetadata.NO_PLATFORM_MATERIAL),
                service.foundationMaterial("demo"));

        // The show form renders the sentinel through the shared display.
        assertEquals(1, dispatcher.execute("git4mc foundation show demo", console));
        assertTrue(sentText(console).stream().anyMatch(line ->
                line.equals("Foundation material: none (no platform)")));

        // The alias root dispatches the same literal for another repository.
        assertEquals(1, dispatcher.execute("g4m foundation material none other", console));
        assertEquals(Optional.of(DimensionMetadata.NO_PLATFORM_MATERIAL),
                service.foundationMaterial("other"));

        // The literal is suggested after the material keyword.
        assertTrue(suggestionTexts(dispatcher, "git4mc foundation material ", console)
                .contains(Git4McCommands.NO_PLATFORM_TOKEN));
    }

    @Test
    void theBareMaterialAnvilAcceptsTheNoneToken() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        PlayerSelectionSync.selection().select(PLAYER_UUID, "demo");
        ServerPlayer player = mockPlayer();
        CommandSourceStack playerSource = playerSource(player, server);

        // The bare material prompt accepts the reserved 'none' answer.
        assertEquals(1, dispatcher.execute("git4mc foundation material", playerSource));
        assertTrue(Git4McAnvilPrompt.isPending(player));
        submitAnvilValue(player, 0, "none");
        assertFalse(Git4McAnvilPrompt.isPending(player));
        assertEquals(Optional.of(DimensionMetadata.NO_PLATFORM_MATERIAL),
                service.foundationMaterial("demo"));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Set the foundation of 'demo' to no platform")));
    }

    @Test
    void theInitCreationFlowConfiguresTheFoundationBeforeTheFirstLay()
            throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        ServerPlayer player = mockPlayer();
        CommandSourceStack playerSource = playerSource(player, server);
        Map<BlockPos, BlockState> freshBlocks = new HashMap<>();
        AtomicInteger freshWrites = new AtomicInteger();
        stubPoolLevelFor("fresh", freshBlocks, freshWrites);

        // The explicit form for an unassigned repository opens the creation
        // prompts: the foundation material first, then the base dimensions.
        assertEquals(1, dispatcher.execute("git4mc init fresh", playerSource));
        assertTrue(Git4McAnvilPrompt.isPending(player));
        submitAnvilValue(player, 0, "minecraft:stone");
        assertTrue(Git4McAnvilPrompt.isPending(player),
                "the size prompt follows the material answer");
        submitAnvilValue(player, 1, "16 32 16");

        // The configuration persists before the workspace initialization, so
        // the FIRST foundation lay already uses the configured material.
        assertEquals(Optional.of("minecraft:stone"), service.foundationMaterial("fresh"));
        assertEquals(new DimensionMetadata.Bounds(
                        new BlockPos(0, 0, 0), new Vec3i(16, 32, 16)),
                service.workspaceBounds("fresh").orElseThrow());
        assertTrue(service.workspaceManager().isAssigned("fresh"));
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                assertEquals(Blocks.STONE.defaultBlockState(),
                        freshBlocks.get(new BlockPos(x, 0, z)),
                        "the first foundation lay must use the configured material");
            }
        }
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.equals("Initialized repository 'fresh' and its workspace.")));
    }

    @Test
    void theBareInitFlowAsksNameThenMaterialThenSize() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        ServerPlayer player = mockPlayer();
        CommandSourceStack playerSource = playerSource(player, server);
        Map<BlockPos, BlockState> secondBlocks = new HashMap<>();
        AtomicInteger secondWrites = new AtomicInteger();
        stubPoolLevelFor("second", secondBlocks, secondWrites);

        // The bare form opens the name prompt first; the material answer
        // 'none' selects the no-platform sentinel; the empty size answer
        // keeps the default dimensions.
        assertEquals(1, dispatcher.execute("git4mc init", playerSource));
        assertTrue(Git4McAnvilPrompt.isPending(player));
        submitAnvilValue(player, 0, "second");
        assertTrue(Git4McAnvilPrompt.isPending(player));
        submitAnvilValue(player, 1, "none");
        assertTrue(Git4McAnvilPrompt.isPending(player));
        submitAnvilValue(player, 2, "");

        assertEquals(Optional.of(DimensionMetadata.NO_PLATFORM_MATERIAL),
                service.foundationMaterial("second"));
        assertEquals(DimensionMetadata.Bounds.defaultBounds(),
                service.workspaceBounds("second").orElseThrow());
        assertTrue(service.workspaceManager().isAssigned("second"));
        // No platform: the initialization lays NOTHING — the region stays
        // untouched, exactly like the flat pool generator's air bottom.
        assertEquals(0, secondWrites.get(), "no platform must lay nothing");
        assertTrue(secondBlocks.isEmpty(), "no platform must not write any block");
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.equals("Initialized repository 'second' and its workspace.")));
    }

    @Test
    void closingTheAnvilAtAnyCreationPromptCancelsWithNothingPersisted()
            throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        ServerPlayer player = mockPlayer();
        CommandSourceStack playerSource = playerSource(player, server);

        // Closing the anvil at the material prompt (menu #0) cancels the
        // whole creation: no repository directory, no metadata entry, no
        // workspace.
        assertEquals(1, dispatcher.execute("git4mc init third", playerSource));
        assertTrue(Git4McAnvilPrompt.isPending(player));
        Git4McAnvilPrompt.cancelIfPending(anvilMenu(player, 0), player);
        assertFalse(Git4McAnvilPrompt.isPending(player));
        assertFalse(Files.exists(tempDir.resolve("git4mc").resolve("repositories")
                .resolve("third")), "a cancelled creation must not leave the Git repository");
        assertFalse(service.workspaceManager().isAssigned("third"));

        // Closing it at the size prompt (menu #2, after the material answer
        // at menu #1) is the same: every answer is collected before anything
        // is persisted.
        assertEquals(1, dispatcher.execute("git4mc init fourth", playerSource));
        submitAnvilValue(player, 1, "minecraft:stone");
        assertTrue(Git4McAnvilPrompt.isPending(player));
        Git4McAnvilPrompt.cancelIfPending(anvilMenu(player, 2), player);
        assertFalse(Git4McAnvilPrompt.isPending(player));
        assertFalse(Files.exists(tempDir.resolve("git4mc").resolve("repositories")
                .resolve("fourth")));
        assertFalse(service.workspaceManager().isAssigned("fourth"));
        assertEquals(Optional.empty(), service.foundationMaterial("fourth"));
    }

    @Test
    void initOfAnAssignedRepositoryStaysAPlainIdempotentReInit()
            throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        // The foundation command path assigns demo through the metadata
        // store (the first write assigns the pool entry).
        service.setFoundationMaterial("demo", "minecraft:stone");
        Map<BlockPos, BlockState> demoBlocks = new HashMap<>();
        AtomicInteger demoWrites = new AtomicInteger();
        stubPoolLevelFor("demo", demoBlocks, demoWrites);

        ServerPlayer player = mockPlayer();
        CommandSourceStack playerSource = playerSource(player, server);
        assertEquals(1, dispatcher.execute("git4mc init demo", playerSource));
        // An assigned repository is a re-initialization, not a creation: no
        // prompt opens at all.
        verify(player, never()).openMenu(any(MenuProvider.class));
        assertFalse(Git4McAnvilPrompt.isPending(player));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.equals("Initialized repository 'demo' and its workspace.")));
        // The plain re-init lays the configured material at the region
        // bottom (default bounds: the 64 x 64 foundation).
        assertEquals(Blocks.STONE.defaultBlockState(), demoBlocks.get(new BlockPos(0, 0, 0)));
        assertEquals(64 * 64, demoWrites.get());
    }

    @Test
    void consoleInitKeepsThePlainDefaultBehavior() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack console = consoleSource();

        // The bare form points at the explicit form: console has no anvil.
        assertEquals(0, dispatcher.execute("git4mc init", console));
        assertTrue(failureText(console).stream().anyMatch(line ->
                line.contains("/git4mc init <repo>")));

        // The explicit form initializes without any prompt.
        service.setFoundationMaterial("consolerepo", "minecraft:stone");
        Map<BlockPos, BlockState> consoleBlocks = new HashMap<>();
        AtomicInteger consoleWrites = new AtomicInteger();
        stubPoolLevelFor("consolerepo", consoleBlocks, consoleWrites);
        assertEquals(1, dispatcher.execute("git4mc init consolerepo", console));
        assertTrue(sentText(console).stream().anyMatch(line ->
                line.equals("Initialized repository 'consolerepo' and its workspace.")));
        assertEquals(Blocks.STONE.defaultBlockState(), consoleBlocks.get(new BlockPos(0, 0, 0)));
    }

    @Test
    void theSharedCreationHelpersParseTheAnvilAnswers() {
        // An empty answer keeps the default (the creation flow).
        assertNull(Git4McCommands.parseFoundationMaterialAnswer(buildContext, ""));
        assertNull(Git4McCommands.parseFoundationMaterialAnswer(buildContext, "   "));
        assertNull(Git4McCommands.parseBaseSizeAnswer(""));
        assertNull(Git4McCommands.parseBaseSizeAnswer("   "));
        // The 'none' token is case-insensitive.
        assertEquals(DimensionMetadata.NO_PLATFORM_MATERIAL,
                Git4McCommands.parseFoundationMaterialAnswer(buildContext, "none"));
        assertEquals(DimensionMetadata.NO_PLATFORM_MATERIAL,
                Git4McCommands.parseFoundationMaterialAnswer(buildContext, "NONE"));
        // A block-state answer normalizes to the registry ID.
        assertEquals("minecraft:oak_stairs",
                Git4McCommands.parseFoundationMaterialAnswer(
                        buildContext, "minecraft:oak_stairs[facing=north]"));
        // A malformed size answer is refused at the parse boundary.
        assertThrows(IllegalArgumentException.class,
                () -> Git4McCommands.parseBaseSizeAnswer("16 32"));
        // The shared display rendering.
        assertEquals("minecraft:bedrock (default)",
                Git4McCommands.foundationMaterialDisplay(null));
        assertEquals("none (no platform)", Git4McCommands.foundationMaterialDisplay(
                DimensionMetadata.NO_PLATFORM_MATERIAL));
        assertEquals("minecraft:stone",
                Git4McCommands.foundationMaterialDisplay("minecraft:stone"));
        // The no-platform success wording differs from the material one.
        String noPlatformMessage = Git4McCommands.foundationMaterialMessage(
                "demo", DimensionMetadata.NO_PLATFORM_MATERIAL);
        assertTrue(noPlatformMessage.contains("no platform"), noPlatformMessage);
        assertTrue(noPlatformMessage.contains("no foundation layer is laid"), noPlatformMessage);
    }

    private CommandDispatcher<CommandSourceStack> registerCommands() {
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        Git4McCommands.register(dispatcher, buildContext);
        return dispatcher;
    }

    private ServerPlayer mockPlayer() {
        ServerPlayer player = mock(ServerPlayer.class);
        when(player.permissions()).thenReturn(PermissionSet.ALL_PERMISSIONS);
        when(player.getUUID()).thenReturn(PLAYER_UUID);
        // level() stays null: the player is not inside a pool repository
        // dimension, so routing falls through to the runtime selection.
        return player;
    }

    private CommandSourceStack consoleSource() {
        CommandSourceStack source = mock(CommandSourceStack.class);
        when(source.permissions()).thenReturn(PermissionSet.ALL_PERMISSIONS);
        // isPlayer() stays false and getEntity() stays null, like the console.
        when(source.getServer()).thenReturn(server);
        return source;
    }

    private CommandSourceStack playerSource(ServerPlayer player, MinecraftServer server)
            throws CommandSyntaxException {
        CommandSourceStack source = mock(CommandSourceStack.class);
        when(source.permissions()).thenReturn(PermissionSet.ALL_PERMISSIONS);
        when(source.isPlayer()).thenReturn(true);
        when(source.getEntity()).thenReturn(player);
        when(source.getPlayerOrException()).thenReturn(player);
        when(source.getServer()).thenReturn(server);
        return source;
    }

    /**
     * Materializes the anvil prompt menu shown to the player at the given
     * 0-based {@code openMenu} index (task 49) and submits {@code value}
     * through it, exactly like {@code Git4McGuiRepositoryIconTest}.
     */
    private void submitAnvilValue(ServerPlayer player, int menuIndex, String value) {
        Git4McAnvilMenu menu = anvilMenu(player, menuIndex);
        menu.setItemName(value);
        assertTrue(Git4McAnvilPrompt.allowsTake(menu, player));
        Git4McAnvilPrompt.complete(menu, player);
    }

    /**
     * Materializes the anvil prompt menu shown to the player at the given
     * 0-based {@code openMenu} index WITHOUT submitting — the cancel-on-close
     * path (the {@code removed()} hook of a closed anvil) drives it.
     */
    private Git4McAnvilMenu anvilMenu(ServerPlayer player, int menuIndex) {
        ArgumentCaptor<MenuProvider> provider = ArgumentCaptor.forClass(MenuProvider.class);
        verify(player, atLeast(menuIndex + 1)).openMenu(provider.capture());
        Inventory inventory = new Inventory(player, new EntityEquipment());
        return (Git4McAnvilMenu) provider.getAllValues().get(menuIndex)
                .createMenu(menuIndex + 1, inventory, player);
    }

    private static Set<String> suggestionTexts(
            CommandDispatcher<CommandSourceStack> dispatcher, String input, CommandSourceStack source
    ) {
        ParseResults<CommandSourceStack> parse = dispatcher.parse(input, source);
        assertTrue(parse.getExceptions().isEmpty(), () -> input + " should parse");
        Suggestions suggestions = dispatcher.getCompletionSuggestions(parse).join();
        return suggestions.getList().stream()
                .map(Suggestion::getText).collect(Collectors.toSet());
    }

    private static List<String> sentText(CommandSourceStack source) {
        ArgumentCaptor<Component> captor = ArgumentCaptor.forClass(Component.class);
        verify(source, atLeastOnce()).sendSystemMessage(captor.capture());
        return captor.getAllValues().stream().map(Component::getString).toList();
    }

    /**
     * The chat lines the player received directly — the task 49 anvil
     * pattern routes every prompt answer (success and refusal) to the
     * player, not the command source.
     */
    private static List<String> sentText(ServerPlayer player) {
        ArgumentCaptor<Component> captor = ArgumentCaptor.forClass(Component.class);
        verify(player, atLeastOnce()).sendSystemMessage(captor.capture());
        return captor.getAllValues().stream().map(Component::getString).toList();
    }

    private static List<String> failureText(CommandSourceStack source) {
        ArgumentCaptor<Component> captor = ArgumentCaptor.forClass(Component.class);
        verify(source, atLeastOnce()).sendFailure(captor.capture());
        return captor.getAllValues().stream().map(Component::getString).toList();
    }

    /**
     * Stubs the pool level of the repository's hashed pool dimension: the
     * {@code PoolWorkspaceFlowTest} in-memory pattern — block reads/writes
     * hit the map (writes counted), chunk loading and the world border
     * satisfy the loading and validation guards, and the entity query is
     * empty.  Only the guards the creation flow exercises are stubbed (no
     * capture scans).
     */
    private void stubPoolLevelFor(String repository, Map<BlockPos, BlockState> blocks,
            AtomicInteger writes) {
        ResourceKey<Level> dimensionKey = ResourceKey.create(Registries.DIMENSION,
                DimensionMetadata.dimensionId(DimensionMetadata.hashPoolIndex(repository)));
        ServerLevel level = mock(ServerLevel.class, withSettings().stubOnly());
        when(level.dimension()).thenReturn(dimensionKey);
        when(level.getServer()).thenReturn(server);
        when(level.isClientSide()).thenReturn(false);
        when(level.registryAccess()).thenReturn(
                RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
        DimensionType dimensionType = mock(DimensionType.class, withSettings().stubOnly());
        when(dimensionType.minY()).thenReturn(0);
        when(dimensionType.height()).thenReturn(256);
        when(level.dimensionType()).thenReturn(dimensionType);
        WorldBorder border = mock(WorldBorder.class, withSettings().stubOnly());
        when(border.isWithinBounds(any(AABB.class))).thenReturn(true);
        when(level.getWorldBorder()).thenReturn(border);
        LevelChunk chunk = mock(LevelChunk.class, withSettings().stubOnly());
        ServerChunkCache chunkSource = mock(ServerChunkCache.class, withSettings().stubOnly());
        when(chunkSource.getChunk(anyInt(), anyInt(), anyBoolean())).thenReturn(chunk);
        when(level.getChunkSource()).thenReturn(chunkSource);
        when(level.getBlockState(any(BlockPos.class))).thenAnswer(invocation -> {
            BlockState state = blocks.get(invocation.<BlockPos>getArgument(0).immutable());
            return state != null ? state : Blocks.AIR.defaultBlockState();
        });
        when(level.setBlock(any(BlockPos.class), any(BlockState.class), anyInt()))
                .thenAnswer(invocation -> writeBlock(blocks, writes, invocation));
        when(level.setBlock(any(BlockPos.class), any(BlockState.class), anyInt(), anyInt()))
                .thenAnswer(invocation -> writeBlock(blocks, writes, invocation));
        when(level.getEntities(nullable(Entity.class), any(AABB.class), any()))
                .thenReturn(List.of());
        when(server.getLevel(dimensionKey)).thenReturn(level);
    }

    private static boolean writeBlock(Map<BlockPos, BlockState> blocks, AtomicInteger writes,
            org.mockito.invocation.InvocationOnMock invocation) {
        blocks.put(invocation.<BlockPos>getArgument(0).immutable(), invocation.getArgument(1));
        writes.incrementAndGet();
        return true;
    }
}
