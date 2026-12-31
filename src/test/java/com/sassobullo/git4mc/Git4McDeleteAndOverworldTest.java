package com.sassobullo.git4mc;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.sassobullo.git4mc.repo.RepoException;
import com.sassobullo.git4mc.repo.RepoManager;
import com.sassobullo.git4mc.workspace.WorkspaceManager;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Task 38 (GitHub issue #10): the operator-gated repository delete and the
 * user-facing overworld exit.  The delete is irreversible, so both entry
 * points demand an explicit confirmation: a player types the repository's
 * exact name in chat ({@link Git4McTextInput}), while a non-player source —
 * which has no chat prompt — must use the literal
 * {@code /git4mc delete confirm <repo>} form.  A wrong or blank answer never
 * deletes; {@code -} / {@code cancel} aborts through the shared prompt
 * state machine.  The bare {@code delete} resolves the repository through
 * the task 29 player resolution (dimension, then runtime selection).  The
 * {@code overworld} command and the workspace-menu slot delegate to the
 * task 28 {@code teleportToDefaultDestination} for the requesting player
 * only.
 *
 * <p>Mock strategy follows {@code Git4McCommitPromptTest}: the service layer
 * is mocked and injected into the command service map, the command tests
 * drive the real dispatcher and the real {@link Git4McTextInput} state
 * machine with a mocked player, and the GUI test invokes the private
 * {@code Git4McGui.promptDelete} — the exact method the "Delete repository"
 * menu action runs — because reaching it through a chest click requires a
 * real client.  The {@code /g4m} alias shares the one command tree, so the
 * alias dispatch is verified through the same tree.</p>
 */
class Git4McDeleteAndOverworldTest {
    private static final String REPOSITORY = "demo";
    private static final UUID PLAYER_UUID =
            UUID.fromString("38b1c9d0-0000-4000-8000-000000000038");

    private MinecraftServer server;
    private ServerPlayer player;
    private Git4McService service;
    private WorkspaceManager workspaces;
    private RepoManager repoManager;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        bindRepositoryListComponents();
    }

    /**
     * Binds empty data-component prototypes for every item the driven menus
     * render, mirroring {@code Git4McGuiBlockIgnoreTest}: the repository list
     * reopens after a successful delete, and its entries plus the page
     * navigation are the only item stacks the GUI test materializes.
     */
    private static void bindRepositoryListComponents() {
        Set<Item> menuItems = Set.of(
                Items.WRITABLE_BOOK, Items.ARROW, Items.BARRIER);
        BuiltInRegistries.ITEM.listElements()
                .filter(reference -> menuItems.contains(reference.value()))
                .forEach(reference -> reference.bindComponents(DataComponentMap.EMPTY));
    }

    @BeforeEach
    void setUp() {
        server = mock(MinecraftServer.class);
        service = mock(Git4McService.class);
        workspaces = mock(WorkspaceManager.class);
        repoManager = mock(RepoManager.class);
        when(service.workspaceManager()).thenReturn(workspaces);
        when(service.repositories()).thenReturn(repoManager);
        injectService(server, service);

        player = mock(ServerPlayer.class);
        when(player.permissions()).thenReturn(PermissionSet.ALL_PERMISSIONS);
        when(player.getUUID()).thenReturn(PLAYER_UUID);
        when(player.getName()).thenReturn(Component.literal("Steve"));
        // The bare delete prompt resolves the repository through the task 29
        // player resolution: the mocked player stands in no dimension, so the
        // runtime selection provides the repository.
        PlayerSelectionSync.selection().select(PLAYER_UUID, REPOSITORY);
    }

    @AfterEach
    void tearDown() {
        Git4McTextInput.clear();
        PlayerSelectionSync.selection().clear(PLAYER_UUID);
        Git4McCommands.close(server);
    }

    // --- command: the delete confirmation contract ---------------------------

    @Test
    void commandDeleteRequiresTheExactNameToConfirm() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        assertEquals(1, dispatcher.execute("git4mc delete", playerSource(player, server)));
        assertTrue(Git4McTextInput.isPending(player));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Type '" + REPOSITORY + "' to permanently delete repository '"
                        + REPOSITORY + "'")), "the prompt must name the repository");

        // A wrong name deletes nothing and says so; the prompt is consumed,
        // so the operator must run the command again to retry.
        assertFalse(allowChat("Demo"));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("did not match '" + REPOSITORY + "'; nothing was deleted.")));
        verify(service, never()).deleteRepository(anyString());
        assertFalse(Git4McTextInput.isPending(player));

        // The exact name confirms: the service delete runs and the success
        // message reports what was removed.
        assertEquals(1, dispatcher.execute("git4mc delete", playerSource(player, server)));
        assertFalse(allowChat(REPOSITORY));
        verify(service).deleteRepository(REPOSITORY);
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Deleted repository '" + REPOSITORY + "'")));
    }

    @Test
    void commandDeleteWithAnExplicitArgumentConfirmsThatRepository()
            throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        // The explicit argument wins over the runtime selection: the prompt
        // asks for 'other', and only 'other' confirms it.
        assertEquals(1, dispatcher.execute("git4mc delete other", playerSource(player, server)));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Type 'other' to permanently delete repository 'other'")));
        // A name that matches neither the argument nor the selection deletes
        // nothing.
        assertFalse(allowChat(REPOSITORY));
        verify(service, never()).deleteRepository(anyString());

        assertEquals(1, dispatcher.execute("git4mc delete other", playerSource(player, server)));
        assertFalse(allowChat("other"));
        verify(service).deleteRepository("other");
    }

    @Test
    void commandDeleteBlankAnswerRePromptsAndCancelAborts() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        assertEquals(1, dispatcher.execute("git4mc delete", playerSource(player, server)));

        // A blank answer re-prompts (the pending state survives) instead of
        // consuming the confirmation.
        assertFalse(allowChat("   "));
        assertTrue(Git4McTextInput.isPending(player));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Please enter a non-empty answer")));

        // '-' cancels the pending prompt: nothing is deleted.  The hidden
        // 'cancel' token behaves identically.
        assertFalse(allowChat("-"));
        assertTrue(sentText(player).contains("git4mc input cancelled."));
        assertFalse(Git4McTextInput.isPending(player));
        verify(service, never()).deleteRepository(anyString());
    }

    @Test
    void commandDeleteDoesNotPromptForAMissingRepository() throws CommandSyntaxException {
        when(repoManager.openRepository("ghost"))
                .thenThrow(new RepoException("Repository does not exist: ghost"));
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack source = playerSource(player, server);

        // The existence check runs before the prompt: a name that cannot be
        // deleted never asks for a confirmation.
        assertEquals(0, dispatcher.execute("git4mc delete ghost", source));
        assertFalse(Git4McTextInput.isPending(player));
        verify(service, never()).deleteRepository(anyString());
        assertTrue(failedText(source).stream().anyMatch(line ->
                line.contains("Repository does not exist: ghost")));
    }

    // --- command: the non-player confirm form --------------------------------

    @Test
    void consoleDeleteWithoutTheConfirmFormIsRejected() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack console = consoleSource(server);

        // A console source has no chat prompt: even with an explicit
        // repository it is pointed at the confirm form and deletes nothing.
        assertEquals(1, dispatcher.execute("git4mc delete", console));
        assertEquals(1, dispatcher.execute("git4mc delete " + REPOSITORY, console));
        assertTrue(failedText(console).stream().filter(line ->
                        line.contains("Specify a repository to delete")).count() == 2);
        verify(service, never()).deleteRepository(anyString());
    }

    @Test
    void consoleConfirmFormDeletesWithoutAChatPrompt() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack console = consoleSource(server);

        // The literal confirm form is the only form that deletes for a
        // non-player source: no prompt, direct service delete, success report.
        assertEquals(1, dispatcher.execute(
                "git4mc delete confirm " + REPOSITORY, console));
        verify(service).deleteRepository(REPOSITORY);
        assertTrue(sentText(console).stream().anyMatch(line ->
                line.contains("Deleted repository '" + REPOSITORY + "'")));
    }

    // --- command: the overworld exit ------------------------------------------

    @Test
    void overworldCommandSendsThePlayerHome() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack source = playerSource(player, server);
        assertEquals(1, dispatcher.execute("git4mc overworld", source));

        // The task 28 per-player destination for the requesting player only;
        // the success report goes to the command source like every other
        // inline command result.
        verify(service).teleportToDefaultDestination(player);
        assertTrue(sentText(source).stream().anyMatch(line ->
                line.contains("Returned to the overworld")));
    }

    // --- GUI: the workspace-menu delete action ---------------------------------

    @Test
    void guiDeleteRequiresTheExactNameAndReopensTheList() throws Exception {
        invokePromptDelete();
        assertTrue(Git4McTextInput.isPending(player));

        // A wrong name deletes nothing; the menu action is consumed like the
        // command flow.
        assertFalse(allowChat("not-the-name"));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("did not match '" + REPOSITORY + "'; nothing was deleted.")));
        verify(service, never()).deleteRepository(anyString());

        // The exact name confirms: the delete runs and the repository list
        // reopens (the workspace menu of a deleted repository would fail).
        invokePromptDelete();
        assertFalse(allowChat(REPOSITORY));
        verify(service).deleteRepository(REPOSITORY);
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Deleted repository '" + REPOSITORY + "'")));
        verify(player, atLeastOnce()).openMenu(any(MenuProvider.class));
    }

    // --- alias: both roots share the delete and overworld subtree -------------

    @Test
    void aliasRootsExposeDeleteAndOverworldAndDispatchThroughOneTree()
            throws CommandSyntaxException, NoSuchFieldException, IllegalAccessException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();

        // The shape-parity test in Git4McCommandsAliasTest already compares
        // the full trees; lock the task 38 nodes explicitly on both roots.
        assertNotNull(dispatcher.getRoot().getChild(Git4McCommands.COMMAND_NAME)
                .getChild("delete"), "/git4mc delete must be registered");
        assertNotNull(dispatcher.getRoot().getChild(Git4McCommands.ALIAS_NAME)
                .getChild("delete"), "/g4m delete must be registered");
        assertNotNull(dispatcher.getRoot().getChild(Git4McCommands.COMMAND_NAME)
                .getChild("overworld"), "/git4mc overworld must be registered");
        assertNotNull(dispatcher.getRoot().getChild(Git4McCommands.ALIAS_NAME)
                .getChild("overworld"), "/g4m overworld must be registered");

        // The alias dispatches the confirm form and the overworld exit
        // through the shared implementation.
        CommandSourceStack console = consoleSource(server);
        assertEquals(1, dispatcher.execute("g4m delete confirm " + REPOSITORY, console));
        verify(service).deleteRepository(REPOSITORY);

        assertEquals(1, dispatcher.execute("g4m overworld", playerSource(player, server)));
        verify(service).teleportToDefaultDestination(player);
    }

    // --- helpers ---------------------------------------------------------------

    /** Invokes the private {@code Git4McGui.promptDelete} the menu action runs. */
    private void invokePromptDelete() throws Exception {
        Method promptDelete = Git4McGui.class.getDeclaredMethod(
                "promptDelete", ServerPlayer.class, Git4McService.class,
                CommandBuildContext.class, String.class);
        promptDelete.setAccessible(true);
        promptDelete.invoke(null, player, service, mock(CommandBuildContext.class), REPOSITORY);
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

    /** A console-style source: no player entity, the confirm form only. */
    private CommandSourceStack consoleSource(MinecraftServer server)
            throws CommandSyntaxException {
        CommandSourceStack source = mock(CommandSourceStack.class);
        when(source.permissions()).thenReturn(PermissionSet.ALL_PERMISSIONS);
        when(source.isPlayer()).thenReturn(false);
        when(source.getEntity()).thenReturn(null);
        when(source.getServer()).thenReturn(server);
        return source;
    }

    private boolean allowChat(String text) {
        return Git4McTextInput.allowChat(
                PlayerChatMessage.unsigned(PLAYER_UUID, text), player, null);
    }

    private static List<String> sentText(ServerPlayer player) {
        org.mockito.ArgumentCaptor<Component> captor =
                org.mockito.ArgumentCaptor.forClass(Component.class);
        verify(player, atLeastOnce()).sendSystemMessage(captor.capture());
        return captor.getAllValues().stream().map(Component::getString).toList();
    }

    private static List<String> sentText(CommandSourceStack source) {
        org.mockito.ArgumentCaptor<Component> captor =
                org.mockito.ArgumentCaptor.forClass(Component.class);
        verify(source, atLeastOnce()).sendSystemMessage(captor.capture());
        return captor.getAllValues().stream().map(Component::getString).toList();
    }

    private static List<String> failedText(CommandSourceStack source) {
        org.mockito.ArgumentCaptor<Component> captor =
                org.mockito.ArgumentCaptor.forClass(Component.class);
        verify(source, atLeastOnce()).sendFailure(captor.capture());
        return captor.getAllValues().stream().map(Component::getString).toList();
    }
}
