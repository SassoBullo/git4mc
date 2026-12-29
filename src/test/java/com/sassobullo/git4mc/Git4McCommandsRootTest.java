package com.sassobullo.git4mc;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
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
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
 * Task 20: the bare {@code /git4mc} root command must open the same main
 * menu as {@code /git4mc gui} for players, while console and other
 * non-player sources keep receiving the command help instead of a
 * player-only exception.
 *
 * <p>The test registers the real command tree against a mocked
 * {@link CommandBuildContext} and mocked command sources, following the
 * mocked-server pattern of {@code SchematicExportServiceTest}: the service
 * layer only touches the filesystem below a {@code @TempDir} save path, and
 * opening a menu is observed as one {@code ServerPlayer.openMenu} call.
 * Client-side menu rendering remains real-client verification.</p>
 */
class Git4McCommandsRootTest {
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
    void bareCommandOpensTheSameMenuAsGuiForPlayers() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        MinecraftServer server = mockServer();

        // Bare /git4mc from a player source must open the main menu ...
        ServerPlayer barePlayer = mockPlayer();
        CommandSourceStack bareSource = playerSource(barePlayer, server);
        assertEquals(1, dispatcher.execute("git4mc", bareSource));
        verify(barePlayer, times(1)).openMenu(any(MenuProvider.class));

        // ... exactly like the explicit gui subcommand, through the same
        // Git4McGui.openMainMenu path, and neither may fall back to help.
        ServerPlayer guiPlayer = mockPlayer();
        CommandSourceStack guiSource = playerSource(guiPlayer, server);
        assertEquals(1, dispatcher.execute("git4mc gui", guiSource));
        verify(guiPlayer, times(1)).openMenu(any(MenuProvider.class));
        verify(bareSource, never()).sendSystemMessage(any());
        verify(guiSource, never()).sendSystemMessage(any());
    }

    @Test
    void bareCommandFromConsoleShowsHelpWithoutThrowing() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack console = consoleSource();

        // The console must not hit getPlayerOrException(): it gets help.
        assertEquals(1, dispatcher.execute("git4mc", console));
        assertTrue(sentText(console).stream()
                .anyMatch(line -> line.contains("git4mc commands")), "expected help output");
        verify(console, never()).getPlayerOrException();
    }

    @Test
    void helpSubcommandStillSendsHelpForEverySource() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();

        CommandSourceStack console = consoleSource();
        assertEquals(1, dispatcher.execute("git4mc help", console));
        assertTrue(sentText(console).stream()
                .anyMatch(line -> line.contains("git4mc commands")));

        // /git4mc help stays unchanged for players too: help text only,
        // no GUI opened by the help subcommand.
        MinecraftServer server = mockServer();
        ServerPlayer player = mockPlayer();
        CommandSourceStack playerSource = playerSource(player, server);
        assertEquals(1, dispatcher.execute("git4mc help", playerSource));
        assertTrue(sentText(playerSource).stream()
                .anyMatch(line -> line.contains("git4mc commands")));
        verify(player, never()).openMenu(any(MenuProvider.class));
    }

    @Test
    void rootCommandStillRequiresOperatorPermission() {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();

        // A source below the gamemaster permission cannot run the root
        // command or its subcommands: the unchanged root requirement
        // rejects them before execution.
        CommandSourceStack denied = mock(CommandSourceStack.class);
        when(denied.permissions()).thenReturn(PermissionSet.NO_PERMISSIONS);
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("git4mc", denied));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("git4mc gui", denied));

        // The shared permission gate used by menus and prompts is unchanged.
        ServerPlayer operator = mockPlayer();
        assertTrue(Git4McCommands.canUse(operator));
        ServerPlayer nonOperator = mock(ServerPlayer.class);
        when(nonOperator.permissions()).thenReturn(PermissionSet.NO_PERMISSIONS);
        assertFalse(Git4McCommands.canUse(nonOperator));
    }

    /** Registers the real git4mc tree with a block-registry stand-in context. */
    private CommandDispatcher<CommandSourceStack> registerCommands() {
        CommandBuildContext buildContext = mock(CommandBuildContext.class);
        when(buildContext.lookupOrThrow(Registries.BLOCK))
                .thenReturn(mock(HolderLookup.RegistryLookup.class));
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        Git4McCommands.register(dispatcher, buildContext);
        return dispatcher;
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
                UUID.nameUUIDFromBytes("root-test-player".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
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
