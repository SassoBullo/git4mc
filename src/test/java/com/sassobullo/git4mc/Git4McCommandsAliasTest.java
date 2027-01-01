package com.sassobullo.git4mc;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.tree.CommandNode;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.level.storage.LevelResource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Task 21: {@code /g4m} must be a complete alias of {@code /git4mc}. Both
 * roots are registered from one shared tree factory, so this test locks the
 * observable parity: identical subtree shape, the task 20 bare-root GUI
 * behavior for players, console help without a player-only exception, the
 * unchanged operator permission gate, service-backed subcommand dispatch,
 * and matching tab completion. {@code /g} must not be registered.
 *
 * <p>Follows the mocked-server pattern of {@code Git4McCommandsRootTest}:
 * the service layer only touches the filesystem below a {@code @TempDir}
 * save path. Rendered menus and chat prompts remain real-client verification.</p>
 */
class Git4McCommandsAliasTest {
    @TempDir
    Path tempDir;

    private final List<MinecraftServer> servers = new ArrayList<>();

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @AfterEach
    void closeServices() {
        for (MinecraftServer server : servers) {
            Git4McCommands.close(server);
        }
        servers.clear();
    }

    @Test
    void bothRootsShareOneTreeShapeAndNoShortGIsRegistered() {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();

        assertNotNull(dispatcher.getRoot().getChild(Git4McCommands.COMMAND_NAME));
        assertNotNull(dispatcher.getRoot().getChild(Git4McCommands.ALIAS_NAME));
        // Task 21 scope: the single-letter form is deliberately not registered.
        assertNull(dispatcher.getRoot().getChild("g"), "/g must not be registered");

        // Every literal and argument name at every depth must match between
        // the two roots: one factory builds both trees from the same
        // suppliers, so a shape drift would mean duplicated command logic.
        assertEquals(
                treeShape(dispatcher.getRoot().getChild(Git4McCommands.COMMAND_NAME)),
                treeShape(dispatcher.getRoot().getChild(Git4McCommands.ALIAS_NAME)));
    }

    @Test
    void aliasBareCommandOpensTheSameMenuAsGuiForPlayers() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        MinecraftServer server = mockServer();

        // Bare /g4m from a player source must open the main menu, exactly
        // like bare /git4mc and the explicit gui subcommand (task 20), and
        // must not fall back to help.
        ServerPlayer aliasPlayer = mockPlayer();
        CommandSourceStack aliasSource = playerSource(aliasPlayer, server);
        assertEquals(1, dispatcher.execute("g4m", aliasSource));
        verify(aliasPlayer, times(1)).openMenu(any(MenuProvider.class));

        ServerPlayer guiPlayer = mockPlayer();
        CommandSourceStack guiSource = playerSource(guiPlayer, server);
        assertEquals(1, dispatcher.execute("g4m gui", guiSource));
        verify(guiPlayer, times(1)).openMenu(any(MenuProvider.class));

        verify(aliasSource, never()).sendSystemMessage(any());
        verify(guiSource, never()).sendSystemMessage(any());
    }

    @Test
    void aliasBareCommandFromConsoleShowsHelpMentioningBothNames() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack console = consoleSource();

        // The alias root must not hit getPlayerOrException(): console gets help.
        assertEquals(1, dispatcher.execute("g4m", console));
        List<String> lines = sentText(console);
        assertTrue(lines.stream()
                .anyMatch(line -> line.contains("git4mc commands")), "expected help output");
        assertTrue(lines.stream()
                .anyMatch(line -> line.contains("g4m")), "help should mention the alias name");
        verify(console, never()).getPlayerOrException();
    }

    @Test
    void aliasHelpSubcommandSendsHelpForEverySource() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();

        CommandSourceStack console = consoleSource();
        assertEquals(1, dispatcher.execute("g4m help", console));
        assertTrue(sentText(console).stream()
                .anyMatch(line -> line.contains("git4mc commands")));

        // The help subcommand stays help-only for players too: no GUI.
        MinecraftServer server = mockServer();
        ServerPlayer player = mockPlayer();
        CommandSourceStack playerSource = playerSource(player, server);
        assertEquals(1, dispatcher.execute("g4m help", playerSource));
        assertTrue(sentText(playerSource).stream()
                .anyMatch(line -> line.contains("git4mc commands")));
        verify(player, never()).openMenu(any(MenuProvider.class));
    }

    @Test
    void aliasSubcommandsDispatchThroughTheSharedImplementation() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        MinecraftServer server = mockServer();
        CommandSourceStack console = consoleSource();
        when(console.getServer()).thenReturn(server);

        // Task 52: repositories is the single listing command under both
        // roots (the duplicate repos alias was removed); both spellings
        // reach the same service-backed logic as their /git4mc equivalent.
        assertEquals(1, dispatcher.execute("g4m repositories", console));
        assertEquals(1, dispatcher.execute("git4mc repositories", console));
        long aliasHits = sentText(console).stream()
                .filter(line -> line.contains("No git4mc repositories exist yet"))
                .count();
        assertEquals(2, aliasHits, "each invocation should list the empty repository set");
    }

    @Test
    void duplicateAliasesAreRemovedFromBothRoots() throws Exception {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack console = consoleSource();

        // Task 52: init, select, repositories, and active are the canonical
        // names. The duplicate create/use/repos/status literals are gone from
        // both roots: not registered, not suggested, and executing them
        // fails to parse.
        for (String removed : new String[] {"create", "use", "repos", "status"}) {
            assertNull(dispatcher.getRoot()
                            .getChild(Git4McCommands.COMMAND_NAME).getChild(removed),
                    "/git4mc " + removed + " must not be registered");
            assertNull(dispatcher.getRoot()
                            .getChild(Git4McCommands.ALIAS_NAME).getChild(removed),
                    "/g4m " + removed + " must not be registered");
            assertThrows(CommandSyntaxException.class,
                    () -> dispatcher.execute("git4mc " + removed, console));
            assertThrows(CommandSyntaxException.class,
                    () -> dispatcher.execute("g4m " + removed, console));
            assertFalse(suggestionTexts(dispatcher, "git4mc ", console).contains(removed),
                    removed + " must not be suggested under /git4mc");
            assertFalse(suggestionTexts(dispatcher, "g4m ", console).contains(removed),
                    removed + " must not be suggested under /g4m");
        }
        for (String canonical : new String[] {"init", "select", "repositories", "active"}) {
            assertNotNull(dispatcher.getRoot()
                    .getChild(Git4McCommands.COMMAND_NAME).getChild(canonical),
                    "/git4mc " + canonical + " must remain registered");
            assertNotNull(dispatcher.getRoot()
                    .getChild(Git4McCommands.ALIAS_NAME).getChild(canonical),
                    "/g4m " + canonical + " must remain registered");
            assertTrue(suggestionTexts(dispatcher, "git4mc ", console).contains(canonical),
                    canonical + " must remain suggested under /git4mc");
            assertTrue(suggestionTexts(dispatcher, "g4m ", console).contains(canonical),
                    canonical + " must remain suggested under /g4m");
        }

        // The help text advertises the canonical names only.
        CommandSourceStack helpSource = consoleSource();
        assertEquals(1, dispatcher.execute("git4mc help", helpSource));
        List<String> lines = sentText(helpSource);
        assertTrue(lines.stream().anyMatch(line ->
                line.equals("/git4mc init <repo>")), "help should list the canonical init line");
        assertTrue(lines.stream().anyMatch(line ->
                line.equals("/git4mc select <repo> | repositories | active")),
                "help should list the canonical select/repositories/active line");
        assertTrue(lines.stream().noneMatch(line ->
                line.contains("create <repo>") || line.contains("use <repo>")
                        || line.contains("| repos |") || line.contains("active | status")),
                "help must not advertise the removed duplicates");
    }

    @Test
    void aliasRequiresTheSameOperatorPermission() {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();

        // A source below the gamemaster permission is rejected at the alias
        // root and its subcommands before execution, like the canonical root.
        CommandSourceStack denied = mock(CommandSourceStack.class);
        when(denied.permissions()).thenReturn(PermissionSet.NO_PERMISSIONS);
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("g4m", denied));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("g4m gui", denied));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("g4m help", denied));
    }

    @Test
    void aliasTabCompletionMatchesTheCanonicalRoot() throws Exception {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack console = consoleSource();

        // Root-level and nested literal suggestions must be identical for
        // both names; the suggestion providers are shared method references.
        assertEquals(
                suggestionTexts(dispatcher, "git4mc ", console),
                suggestionTexts(dispatcher, "g4m ", console));
        assertFalse(suggestionTexts(dispatcher, "g4m ", console).isEmpty());
        assertEquals(
                suggestionTexts(dispatcher, "git4mc http ", console),
                suggestionTexts(dispatcher, "g4m http ", console));
    }

    @Test
    void menuSubcommandIsRemovedFromBothRoots() throws Exception {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack console = consoleSource();

        // Task 39: gui is the single GUI command. The duplicate menu
        // subcommand is gone from both roots: it is no longer registered,
        // no longer suggested, and executing it fails to parse.
        assertNull(dispatcher.getRoot().getChild(Git4McCommands.COMMAND_NAME).getChild("menu"),
                "/git4mc menu must not be registered");
        assertNull(dispatcher.getRoot().getChild(Git4McCommands.ALIAS_NAME).getChild("menu"),
                "/g4m menu must not be registered");
        assertNotNull(dispatcher.getRoot().getChild(Git4McCommands.COMMAND_NAME).getChild("gui"),
                "/git4mc gui must remain registered");
        assertNotNull(dispatcher.getRoot().getChild(Git4McCommands.ALIAS_NAME).getChild("gui"),
                "/g4m gui must remain registered");
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("git4mc menu", console));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("g4m menu", console));
        assertFalse(suggestionTexts(dispatcher, "git4mc ", console).contains("menu"),
                "menu must not be suggested under /git4mc");
        assertFalse(suggestionTexts(dispatcher, "g4m ", console).contains("menu"),
                "menu must not be suggested under /g4m");
    }

    @Test
    void historySubcommandIsRemovedFromBothRoots() throws Exception {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack console = consoleSource();

        // Task 37: log is the single commit-listing command. The duplicate
        // history subcommand is gone from both roots: it is no longer
        // registered, no longer suggested, and executing it fails to parse.
        assertNull(dispatcher.getRoot().getChild(Git4McCommands.COMMAND_NAME).getChild("history"),
                "/git4mc history must not be registered");
        assertNull(dispatcher.getRoot().getChild(Git4McCommands.ALIAS_NAME).getChild("history"),
                "/g4m history must not be registered");
        assertNotNull(dispatcher.getRoot().getChild(Git4McCommands.COMMAND_NAME).getChild("log"),
                "/git4mc log must remain registered");
        assertNotNull(dispatcher.getRoot().getChild(Git4McCommands.ALIAS_NAME).getChild("log"),
                "/g4m log must remain registered");
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("git4mc history", console));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("g4m history", console));
        assertFalse(suggestionTexts(dispatcher, "git4mc ", console).contains("history"),
                "history must not be suggested under /git4mc");
        assertFalse(suggestionTexts(dispatcher, "g4m ", console).contains("history"),
                "history must not be suggested under /g4m");
        assertTrue(suggestionTexts(dispatcher, "git4mc ", console).contains("log"),
                "log must remain suggested under /git4mc");
        assertTrue(suggestionTexts(dispatcher, "g4m ", console).contains("log"),
                "log must remain suggested under /g4m");

        // The help text lists log on the commit line and no longer
        // advertises history anywhere.
        CommandSourceStack helpSource = consoleSource();
        assertEquals(1, dispatcher.execute("git4mc help", helpSource));
        List<String> lines = sentText(helpSource);
        assertTrue(lines.stream()
                .anyMatch(line -> line.equals("/git4mc commit [message...] | log")),
                "help should list the commit line with log and without history");
        assertTrue(lines.stream().noneMatch(line -> line.contains("history")),
                "help must not mention history");
    }

    /** Registers the real tree (both roots) with a block-registry stand-in context. */
    private CommandDispatcher<CommandSourceStack> registerCommands() {
        CommandBuildContext buildContext = mock(CommandBuildContext.class);
        when(buildContext.lookupOrThrow(Registries.BLOCK))
                .thenReturn(mock(HolderLookup.RegistryLookup.class));
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        Git4McCommands.register(dispatcher, buildContext);
        return dispatcher;
    }

    /**
     * Flattens the subtree below a root node into sorted, space-separated
     * paths of node names. The root's own name is excluded so the two root
     * names themselves do not affect the comparison.
     */
    private static List<String> treeShape(CommandNode<CommandSourceStack> root) {
        List<String> paths = new ArrayList<>();
        for (CommandNode<CommandSourceStack> child : root.getChildren()) {
            collectPaths(child, "", paths);
        }
        paths.sort(java.util.Comparator.naturalOrder());
        return paths;
    }

    private static void collectPaths(
            CommandNode<CommandSourceStack> node, String prefix, List<String> paths
    ) {
        String path = prefix.isEmpty() ? node.getName() : prefix + " " + node.getName();
        paths.add(path);
        for (CommandNode<CommandSourceStack> child : node.getChildren()) {
            collectPaths(child, path, paths);
        }
    }

    private static Set<String> suggestionTexts(
            CommandDispatcher<CommandSourceStack> dispatcher, String input, CommandSourceStack source
    ) {
        ParseResults<CommandSourceStack> parse = dispatcher.parse(input, source);
        assertTrue(parse.getExceptions().isEmpty(), () -> input + " should parse");
        Suggestions suggestions = dispatcher.getCompletionSuggestions(parse).join();
        return suggestions.getList().stream().map(Suggestion::getText).collect(Collectors.toSet());
    }

    private MinecraftServer mockServer() {
        MinecraftServer server = mock(MinecraftServer.class);
        when(server.getWorldPath(LevelResource.DATA)).thenReturn(tempDir);
        servers.add(server);
        return server;
    }

    private ServerPlayer mockPlayer() {
        ServerPlayer player = mock(ServerPlayer.class);
        when(player.permissions()).thenReturn(PermissionSet.ALL_PERMISSIONS);
        // Task 29: the per-player main-menu routing reads the player's UUID
        // from the runtime selection store, like every real ServerPlayer.
        when(player.getUUID()).thenReturn(
                UUID.nameUUIDFromBytes("alias-test-player".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        return player;
    }

    private CommandSourceStack playerSource(
            ServerPlayer player, MinecraftServer server
    ) throws CommandSyntaxException {
        CommandSourceStack source = mock(CommandSourceStack.class);
        when(source.permissions()).thenReturn(PermissionSet.ALL_PERMISSIONS);
        when(source.isPlayer()).thenReturn(true);
        when(source.getEntity()).thenReturn(player);
        when(source.getPlayerOrException()).thenReturn(player);
        when(source.getServer()).thenReturn(server);
        return source;
    }

    private CommandSourceStack consoleSource() {
        CommandSourceStack source = mock(CommandSourceStack.class);
        when(source.permissions()).thenReturn(PermissionSet.ALL_PERMISSIONS);
        // isPlayer() stays false and getEntity() stays null, like the console.
        return source;
    }

    private static List<String> sentText(CommandSourceStack source) {
        ArgumentCaptor<Component> captor = ArgumentCaptor.forClass(Component.class);
        verify(source, atLeastOnce()).sendSystemMessage(captor.capture());
        return captor.getAllValues().stream().map(Component::getString).toList();
    }
}
