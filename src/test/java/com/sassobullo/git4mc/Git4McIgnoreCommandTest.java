package com.sassobullo.git4mc;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Task 30 (GitHub issue #1): the {@code /git4mc gitignore} command subtree
 * (task 46 renamed the typed command from {@code ignore}; the feature's
 * display name is {@code .gitignore} and the old {@code ignore} command is
 * removed entirely, with no hidden alias).
 *
 * <p>The greedy {@code add/remove} spec disambiguates at runtime — one token
 * is a block id for the source's resolved repository, two tokens must start
 * with an existing repository name — because Brigadier 1.3.x cannot express
 * both forms as sibling layouts (a single-token input ties between the repo
 * argument and the greedy sibling and the tie breaks by insertion order).
 * These tests cover the spec parsing, the operator-level gate, and the full
 * console and player-source flows against a real service below a
 * {@code @TempDir} save path, including the registry-validated add boundary,
 * the registry-skipping remove boundary, and the persisted v1 state file.</p>
 */
class Git4McIgnoreCommandTest {
    private static final UUID PLAYER_UUID =
            UUID.fromString("24b1c9d0-0000-4000-8000-000000000030");
    private static final String STATE_FILE = "git4mc/block-ignores.tsv";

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
        // The add boundary parses block identifiers against the real
        // built-in registries, exactly like Commands.createValidationContext
        // provides for a running server.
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
    void parseIgnoreSpecDisambiguatesTheGreedySpecAtRuntime() {
        Predicate<String> demoExists = "demo"::equals;

        // One token is the block-only form: the block applies to the
        // source's resolved repository. Even a token which happens to name
        // an existing repository stays a block id at parse time.
        Git4McCommands.IgnoreSpec blockOnly =
                Git4McCommands.parseIgnoreSpec("minecraft:stone", demoExists);
        assertNull(blockOnly.repository());
        assertEquals("minecraft:stone", blockOnly.blockId());
        Git4McCommands.IgnoreSpec repoShapedBlock =
                Git4McCommands.parseIgnoreSpec("demo", demoExists);
        assertNull(repoShapedBlock.repository());
        assertEquals("demo", repoShapedBlock.blockId());

        // Two tokens are the explicit form, but only when the first token
        // names an existing repository.
        Git4McCommands.IgnoreSpec explicit =
                Git4McCommands.parseIgnoreSpec("demo minecraft:stone", demoExists);
        assertEquals("demo", explicit.repository());
        assertEquals("minecraft:stone", explicit.blockId());
        // Surrounding and inner whitespace never split the spec otherwise.
        explicit = Git4McCommands.parseIgnoreSpec("  demo   minecraft:stone  ", demoExists);
        assertEquals("demo", explicit.repository());
        assertEquals("minecraft:stone", explicit.blockId());

        // An unknown repository in the explicit position is refused with a
        // pointer at the block-only form.
        IllegalArgumentException unknownRepo = assertThrows(IllegalArgumentException.class,
                () -> Git4McCommands.parseIgnoreSpec("nosuch minecraft:stone", demoExists));
        assertTrue(unknownRepo.getMessage().contains("does not exist"));

        // A block id is a single token: three tokens are refused.
        IllegalArgumentException tooMany = assertThrows(IllegalArgumentException.class,
                () -> Git4McCommands.parseIgnoreSpec("demo stone dirt", demoExists));
        assertTrue(tooMany.getMessage().contains("single token"));

        // Empty and null specs are refused with an example.
        IllegalArgumentException empty = assertThrows(IllegalArgumentException.class,
                () -> Git4McCommands.parseIgnoreSpec("", demoExists));
        assertTrue(empty.getMessage().contains("gitignore add minecraft:stone"));
        assertThrows(IllegalArgumentException.class,
                () -> Git4McCommands.parseIgnoreSpec("   ", demoExists));
        assertThrows(IllegalArgumentException.class,
                () -> Git4McCommands.parseIgnoreSpec(null, demoExists));
    }

    @Test
    void bareGitignoreSendsHelpAndTheSubtreeStaysOperatorGated() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack console = consoleSource();

        // The bare gitignore subtree sends its own help, not the root help.
        assertEquals(1, dispatcher.execute("git4mc gitignore", console));
        assertTrue(sentText(console).stream()
                .anyMatch(line -> line.contains(".gitignore (per repository):")));
        assertTrue(sentText(console).stream()
                .anyMatch(line -> line.contains("/git4mc gitignore list [repo]")));

        // Task 46: the old ignore command is removed entirely — no hidden
        // alias — under both roots, and it is no longer suggested.
        assertNull(dispatcher.getRoot().getChild(Git4McCommands.COMMAND_NAME).getChild("ignore"),
                "/git4mc ignore must not be registered");
        assertNull(dispatcher.getRoot().getChild(Git4McCommands.ALIAS_NAME).getChild("ignore"),
                "/g4m ignore must not be registered");
        assertNotNull(dispatcher.getRoot().getChild(Git4McCommands.COMMAND_NAME).getChild("gitignore"),
                "/git4mc gitignore must remain registered");
        assertNotNull(dispatcher.getRoot().getChild(Git4McCommands.ALIAS_NAME).getChild("gitignore"),
                "/g4m gitignore must remain registered");
        assertThrows(CommandSyntaxException.class,
                () -> dispatcher.execute("git4mc ignore", console));
        assertThrows(CommandSyntaxException.class,
                () -> dispatcher.execute("g4m ignore", console));
        assertFalse(suggestionTexts(dispatcher, "git4mc ", console).contains("ignore"),
                "ignore must not be suggested under /git4mc");
        assertTrue(suggestionTexts(dispatcher, "git4mc ", console).contains("gitignore"),
                "gitignore must be suggested under /git4mc");
        assertFalse(suggestionTexts(dispatcher, "g4m ", console).contains("ignore"),
                "ignore must not be suggested under /g4m");

        // Every gitignore subcommand stays behind the unchanged operator-level
        // gate: a source below gamemaster level cannot reach any of them.
        CommandSourceStack denied = mock(CommandSourceStack.class);
        when(denied.permissions()).thenReturn(PermissionSet.NO_PERMISSIONS);
        assertThrows(CommandSyntaxException.class,
                () -> dispatcher.execute("git4mc gitignore list", denied));
        assertThrows(CommandSyntaxException.class,
                () -> dispatcher.execute("git4mc gitignore add demo minecraft:stone", denied));
        assertThrows(CommandSyntaxException.class,
                () -> dispatcher.execute("git4mc gitignore remove demo minecraft:stone", denied));
        assertThrows(CommandSyntaxException.class,
                () -> dispatcher.execute("git4mc gitignore clear demo", denied));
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

    @Test
    void gitignoreCommandsRoundTripThroughTheRealService() throws CommandSyntaxException, IOException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack console = consoleSource();

        // The explicit <repo> <block> form acts on the named repository and
        // reports the .gitignore semantics.
        assertEquals(1, dispatcher.execute("git4mc gitignore add demo minecraft:stone", console));
        assertTrue(sentText(console).stream().anyMatch(line ->
                line.contains("Added minecraft:stone to the .gitignore of 'demo'")));
        assertEquals(List.of("minecraft:stone"), service.ignoredBlocks("demo"));

        // Re-adding is an idempotent no-op with its own message.
        assertEquals(1, dispatcher.execute("git4mc gitignore add demo minecraft:stone", console));
        assertTrue(sentText(console).stream().anyMatch(line ->
                line.contains("already contains minecraft:stone")));

        // The add boundary validates against the block registry and persists
        // only the normalized registry ID: block-state properties are dropped.
        assertEquals(1, dispatcher.execute(
                "git4mc gitignore add demo minecraft:oak_stairs[facing=north]", console));
        assertTrue(service.ignoredBlocks("demo").contains("minecraft:oak_stairs"));

        // The persisted v1 state file holds the sorted, semicolon-joined row.
        List<String> lines = Files.readAllLines(tempDir.resolve(STATE_FILE),
                StandardCharsets.UTF_8);
        assertEquals("# git4mc block ignore rules v1", lines.get(0));
        assertTrue(lines.contains("demo\tminecraft:oak_stairs;minecraft:stone"));

        // An unresolvable block id is rejected at the boundary.
        assertEquals(0, dispatcher.execute("git4mc gitignore add demo minecraft:not_a_block", console));
        assertTrue(failureText(console).stream().anyMatch(line ->
                line.contains("Invalid block state")));
        assertEquals(List.of("minecraft:oak_stairs", "minecraft:stone"),
                service.ignoredBlocks("demo"));

        // The explicit form refuses an unknown repository ...
        assertEquals(0, dispatcher.execute("git4mc gitignore add nosuchrepo minecraft:stone", console));
        assertTrue(failureText(console).stream().anyMatch(line ->
                line.contains("does not exist")));
        // ... and a multi-token block id.
        assertEquals(0, dispatcher.execute("git4mc gitignore add demo stone dirt", console));
        assertTrue(failureText(console).stream().anyMatch(line ->
                line.contains("single token")));

        // list reports the sorted identifiers.
        assertEquals(1, dispatcher.execute("git4mc gitignore list demo", console));
        assertTrue(sentText(console).stream().anyMatch(line ->
                line.contains("'.gitignore' of 'demo'")
                        && line.contains("blocks omitted from new captures")));
        assertTrue(sentText(console).stream().anyMatch(line ->
                line.equals("minecraft:oak_stairs")));
        assertTrue(sentText(console).stream().anyMatch(line ->
                line.equals("minecraft:stone")));

        // remove stops ignoring and reports the new-capture semantics.
        assertEquals(1, dispatcher.execute("git4mc gitignore remove demo minecraft:stone", console));
        assertTrue(sentText(console).stream().anyMatch(line ->
                line.contains("Removed minecraft:stone from the .gitignore of 'demo'")));
        assertEquals(List.of("minecraft:oak_stairs"), service.ignoredBlocks("demo"));
        // Removing again is a no-op with its own message.
        assertEquals(1, dispatcher.execute("git4mc gitignore remove demo minecraft:stone", console));
        assertTrue(sentText(console).stream().anyMatch(line ->
                line.contains("does not contain minecraft:stone; nothing to remove")));

        // The remove boundary deliberately skips the registry check: an
        // entry whose block no longer resolves is still removable without
        // clearing the whole list.
        service.addIgnoredBlock("demo", "minecraft:not_a_real_block");
        assertEquals(1, dispatcher.execute(
                "git4mc gitignore remove demo minecraft:not_a_real_block", console));
        assertTrue(sentText(console).stream().anyMatch(line ->
                line.contains("Removed minecraft:not_a_real_block from the .gitignore of 'demo'")));
        assertEquals(List.of("minecraft:oak_stairs"), service.ignoredBlocks("demo"));

        // clear resets the whole list; the row never round-trips as empty.
        assertEquals(1, dispatcher.execute("git4mc gitignore clear demo", console));
        assertTrue(sentText(console).stream().anyMatch(line ->
                line.contains("Cleared the .gitignore of 'demo'")));
        assertTrue(service.ignoredBlocks("demo").isEmpty());
        List<String> afterClear = Files.readAllLines(tempDir.resolve(STATE_FILE),
                StandardCharsets.UTF_8);
        assertEquals(List.of("# git4mc block ignore rules v1"), afterClear);
        assertEquals(1, dispatcher.execute("git4mc gitignore list demo", console));
        assertTrue(sentText(console).stream().anyMatch(line ->
                line.contains("The .gitignore of 'demo' is empty")));
    }

    @Test
    void blockOnlyFormActsOnThePlayersOwnRepository() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        PlayerSelectionSync.selection().select(PLAYER_UUID, "demo");
        ServerPlayer player = mockPlayer();
        CommandSourceStack playerSource = playerSource(player, server);

        // A single block id acts on the player's resolved repository.
        assertEquals(1, dispatcher.execute("git4mc gitignore add minecraft:dirt", playerSource));
        assertTrue(sentText(playerSource).stream().anyMatch(line ->
                line.contains("Added minecraft:dirt to the .gitignore of 'demo'")));
        assertTrue(service.ignoredBlocks("demo").contains("minecraft:dirt"));
        // The explicit form still names the repository for players.
        assertEquals(1, dispatcher.execute("git4mc gitignore add other minecraft:stone", playerSource));
        assertTrue(service.ignoredBlocks("other").contains("minecraft:stone"));
        assertTrue(service.ignoredBlocks("demo").contains("minecraft:dirt"));

        // list and clear resolve the player's repository like every other
        // repository-scoped command.
        assertEquals(1, dispatcher.execute("git4mc gitignore list", playerSource));
        assertTrue(sentText(playerSource).stream().anyMatch(line ->
                line.contains("'.gitignore' of 'demo'")));
        assertEquals(1, dispatcher.execute("git4mc gitignore clear", playerSource));
        assertTrue(service.ignoredBlocks("demo").isEmpty());

        // A player without a selection or dimension gets the explicit
        // "no repository selected" error instead of a silent default.
        PlayerSelectionSync.selection().clear(PLAYER_UUID);
        assertEquals(0, dispatcher.execute("git4mc gitignore list", playerSource));
        assertTrue(failureText(playerSource).stream().anyMatch(line ->
                line.contains("No repository selected")));
    }

    @Test
    void blockOnlyFormFromConsoleNeedsTheServerGlobalRepository() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack console = consoleSource();

        // The console never consumes a player's selection: the block-only
        // form resolves the server-global active repository, which is
        // unset here, so the command fails with the documented error.
        assertEquals(0, dispatcher.execute("git4mc gitignore add minecraft:dirt", console));
        assertTrue(failureText(console).stream().anyMatch(line ->
                line.contains("No git4mc workspace repository is selected")));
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