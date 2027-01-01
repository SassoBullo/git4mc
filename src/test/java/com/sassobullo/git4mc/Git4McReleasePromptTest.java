package com.sassobullo.git4mc;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.sassobullo.git4mc.gui.Git4McAnvilMenu;
import com.sassobullo.git4mc.repo.RepoManager;
import com.sassobullo.git4mc.repo.ReleaseInfo;
import com.sassobullo.git4mc.workspace.WorkspaceLayout;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.EntityEquipment;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Task 22: the release-notes prompt no longer uses {@code '-'} for "no notes"
 * (that token now always cancels); both the command and the GUI flow accept
 * the explicit, case-insensitive {@code none} token instead, while releases
 * with empty notes remain creatable.
 *
 * <p>The command tests drive the real {@code /git4mc release} dispatcher path
 * and the real prompt state machines with a mocked player and real
 * {@link PlayerChatMessage} instances. The GUI test invokes the private
 * {@code Git4McGui.promptRelease} — the exact method the
 * "Create release" menu action runs — because reaching it through a chest
 * click requires a real client. The service layer only touches the filesystem
 * below a {@code @TempDir} save path, following {@code Git4McCommandsRootTest}.</p>
 *
 * <p>Task 49 moved the release name from the chat prompt to the anvil GUI
 * ({@link Git4McAnvilPrompt}): the name is typed into the anvil and submitted
 * by taking the result item, while the notes stay the chat prompt described
 * above (the {@code none} sentinel and the {@code -} cancel token are
 * unchanged).</p>
 */
class Git4McReleasePromptTest {
    private static final String REPOSITORY = "demo";
    private static final UUID PLAYER_UUID =
            UUID.fromString("22b1c9d0-0000-4000-8000-000000000023");

    @TempDir
    Path tempDir;

    private MinecraftServer server;
    private ServerPlayer player;
    private Git4McService service;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        // Task 49: the release-name prompt renders the anvil menu with a
        // paper placeholder; bind the component prototype the ItemStack
        // constructors require (datapack baking never runs in unit tests).
        bindItemComponents(Items.PAPER);
    }

    @BeforeEach
    void setUp() throws IOException {
        // Filesystem-only repository state below the mocked save path: one
        // commit so HEAD exists for tagging, a persisted region assignment,
        // and an active-repository selection — the durable state that
        // WorkspaceManager.initializeWorkspace would have produced, without
        // needing the workspace dimension.
        Path repositoryRoot = tempDir.resolve("git4mc/repositories");
        RepoManager repositories = new RepoManager(repositoryRoot);
        repositories.createRepository(REPOSITORY);
        repositories.commitSnapshot(REPOSITORY, "initial", new byte[] {1, 2, 3});
        WorkspaceLayout.forRepositoryRoot(repositoryRoot).regionFor(REPOSITORY);
        Files.createDirectories(repositoryRoot.resolve(".git4mc"));
        Files.writeString(repositoryRoot.resolve(".git4mc/active-repository"), REPOSITORY + "\n");

        server = mock(MinecraftServer.class);
        when(server.getWorldPath(LevelResource.DATA)).thenReturn(tempDir);
        service = Git4McCommands.service(server);
        assertEquals(REPOSITORY, service.workspaceManager().requireActiveRepository());

        player = mock(ServerPlayer.class);
        when(player.permissions()).thenReturn(PermissionSet.ALL_PERMISSIONS);
        when(player.getUUID()).thenReturn(PLAYER_UUID);
        // Task 29: the command release prompt resolves the player's own
        // repository (dimension or selection); the mocked player stands in
        // no dimension, so the runtime selection provides the repository.
        PlayerSelectionSync.selection().select(PLAYER_UUID, REPOSITORY);
    }

    @AfterEach
    void tearDown() {
        Git4McTextInput.clear();
        Git4McAnvilPrompt.clear();
        PlayerSelectionSync.selection().clear(PLAYER_UUID);
        Git4McCommands.close(server);
    }

    @Test
    void commandReleasePromptUsesNoneForNoNotes() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        assertEquals(1, dispatcher.execute("git4mc release", playerSource(player, server)));
        // Task 49: the name is an anvil prompt now; only the notes below
        // stay a chat prompt.
        assertTrue(Git4McAnvilPrompt.isPending(player));

        // The name answer starts the notes prompt, which now advertises
        // 'none' instead of the cancellation token '-'.
        submitAnvilValue(0, "v1.0");
        assertTrue(Git4McTextInput.isPending(player));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.equals("Release notes ('none' for no notes)")));

        assertFalse(allowChat("none"));
        assertFalse(Git4McTextInput.isPending(player));
        List<ReleaseInfo> releases = service.listReleases(REPOSITORY);
        assertEquals(1, releases.size());
        assertEquals("v1.0", releases.get(0).name());
        assertEquals("", releases.get(0).notes(), "none must produce a release with empty notes");
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Created release 'v1.0'")));
    }

    @Test
    void commandReleasePromptPreservesOrdinaryNotes() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        assertEquals(1, dispatcher.execute("git4mc release", playerSource(player, server)));

        submitAnvilValue(0, "v2.0");
        assertFalse(allowChat("the first real notes"));
        List<ReleaseInfo> releases = service.listReleases(REPOSITORY);
        assertEquals(1, releases.size());
        assertEquals("the first real notes", releases.get(0).notes());
    }

    @Test
    void dashCancelsTheCommandReleasePromptInsteadOfMeaningNoNotes()
            throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        assertEquals(1, dispatcher.execute("git4mc release", playerSource(player, server)));

        // Task 49: the name was already submitted through the anvil take;
        // the '-' cancel below happens at the notes chat prompt, exactly as
        // before the migration.
        submitAnvilValue(0, "v3.0");
        assertFalse(allowChat("-"));
        assertTrue(sentText(player).contains("git4mc input cancelled."));
        assertFalse(Git4McTextInput.isPending(player));
        assertTrue(service.listReleases(REPOSITORY).isEmpty(),
                "cancelling the notes prompt must not create a release");
        assertTrue(sentText(player).stream().noneMatch(line ->
                line.contains("Created release")));
    }

    @Test
    void closingTheNameAnvilNeverAsksForNotes() throws CommandSyntaxException {
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        assertEquals(1, dispatcher.execute("g4m release", playerSource(player, server)));

        // Task 49 + the /g4m root: closing the name anvil without taking the
        // result cancels the prompt — the notes prompt never opens and no
        // release is created.
        ArgumentCaptor<MenuProvider> provider = ArgumentCaptor.forClass(MenuProvider.class);
        verify(player, atLeastOnce()).openMenu(provider.capture());
        Git4McAnvilMenu menu = (Git4McAnvilMenu) provider.getAllValues().get(0)
                .createMenu(1, new Inventory(player, new EntityEquipment()), player);
        menu.setItemName("v4.0");
        menu.removed(player);

        assertFalse(Git4McAnvilPrompt.isPending(player));
        assertFalse(Git4McTextInput.isPending(player),
                "the cancelled name never reaches the notes prompt");
        assertTrue(service.listReleases(REPOSITORY).isEmpty());
        assertTrue(sentText(player).stream().noneMatch(line ->
                line.contains("Created release")));
    }

    @Test
    void guiReleasePromptUsesNoneForNoNotes() throws Exception {
        // The GUI flow rebuilds the release list with real ItemStacks, which
        // need the component binding unit tests must provide (see
        // BuildSnapshotTest.bindItemComponents): datapack baking never runs
        // here, so unbound holders are rejected by the ItemStack constructors.
        bindItemComponents(Items.KNOWLEDGE_BOOK);
        bindItemComponents(Items.FIREWORK_ROCKET);

        // The GUI "Create release" action runs Git4McGui.promptRelease; only
        // a real client can reach it through a chest click, so invoke the
        // same private method directly and drive its prompts.
        Method promptRelease = Git4McGui.class.getDeclaredMethod(
                "promptRelease", ServerPlayer.class, Git4McService.class,
                CommandBuildContext.class, String.class);
        promptRelease.setAccessible(true);
        promptRelease.invoke(null, player, service,
                mock(CommandBuildContext.class), REPOSITORY);
        // Task 49: the GUI release name is an anvil prompt too.
        assertTrue(Git4McAnvilPrompt.isPending(player));

        submitAnvilValue(0, "gui-v1.0");
        assertTrue(Git4McTextInput.isPending(player));

        // The GUI path accepts the token case-insensitively like the command
        // path and must not treat '-' as a notes value.
        assertFalse(allowChat("NONE"));
        assertFalse(Git4McTextInput.isPending(player));
        List<ReleaseInfo> releases = service.listReleases(REPOSITORY);
        assertEquals(1, releases.size());
        assertEquals("gui-v1.0", releases.get(0).name());
        assertEquals("", releases.get(0).notes());
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Created release 'gui-v1.0'")));
        // The GUI flow reopens the release list after creating the release.
        verify(player, atLeastOnce()).openMenu(any(MenuProvider.class));
    }

    /**
     * Materializes the anvil menu shown to the player at the given 0-based
     * {@code openMenu} index (the {@code Git4McGuiBlockIgnoreTest} pattern)
     * and submits {@code value} through the prompt's take gate.
     */
    private void submitAnvilValue(int menuIndex, String value) {
        ArgumentCaptor<MenuProvider> provider = ArgumentCaptor.forClass(MenuProvider.class);
        verify(player, atLeastOnce()).openMenu(provider.capture());
        Inventory inventory = new Inventory(player, new EntityEquipment());
        Git4McAnvilMenu menu = (Git4McAnvilMenu) provider.getAllValues().get(menuIndex)
                .createMenu(menuIndex + 1, inventory, player);
        menu.setItemName(value);
        assertTrue(Git4McAnvilPrompt.allowsTake(menu, player));
        Git4McAnvilPrompt.complete(menu, player);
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

    /**
     * Binds the data components a real game would bake for an item so unit
     * tests can construct {@link ItemStack}s; datapack baking
     * ({@code DataComponentInitializers}) never runs here. Mirrors
     * {@code BuildSnapshotTest.bindItemComponents}.
     */
    private static void bindItemComponents(Item item) {
        Holder.Reference<Item> holder = item.builtInRegistryHolder();
        if (!holder.areComponentsBound()) {
            holder.bindComponents(DataComponentMap.builder()
                    .set(DataComponents.MAX_STACK_SIZE, 64)
                    .build());
        }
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

    private boolean allowChat(String text) {
        return Git4McTextInput.allowChat(
                PlayerChatMessage.unsigned(PLAYER_UUID, text), player, null);
    }

    private static List<String> sentText(ServerPlayer player) {
        ArgumentCaptor<Component> captor = ArgumentCaptor.forClass(Component.class);
        verify(player, atLeastOnce()).sendSystemMessage(captor.capture());
        return captor.getAllValues().stream().map(Component::getString).toList();
    }
}
