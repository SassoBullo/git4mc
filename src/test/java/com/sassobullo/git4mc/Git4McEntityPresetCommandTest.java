package com.sassobullo.git4mc;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.sassobullo.git4mc.workspace.EntityPreset;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.level.storage.LevelResource;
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
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Task 48: the {@code gitignore entities} command subtree — the mutually
 * exclusive entity capture presets ({@code none}, {@code items}, {@code all})
 * behind the {@code /git4mc} and {@code /g4m} roots.
 *
 * <p>The greedy spec mirrors {@code gitignore add/remove}: one token is a
 * preset name for the source's resolved repository (task 29 routing), and
 * two tokens are read as {@code <repo> <preset>} only when the repository
 * exists.  These tests cover the spec parsing, the operator-level gate, the
 * show/set/already messages against a real service below a {@code @TempDir}
 * save path, the per-repository v1 persistence, the tab suggestions, the
 * subtree help, and the main help line.</p>
 */
class Git4McEntityPresetCommandTest {
    private static final UUID PLAYER_UUID =
            UUID.fromString("24b1c9d0-0000-4000-8000-000000000048");
    private static final String STATE_FILE = "git4mc/entity-presets.tsv";

    @TempDir
    Path tempDir;

    private MinecraftServer server;
    private Git4McService service;
    private CommandBuildContext buildContext;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach
    void setUp() {
        server = mock(MinecraftServer.class);
        when(server.getWorldPath(LevelResource.DATA)).thenReturn(tempDir);
        service = Git4McCommands.service(server);
        service.repositories().createRepository("demo");
        service.repositories().createRepository("other");
        buildContext = Commands.createValidationContext(
                RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
    }

    @AfterEach
    void tearDown() {
        Git4McTextInput.clear();
        PlayerSelectionSync.selection().clear(PLAYER_UUID);
        Git4McCommands.close(server);
    }

    @Test
    void parseEntityPresetSpecDisambiguatesTheGreedySpecAtRuntime() {
        Predicate<String> demoExists = "demo"::equals;

        // One token is the preset-only form: the preset applies to the
        // source's resolved repository. Even a token which happens to name
        // an existing repository stays a preset at parse time.
        Git4McCommands.EntityPresetSpec presetOnly =
                Git4McCommands.parseEntityPresetSpec("items", demoExists);
        assertNull(presetOnly.repository());
        assertEquals(EntityPreset.ITEMS, presetOnly.preset());
        Git4McCommands.EntityPresetSpec noneOnly =
                Git4McCommands.parseEntityPresetSpec("  none  ", demoExists);
        assertNull(noneOnly.repository());
        assertEquals(EntityPreset.NONE, noneOnly.preset());
        // A single token which is not a preset name fails at the boundary.
        assertThrows(IllegalArgumentException.class,
                () -> Git4McCommands.parseEntityPresetSpec("demo", demoExists));

        // Two tokens are the explicit form, but only when the first token
        // names an existing repository.
        Git4McCommands.EntityPresetSpec explicit =
                Git4McCommands.parseEntityPresetSpec("demo all", demoExists);
        assertEquals("demo", explicit.repository());
        assertEquals(EntityPreset.ALL, explicit.preset());
        // Surrounding and inner whitespace never split the spec otherwise.
        explicit = Git4McCommands.parseEntityPresetSpec("  demo   all  ", demoExists);
        assertEquals("demo", explicit.repository());
        assertEquals(EntityPreset.ALL, explicit.preset());

        // An unknown repository in the explicit position is refused with a
        // pointer at the preset-only form.
        IllegalArgumentException unknownRepo = assertThrows(IllegalArgumentException.class,
                () -> Git4McCommands.parseEntityPresetSpec("nosuch all", demoExists));
        assertEquals("Repository 'nosuch' does not exist; pass a single entity preset"
                + " to set it in your repository, or create and select it first",
                unknownRepo.getMessage());

        // A preset is a single token: three tokens are refused.
        IllegalArgumentException tooMany = assertThrows(IllegalArgumentException.class,
                () -> Git4McCommands.parseEntityPresetSpec("demo items all", demoExists));
        assertEquals("An entity preset is a single token:"
                + " /git4mc gitignore entities <repo> <preset>", tooMany.getMessage());

        // Empty, blank, and null specs are refused with an example.
        IllegalArgumentException empty = assertThrows(IllegalArgumentException.class,
                () -> Git4McCommands.parseEntityPresetSpec("", demoExists));
        assertEquals("Specify an entity preset (none, items, or all),"
                + " e.g. /git4mc gitignore entities items", empty.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> Git4McCommands.parseEntityPresetSpec("   ", demoExists));
        assertThrows(IllegalArgumentException.class,
                () -> Git4McCommands.parseEntityPresetSpec(null, demoExists));

        // An unknown preset name fails with the allowed list at the boundary.
        IllegalArgumentException unknownPreset = assertThrows(IllegalArgumentException.class,
                () -> Git4McCommands.parseEntityPresetSpec("animals", demoExists));
        assertTrue(unknownPreset.getMessage().contains("expected one of: none, items, all"));
    }

    @Test
    void entitiesCommandsRoundTripThroughTheRealService() throws CommandSyntaxException, IOException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack console = consoleSource();

        // The explicit <repo> <preset> form acts on the named repository and
        // reports the capture-only semantics.
        assertEquals(1, dispatcher.execute("git4mc gitignore entities demo items", console));
        assertTrue(sentText(console).stream().anyMatch(line ->
                line.contains("Set the entity preset of 'demo' to items:"
                        + " new captures omit dropped item entities;"
                        + " existing snapshots keep them.")));
        assertEquals(EntityPreset.ITEMS, service.entityPreset("demo"));

        // Re-selecting the current preset is an idempotent no-op with its
        // own message.
        assertEquals(1, dispatcher.execute("git4mc gitignore entities demo items", console));
        assertTrue(sentText(console).stream().anyMatch(line ->
                line.contains("The entity preset of 'demo' is already items.")));

        // The presets are mutually exclusive: the next selection replaces
        // the previous one.
        assertEquals(1, dispatcher.execute("git4mc gitignore entities demo all", console));
        assertEquals(EntityPreset.ALL, service.entityPreset("demo"));
        assertEquals(1, dispatcher.execute("git4mc gitignore entities other items", console));
        assertEquals(EntityPreset.ITEMS, service.entityPreset("other"));
        assertEquals(EntityPreset.ALL, service.entityPreset("demo"),
                "the presets persist per repository");

        // The bare command reports the resolved repository's current preset
        // with its capture policy (the player-routing test covers the bare
        // form against a resolved repository; the greedy spec never accepts
        // a bare repository name here, exactly like the preset-only parse).
        assertEquals(0, dispatcher.execute("git4mc gitignore entities demo", console));
        assertTrue(failureText(console).stream().anyMatch(line ->
                line.contains("Unknown entity preset 'demo'")));

        // Selecting none drops the row: the default never round-trips.
        assertEquals(1, dispatcher.execute("git4mc gitignore entities demo none", console));
        assertEquals(EntityPreset.NONE, service.entityPreset("demo"));
        List<String> lines = Files.readAllLines(tempDir.resolve(STATE_FILE),
                StandardCharsets.UTF_8);
        assertEquals(List.of("# git4mc entity presets v1", "other\titems"), lines);

        // An unresolvable repository in the explicit position and a
        // multi-token preset are refused at the boundary.
        assertEquals(0, dispatcher.execute("git4mc gitignore entities nosuchrepo items", console));
        assertTrue(failureText(console).stream().anyMatch(line ->
                line.contains("does not exist")));
        assertEquals(0, dispatcher.execute("git4mc gitignore entities demo items all", console));
        assertTrue(failureText(console).stream().anyMatch(line ->
                line.contains("single token")));
        // An unknown preset name is refused with the allowed list.
        assertEquals(0, dispatcher.execute("git4mc gitignore entities demo animals", console));
        assertTrue(failureText(console).stream().anyMatch(line ->
                line.contains("Unknown entity preset 'animals'")));
    }

    @Test
    void presetOnlyFormActsOnThePlayersOwnRepository() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        PlayerSelectionSync.selection().select(PLAYER_UUID, "demo");
        ServerPlayer player = mockPlayer();
        CommandSourceStack playerSource = playerSource(player, server);

        // A single preset token acts on the player's resolved repository
        // (task 29 routing, like the ignore commands' block-only form).
        assertEquals(1, dispatcher.execute("git4mc gitignore entities items", playerSource));
        assertTrue(sentText(playerSource).stream().anyMatch(line ->
                line.contains("Set the entity preset of 'demo' to items")));
        assertEquals(EntityPreset.ITEMS, service.entityPreset("demo"));
        // The bare command reports the player's resolved repository.
        assertEquals(1, dispatcher.execute("git4mc gitignore entities", playerSource));
        assertTrue(sentText(playerSource).stream().anyMatch(line ->
                line.contains("The entity preset of 'demo' is items")));
        // The explicit form still names the repository for players.
        assertEquals(1, dispatcher.execute("git4mc gitignore entities other all", playerSource));
        assertEquals(EntityPreset.ALL, service.entityPreset("other"));
        assertEquals(EntityPreset.ITEMS, service.entityPreset("demo"));

        // A player without a selection or dimension gets the explicit
        // "no repository selected" error instead of a silent default.
        PlayerSelectionSync.selection().clear(PLAYER_UUID);
        assertEquals(0, dispatcher.execute("git4mc gitignore entities", playerSource));
        assertTrue(failureText(playerSource).stream().anyMatch(line ->
                line.contains("No repository selected")));
    }

    @Test
    void presetOnlyFormFromConsoleNeedsTheServerGlobalRepository() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack console = consoleSource();

        // The console never consumes a player's selection: the preset-only
        // form resolves the server-global active repository, which is unset
        // here, so the command fails with the documented error.
        assertEquals(0, dispatcher.execute("git4mc gitignore entities items", console));
        assertTrue(failureText(console).stream().anyMatch(line ->
                line.contains("No git4mc workspace repository is selected")));
    }

    @Test
    void entitiesSubtreeStaysOperatorGatedAndSuggestsRepositories()
            throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack console = consoleSource();

        // The entities subtree is registered under both roots.
        assertTrue(dispatcher.getRoot().getChild(Git4McCommands.COMMAND_NAME)
                .getChild("gitignore").getChild("entities") != null);
        assertTrue(dispatcher.getRoot().getChild(Git4McCommands.ALIAS_NAME)
                .getChild("gitignore").getChild("entities") != null);

        // Every entities form stays behind the unchanged operator-level gate.
        CommandSourceStack denied = mock(CommandSourceStack.class);
        when(denied.permissions()).thenReturn(PermissionSet.NO_PERMISSIONS);
        assertThrows(CommandSyntaxException.class,
                () -> dispatcher.execute("git4mc gitignore entities", denied));
        assertThrows(CommandSyntaxException.class,
                () -> dispatcher.execute("git4mc gitignore entities demo items", denied));
        assertThrows(CommandSyntaxException.class,
                () -> dispatcher.execute("g4m gitignore entities items", denied));

        // The greedy spec suggests the repository names, like add/remove.
        assertTrue(suggestionTexts(dispatcher, "git4mc gitignore entities ", console)
                .containsAll(List.of("demo", "other")));
        assertTrue(suggestionTexts(dispatcher, "g4m gitignore entities ", console)
                .containsAll(List.of("demo", "other")));
    }

    @Test
    void theAliasRootDispatchesTheEntitiesSubtreeIdentically() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack console = consoleSource();

        // /g4m is a complete alias: the same subtree, the same messages.
        assertEquals(1, dispatcher.execute("g4m gitignore entities demo items", console));
        assertTrue(sentText(console).stream().anyMatch(line ->
                line.contains("Set the entity preset of 'demo' to items")));
        assertEquals(EntityPreset.ITEMS, service.entityPreset("demo"));
        assertEquals(1, dispatcher.execute("g4m gitignore entities demo items", console));
        assertTrue(sentText(console).stream().anyMatch(line ->
                line.contains("The entity preset of 'demo' is already items.")));
    }

    @Test
    void theSubtreeHelpAndTheMainHelpLineAdvertiseTheEntitiesForms()
            throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack console = consoleSource();

        // The bare gitignore subtree help carries the entities line and the
        // extended capture-semantics description.
        assertEquals(1, dispatcher.execute("git4mc gitignore", console));
        List<String> help = sentText(console);
        assertTrue(help.stream().anyMatch(line -> line.equals(
                        "/git4mc gitignore entities [preset] | entities <repo> <preset>")),
                "the subtree help must list the entities forms: " + help);
        assertTrue(help.stream().anyMatch(line ->
                        line.contains("The entity preset (none, items, or all)"
                                + " replaces the previous selection;"
                                + " players are never captured under any preset.")),
                "the subtree help must describe the preset semantics: " + help);

        // The main help line lists the entities subcommand.
        CommandSourceStack helpSource = consoleSource();
        assertEquals(1, dispatcher.execute("git4mc help", helpSource));
        assertTrue(sentText(helpSource).stream().anyMatch(line -> line.equals(
                        "/git4mc gitignore list | add | remove | clear | entities")),
                "the main help must advertise the gitignore entities subtree");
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

    private static java.util.Set<String> suggestionTexts(
            CommandDispatcher<CommandSourceStack> dispatcher, String input, CommandSourceStack source
    ) {
        com.mojang.brigadier.ParseResults<CommandSourceStack> parse =
                dispatcher.parse(input, source);
        assertTrue(parse.getExceptions().isEmpty(), () -> input + " should parse");
        return dispatcher.getCompletionSuggestions(parse).join().getList().stream()
                .map(com.mojang.brigadier.suggestion.Suggestion::getText)
                .collect(java.util.stream.Collectors.toSet());
    }

    private static List<String> sentText(CommandSourceStack source) {
        ArgumentCaptor<Component> captor = ArgumentCaptor.forClass(Component.class);
        verify(source, atLeastOnce()).sendSystemMessage(captor.capture());
        return captor.getAllValues().stream().map(Component::getString).toList();
    }

    private static List<String> failureText(CommandSourceStack source) {
        ArgumentCaptor<Component> captor = ArgumentCaptor.forClass(Component.class);
        verify(source, atLeastOnce()).sendFailure(captor.capture());
        return captor.getAllValues().stream().map(Component::getString).toList();
    }
}
