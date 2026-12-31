package com.sassobullo.git4mc;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.sassobullo.git4mc.repo.CommitInfo;
import com.sassobullo.git4mc.repo.RepoManager;
import com.sassobullo.git4mc.workspace.WorkspaceManager;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.MenuProvider;
import org.eclipse.jgit.lib.PersonIdent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Task 31: a commit can carry a description (body) in addition to its short
 * subject. The bare {@code commit} command and the GUI commit action mirror
 * the release flow (name &rarr; notes): they prompt for the subject first,
 * then for an optional description. {@code none} (case-insensitive) means no
 * description; the stored message is the subject plus a blank line plus the
 * description, so the subject stays the first line shown by {@code log}.
 * {@code -} / {@code cancel} at the description prompt aborts the whole
 * commit (the subject is discarded, nothing is committed), mirroring the
 * release-notes prompt. The inline {@code commit <message>} form stays
 * subject-only.
 *
 * <p>Task 32 adds the author checks: a player-source commit records the
 * player identity (display name plus a stable {@code <uuid>@git4mc.local}
 * email) as author and committer, while a console commit defers to the
 * server identity.</p>
 *
 * <p>Mock strategy: committing captures the workspace, which needs a real
 * loaded world, so these tests drive the prompt/composition logic against a
 * mocked service (the {@code Git4McLogHeadMarkerTest} pattern) injected into
 * the command service map; the command tests still use the real dispatcher
 * and the real {@link Git4McTextInput} prompt state machine with a mocked
 * player, and the GUI test invokes the private {@code Git4McGui.promptCommit}
 * — the exact method the "Commit workspace" menu action runs — because
 * reaching it through a chest click requires a real client.</p>
 */
class Git4McCommitPromptTest {
    private static final String REPOSITORY = "demo";
    private static final UUID PLAYER_UUID =
            UUID.fromString("31b1c9d0-0000-4000-8000-000000000031");
    private static final String COMMIT_ID =
            "3333333333333333333333333333333333333333";
    private static final byte[] SNAPSHOT = {1, 2, 3};

    private MinecraftServer server;
    private ServerPlayer player;
    private Git4McService service;
    private WorkspaceManager workspaces;
    private RepoManager repoManager;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach
    void setUp() throws Exception {
        server = mock(MinecraftServer.class);
        service = mock(Git4McService.class);
        workspaces = mock(WorkspaceManager.class);
        repoManager = mock(RepoManager.class);
        when(service.workspaceManager()).thenReturn(workspaces);
        when(service.repositories()).thenReturn(repoManager);
        when(workspaces.captureWorkspace(REPOSITORY)).thenReturn(SNAPSHOT);
        // Record the composed message: the commit callback echoes the exact
        // message handed to commitSnapshot back as the commit id/message.
        // Task 32: the fourth argument is the acting PersonIdent (player
        // identity, or null for the server identity on console commits).
        when(repoManager.commitSnapshot(eq(REPOSITORY), anyString(), any(), any()))
                .thenAnswer(invocation -> new CommitInfo(
                        COMMIT_ID, invocation.getArgument(1), "git4mc", Instant.EPOCH));
        // The command path resolves its service from the static server map,
        // so inject the mock there for the duration of the test; the
        // tearDown close() removes it again.
        injectService(server, service);

        player = mock(ServerPlayer.class);
        when(player.permissions()).thenReturn(PermissionSet.ALL_PERMISSIONS);
        when(player.getUUID()).thenReturn(PLAYER_UUID);
        // Task 32: player commits record the player identity built from the
        // display name and UUID; the prompt/callback flows read the name.
        when(player.getName()).thenReturn(Component.literal("Steve"));
        // Task 32: console commits resolve the server-global active
        // repository through the workspace manager.
        when(workspaces.requireActiveRepository()).thenReturn(REPOSITORY);
        // Task 29: the command commit prompt resolves the player's own
        // repository (dimension or selection); the mocked player stands in
        // no dimension, so the runtime selection provides the repository.
        PlayerSelectionSync.selection().select(PLAYER_UUID, REPOSITORY);
    }

    @AfterEach
    void tearDown() {
        Git4McTextInput.clear();
        PlayerSelectionSync.selection().clear(PLAYER_UUID);
        Git4McCommands.close(server);
    }

    @Test
    void commandCommitPromptComposesSubjectAndDescription() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        assertEquals(1, dispatcher.execute("git4mc commit", playerSource(player, server)));
        assertTrue(Git4McTextInput.isPending(player));

        // The subject answer starts the description prompt (task 31), which
        // advertises the 'none' sentinel like the release-notes prompt.
        assertFalse(allowChat("Add a farm"));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.equals("Commit description ('none' for no description)")));

        assertFalse(allowChat("Built it near the spawn village"));
        assertFalse(Git4McTextInput.isPending(player));
        verify(workspaces).captureWorkspace(REPOSITORY);
        verify(repoManager).commitSnapshot(
                eq(REPOSITORY), eq("Add a farm\n\nBuilt it near the spawn village"), any(), any());
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Committed " + shortId(COMMIT_ID) + " in '" + REPOSITORY + "'.")));
    }

    @Test
    void commandCommitPromptNoneMeansSubjectOnly() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        assertEquals(1, dispatcher.execute("git4mc commit", playerSource(player, server)));

        assertFalse(allowChat("Only a subject"));
        assertFalse(allowChat("none"));
        assertFalse(Git4McTextInput.isPending(player));
        verify(repoManager).commitSnapshot(eq(REPOSITORY), eq("Only a subject"), any(), any());
    }

    @Test
    void commandCommitPromptCancelAtDescriptionAbortsTheWholeCommit()
            throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        assertEquals(1, dispatcher.execute("git4mc commit", playerSource(player, server)));

        assertFalse(allowChat("Subject that will be discarded"));
        // '-' cancels the pending prompt (Git4McTextInput consumes it before
        // the callback): the whole commit is aborted — subject included,
        // mirroring the release flow. The 'cancel' token behaves identically.
        assertFalse(allowChat("-"));
        assertTrue(sentText(player).contains("git4mc input cancelled."));
        assertFalse(Git4McTextInput.isPending(player));
        verify(workspaces, never()).captureWorkspace(anyString());
        verify(repoManager, never()).commitSnapshot(anyString(), anyString(), any(), any());
        assertTrue(sentText(player).stream().noneMatch(line -> line.contains("Committed ")));
    }

    @Test
    void inlineCommitMessageStaysSubjectOnly() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack source = playerSource(player, server);
        // Brigadier's greedy-string argument consumes the single separator
        // space and keeps the rest verbatim.
        assertEquals(1, dispatcher.execute(
                "git4mc commit inline subject text", source));

        // No prompt at all: the inline form never asks for a description.
        assertFalse(Git4McTextInput.isPending(player));
        verify(repoManager).commitSnapshot(eq(REPOSITORY), eq("inline subject text"), any(), any());
        // The inline success message goes to the command source (the prompt
        // flow messages the player directly instead).
        ArgumentCaptor<Component> captor = ArgumentCaptor.forClass(Component.class);
        verify(source, atLeastOnce()).sendSystemMessage(captor.capture());
        assertTrue(captor.getAllValues().stream()
                        .map(Component::getString)
                        .anyMatch(line -> line.contains("Committed " + shortId(COMMIT_ID))),
                "expected an inline commit success message");
    }

    @Test
    void guiCommitPromptComposesSubjectAndDescription() throws Exception {
        invokePromptCommit();
        assertTrue(Git4McTextInput.isPending(player));

        assertFalse(allowChat("gui subject"));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.equals("Commit description ('none' for no description)")));

        // The GUI path accepts the sentinel case-insensitively like the
        // command path; an ordinary answer composes subject + blank line + body.
        assertFalse(allowChat("gui description"));
        assertFalse(Git4McTextInput.isPending(player));
        verify(repoManager).commitSnapshot(
                eq(REPOSITORY), eq("gui subject\n\ngui description"), any(), any());
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Committed " + shortId(COMMIT_ID) + " in '" + REPOSITORY + "'.")));
        // The GUI flow reopens the workspace menu after committing.
        verify(player, atLeastOnce()).openMenu(any(MenuProvider.class));
    }

    @Test
    void guiCommitPromptNoneMeansSubjectOnly() throws Exception {
        invokePromptCommit();

        assertFalse(allowChat("gui subject only"));
        assertFalse(allowChat("NONE"));
        assertFalse(Git4McTextInput.isPending(player));
        verify(repoManager).commitSnapshot(eq(REPOSITORY), eq("gui subject only"), any(), any());
    }

    @Test
    void playerCommitRecordsThePlayerAsAuthor() throws CommandSyntaxException {
        // Task 32: a player-source commit hands the player identity to
        // commitSnapshot — display name plus the stable
        // <uuid>@git4mc.local email — for author AND committer.
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        assertEquals(1, dispatcher.execute(
                "git4mc commit inline by player", playerSource(player, server)));

        ArgumentCaptor<PersonIdent> identity = ArgumentCaptor.forClass(PersonIdent.class);
        verify(repoManager).commitSnapshot(
                eq(REPOSITORY), eq("inline by player"), any(), identity.capture());
        assertEquals("Steve", identity.getValue().getName());
        assertEquals(PLAYER_UUID + "@git4mc.local", identity.getValue().getEmailAddress());
    }

    @Test
    void consoleCommitUsesTheServerIdentity() throws CommandSyntaxException {
        // Task 32: a console (non-player) commit passes a null identity so
        // SnapshotStore records the documented server identity (git config
        // with the git4mc fallback), never a player.
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        assertEquals(1, dispatcher.execute(
                "git4mc commit console inline commit", consoleSource(server)));

        ArgumentCaptor<PersonIdent> identity = ArgumentCaptor.forClass(PersonIdent.class);
        verify(repoManager).commitSnapshot(
                eq(REPOSITORY), eq("console inline commit"), any(), identity.capture());
        assertNull(identity.getValue(),
                "console commits must defer to the server identity, not a player identity");
    }

    @Test
    void guiCommitRecordsThePlayerAsAuthor() throws Exception {
        invokePromptCommit();

        assertFalse(allowChat("gui author subject"));
        assertFalse(allowChat("none"));
        ArgumentCaptor<PersonIdent> identity = ArgumentCaptor.forClass(PersonIdent.class);
        verify(repoManager).commitSnapshot(
                eq(REPOSITORY), eq("gui author subject"), any(), identity.capture());
        assertEquals("Steve", identity.getValue().getName());
        assertEquals(PLAYER_UUID + "@git4mc.local", identity.getValue().getEmailAddress());
    }

    @Test
    void composeCommitMessageHandlesTheSentinelAndMissingDescription() {
        assertEquals("subject", Git4McCommands.composeCommitMessage("subject", null));
        assertEquals("subject", Git4McCommands.composeCommitMessage("subject", "none"));
        assertEquals("subject", Git4McCommands.composeCommitMessage("subject", "NoNe"));
        assertEquals("subject\n\nline one\nline two",
                Git4McCommands.composeCommitMessage("subject", "line one\nline two"));
    }

    /** Invokes the private {@code Git4McGui.promptCommit} the menu action runs. */
    private void invokePromptCommit() throws Exception {
        Method promptCommit = Git4McGui.class.getDeclaredMethod(
                "promptCommit", ServerPlayer.class, Git4McService.class,
                CommandBuildContext.class, String.class);
        promptCommit.setAccessible(true);
        promptCommit.invoke(null, player, service, mock(CommandBuildContext.class), REPOSITORY);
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

    /** A console-style source: no player entity, server-global repository routing. */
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
        ArgumentCaptor<Component> captor = ArgumentCaptor.forClass(Component.class);
        verify(player, atLeastOnce()).sendSystemMessage(captor.capture());
        return captor.getAllValues().stream().map(Component::getString).toList();
    }

    private static String shortId(String id) {
        return id.length() <= 12 ? id : id.substring(0, 12);
    }
}