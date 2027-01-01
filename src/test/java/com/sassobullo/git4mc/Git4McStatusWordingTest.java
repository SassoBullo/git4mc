package com.sassobullo.git4mc;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.sassobullo.git4mc.repo.StatusInfo;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Task 36 (GitHub issue #8): the status wording. An unchanged workspace must
 * say "nothing to commit" (the git phrasing the user asked for), and a dirty
 * one must list the changed paths and point at {@code /git4mc commit}. The
 * command and the GUI status path share the wording.
 *
 * <p>Mock strategy: mirrors {@link Git4McCommitPromptTest} — a mocked service
 * injected into the command service map, the real brigadier dispatcher, and
 * the private {@code Git4McGui.sendStatus} invoked directly (the exact
 * method the menu action runs).</p>
 */
class Git4McStatusWordingTest {
    private static final String REPOSITORY = "demo";
    private static final UUID PLAYER_UUID =
            UUID.fromString("31b1c9d0-0000-4000-8000-000000000036");
    private static final StatusInfo CLEAN = new StatusInfo(
            true, Set.of(), Set.of(), Set.of(), Set.of(),
            Set.of(), Set.of(), Set.of(), Set.of());
    private static final StatusInfo DIRTY = new StatusInfo(
            false, Set.of(), Set.of("build.snapshot"), Set.of(), Set.of(),
            Set.of(), Set.of(), Set.of(), Set.of());

    private MinecraftServer server;
    private ServerPlayer player;
    private Git4McService service;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach
    void setUp() throws Exception {
        server = mock(MinecraftServer.class);
        service = mock(Git4McService.class);
        // The command path resolves its service from the static server map,
        // so inject the mock there for the duration of the test; the
        // tearDown close() removes it again.
        injectService(server, service);

        player = mock(ServerPlayer.class);
        when(player.permissions()).thenReturn(PermissionSet.ALL_PERMISSIONS);
        when(player.getUUID()).thenReturn(PLAYER_UUID);
        // The mocked player stands in no dimension, so the runtime selection
        // provides the repository (task 29 routing).
        PlayerSelectionSync.selection().select(PLAYER_UUID, REPOSITORY);
    }

    @AfterEach
    void tearDown() {
        PlayerSelectionSync.selection().clear(PLAYER_UUID);
        Git4McCommands.close(server);
    }

    @Test
    void cleanWorkspaceCommandSaysNothingToCommit() throws CommandSyntaxException {
        when(service.status(REPOSITORY)).thenReturn(CLEAN);
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack source = playerSource(player, server);

        assertEquals(1, dispatcher.execute("git4mc active", source));

        assertTrue(messages(source).stream().anyMatch(line ->
                        line.contains("nothing to commit")),
                "expected the clean-workspace wording");
        assertTrue(messages(source).stream().noneMatch(line ->
                        line.contains("working tree clean")),
                "the old wording must be gone");
    }

    @Test
    void dirtyWorkspaceCommandListsPathsAndPromptsCommit() throws CommandSyntaxException {
        when(service.status(REPOSITORY)).thenReturn(DIRTY);
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack source = playerSource(player, server);

        assertEquals(1, dispatcher.execute("git4mc active", source));

        assertTrue(messages(source).stream().anyMatch(line ->
                        line.contains("uncommitted changes: build.snapshot")
                                && line.contains("/git4mc commit")),
                "expected the changed paths plus the commit prompt");
    }

    @Test
    void cleanWorkspaceGuiSaysNothingToCommit() throws Exception {
        when(service.status(REPOSITORY)).thenReturn(CLEAN);

        invokeSendStatus();

        assertTrue(sentText(player).stream().anyMatch(line ->
                        line.contains("Nothing to commit")),
                "expected the GUI clean-workspace wording");
    }

    @Test
    void dirtyWorkspaceGuiListsPathsAndPromptsCommit() throws Exception {
        when(service.status(REPOSITORY)).thenReturn(DIRTY);

        invokeSendStatus();

        assertTrue(sentText(player).stream().anyMatch(line ->
                        line.contains("Uncommitted changes: build.snapshot")
                                && line.contains("/git4mc commit")),
                "expected the GUI changed paths plus the commit prompt");
    }

    /** Invokes the private {@code Git4McGui.sendStatus} the menu action runs. */
    private void invokeSendStatus() throws Exception {
        Method sendStatus = Git4McGui.class.getDeclaredMethod(
                "sendStatus", ServerPlayer.class, Git4McService.class, String.class);
        sendStatus.setAccessible(true);
        sendStatus.invoke(null, player, service, REPOSITORY);
    }

    /** Puts the mocked service into the command service map for this server. */
    @SuppressWarnings("unchecked")
    private static void injectService(MinecraftServer server, Git4McService service) {
        try {
            Field field = Git4McCommands.class.getDeclaredField("SERVICES");
            field.setAccessible(true);
            Map<MinecraftServer, Git4McService> services =
                    (Map<MinecraftServer, Git4McService>) field.get(null);
            services.put(server, service);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("Could not inject the mocked service", e);
        }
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

    private static List<String> messages(CommandSourceStack source) {
        ArgumentCaptor<Component> captor = ArgumentCaptor.forClass(Component.class);
        verify(source, atLeastOnce()).sendSystemMessage(captor.capture());
        return captor.getAllValues().stream().map(Component::getString).toList();
    }

    private static List<String> sentText(ServerPlayer player) {
        ArgumentCaptor<Component> captor = ArgumentCaptor.forClass(Component.class);
        verify(player, atLeastOnce()).sendSystemMessage(captor.capture());
        return captor.getAllValues().stream().map(Component::getString).toList();
    }
}
