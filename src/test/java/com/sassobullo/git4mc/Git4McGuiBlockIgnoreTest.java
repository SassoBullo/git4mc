package com.sassobullo.git4mc;

import com.sassobullo.git4mc.gui.GitChestMenu;
import com.sassobullo.git4mc.repo.RepoInfo;
import com.sassobullo.git4mc.repo.RepoManager;
import com.sassobullo.git4mc.repo.StatusInfo;
import com.sassobullo.git4mc.workspace.WorkspaceManager;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.Commands;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.EntityEquipment;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Task 30 (GitHub issue #1): the GUI block ignore filter.  The workspace
 * menu carries the ignore action at slot 24, and the ignore menu mirrors the
 * {@code /git4mc ignore} command subtree: the add prompt validates the
 * entered block at the GUI boundary and persists only the normalized
 * registry ID (the display-icon flow pattern), the remove prompt
 * deliberately skips the registry check so stale entries stay removable,
 * and clear resets the whole list.
 *
 * <p>The test styles follow the existing precedents: the mocked-service
 * tests drive real {@code Git4McGui} entry points and real chest-menu
 * clicks (the {@code Git4McGuiRepositoryIconTest} pattern), and the
 * real-service test runs against a real {@link Git4McService} below a
 * {@code @TempDir} save path to prove the persisted v1 format round trip and
 * the restart restore.  Only a primary left-click may trigger an action, and
 * every action re-checks the operator permission when clicked.</p>
 */
class Git4McGuiBlockIgnoreTest {
    private static final UUID PLAYER_UUID =
            UUID.fromString("24b1c9d0-0000-4000-8000-000000000031");
    private static final String STATE_FILE = "git4mc/block-ignores.tsv";

    @TempDir
    Path tempDir;

    private MinecraftServer server;
    private ServerPlayer player;
    private Git4McService service;
    private CommandBuildContext buildContext;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        bindIgnoreGuiItemComponents();
    }

    /**
     * Binds empty data-component prototypes for every item the driven menus
     * render, mirroring {@code Git4McGuiRepositoryIconTest}: the tests only
     * assert item identity per slot, so empty prototypes are sufficient.
     */
    private static void bindIgnoreGuiItemComponents() {
        Set<Item> menuItems = Set.of(
                Items.EMERALD, Items.ANVIL, Items.BOOK, Items.REDSTONE, Items.FIREWORK_ROCKET,
                Items.KNOWLEDGE_BOOK, Items.STRUCTURE_BLOCK, Items.LANTERN, Items.CHEST,
                Items.GRASS_BLOCK, Items.ENDER_PEARL, Items.STRUCTURE_VOID, Items.ARROW,
                Items.BARRIER, Items.WRITABLE_BOOK, Items.PAPER,
                // Task 38: the workspace menu now renders the delete action.
                Items.TNT);
        BuiltInRegistries.ITEM.listElements()
                .filter(reference -> menuItems.contains(reference.value()))
                .forEach(reference -> reference.bindComponents(DataComponentMap.EMPTY));
    }

    @BeforeEach
    void setUp() {
        server = mock(MinecraftServer.class);
        when(server.getWorldPath(LevelResource.DATA)).thenReturn(tempDir);
        service = Git4McCommands.service(server);
        service.repositories().createRepository("demo");

        player = mock(ServerPlayer.class);
        when(player.permissions()).thenReturn(PermissionSet.ALL_PERMISSIONS);
        when(player.getUUID()).thenReturn(PLAYER_UUID);
        // Ignore flows parse block identifiers against the real built-in
        // registries, exactly like Commands.createValidationContext provides
        // for a running server.
        buildContext = Commands.createValidationContext(
                RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
    }

    @AfterEach
    void tearDown() {
        Git4McTextInput.clear();
        Git4McCommands.close(server);
    }

    @Test
    void workspaceMenuCarriesTheIgnoreActionAndOpensTheIgnoreMenu() {
        Git4McService mocked = ignoreMockService(List.of());
        Git4McGui.openWorkspace(player, mocked, buildContext, "demo");
        GitChestMenu workspace = materializedMenu(0, 1);

        // Slot 24 carries the ignore action; the neighbouring workspace
        // actions and navigation are unchanged.
        assertEquals(Items.BARRIER, workspace.getItem(24).getItem());
        assertEquals(Items.LANTERN, workspace.getItem(17).getItem());
        assertEquals(Items.CHEST, workspace.getItem(22).getItem());
        assertEquals(Items.ARROW, workspace.getItem(23).getItem());

        // A primary left-click opens the ignore menu mirroring the command
        // subtree: add, list, remove, clear, and the navigation row.
        workspace.clicked(24, 0, ContainerInput.PICKUP, player);
        GitChestMenu ignore = materializedMenu(1, 2);
        assertEquals(Items.WRITABLE_BOOK, ignore.getItem(10).getItem());
        assertEquals(Items.PAPER, ignore.getItem(11).getItem());
        assertEquals(Items.REDSTONE, ignore.getItem(12).getItem());
        assertEquals(Items.CHEST, ignore.getItem(13).getItem());
        assertEquals(Items.ARROW, ignore.getItem(22).getItem());
        assertEquals(Items.CHEST, ignore.getItem(23).getItem());
    }

    @Test
    void ignoreAddPromptValidatesAtTheGuiBoundaryAndPersistsTheNormalizedId() {
        Git4McService mocked = ignoreMockService(List.of());
        openIgnoreMenu(mocked);

        // Clicking "Ignore a block" starts the chat prompt, and a valid
        // block-state answer persists only the normalized block registry ID:
        // capture exclusion is whole-block, so block-state properties are
        // irrelevant and dropped like in the display-icon flow.
        materializedMenu(1, 2).clicked(10, 0, ContainerInput.PICKUP, player);
        assertTrue(Git4McTextInput.isPending(player));
        assertFalse(allowChat("minecraft:oak_stairs[facing=north]"));
        verify(mocked).addIgnoredBlock("demo", "minecraft:oak_stairs");
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Ignoring minecraft:oak_stairs in 'demo'")));
    }

    @Test
    void invalidIgnoreInputIsRejectedWithoutChangingTheList() {
        Git4McService mocked = ignoreMockService(List.of("minecraft:stone"));
        openIgnoreMenu(mocked);

        materializedMenu(1, 2).clicked(10, 0, ContainerInput.PICKUP, player);
        assertTrue(Git4McTextInput.isPending(player));
        assertFalse(allowChat("minecraft:not_a_block"));

        // The rejected answer never reaches the persisted list, the prompt
        // completes with an error, and the menu stays usable.
        verify(mocked, never()).addIgnoredBlock(anyString(), anyString());
        assertFalse(Git4McTextInput.isPending(player));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Invalid block state")));
    }

    @Test
    void ignoreRemovePromptSkipsTheRegistryCheckSoStaleEntriesStayRemovable() {
        // A stale identifier — one which no longer resolves to a real block —
        // is exactly what the remove boundary exists for: it must be
        // removable without clearing the whole list.
        Git4McService mocked = ignoreMockService(List.of("minecraft:not_a_real_block"));
        openIgnoreMenu(mocked);

        materializedMenu(1, 2).clicked(12, 0, ContainerInput.PICKUP, player);
        assertTrue(Git4McTextInput.isPending(player));
        assertFalse(allowChat("minecraft:not_a_real_block"));
        verify(mocked).removeIgnoredBlock("demo", "minecraft:not_a_real_block");
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Stopped ignoring minecraft:not_a_real_block")));
    }

    @Test
    void ignoreRemoveOfAnUnlistedIdChangesNothing() {
        Git4McService mocked = ignoreMockService(List.of("minecraft:stone"));
        openIgnoreMenu(mocked);

        materializedMenu(1, 2).clicked(12, 0, ContainerInput.PICKUP, player);
        assertTrue(Git4McTextInput.isPending(player));
        assertFalse(allowChat("minecraft:dirt"));
        verify(mocked, never()).removeIgnoredBlock(anyString(), anyString());
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("does not ignore minecraft:dirt; nothing to remove")));
    }

    @Test
    void ignoreListAndClearReportThroughTheGui() {
        Git4McService mocked = ignoreMockService(List.of("minecraft:dirt", "minecraft:stone"));
        openIgnoreMenu(mocked);
        GitChestMenu ignore = materializedMenu(1, 2);

        // list reports the stored identifiers in chat ...
        ignore.clicked(11, 0, ContainerInput.PICKUP, player);
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Blocks ignored by captures in 'demo'")));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.equals("minecraft:dirt")));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.equals("minecraft:stone")));

        // ... and clear resets the whole list.
        ignore.clicked(13, 0, ContainerInput.PICKUP, player);
        verify(mocked).clearIgnoredBlocks("demo");
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Cleared the block ignore list of 'demo'")));
    }

    @Test
    void ignoreListOfAnEmptyRepositorySaysSo() {
        Git4McService mocked = ignoreMockService(List.of());
        openIgnoreMenu(mocked);

        materializedMenu(1, 2).clicked(11, 0, ContainerInput.PICKUP, player);
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Repository 'demo' ignores no blocks.")));
    }

    @Test
    void nonPrimaryClicksNeverTriggerIgnoreActions() {
        Git4McService mocked = ignoreMockService(List.of());
        Git4McGui.openWorkspace(player, mocked, buildContext, "demo");
        GitChestMenu workspace = materializedMenu(0, 1);

        // Drags, double-clicks, middle- and right-clicks, quick moves, and
        // drops never perform a repository operation: only a primary
        // left-click activates a button.
        workspace.clicked(24, 1, ContainerInput.PICKUP, player);
        workspace.clicked(24, 2, ContainerInput.PICKUP, player);
        workspace.clicked(24, 0, ContainerInput.QUICK_MOVE, player);
        workspace.clicked(24, 0, ContainerInput.CLONE, player);
        workspace.clicked(24, 0, ContainerInput.THROW, player);
        workspace.clicked(24, 0, ContainerInput.PICKUP_ALL, player);

        // The only menu ever opened is the workspace menu itself.
        verify(player, times(1)).openMenu(any(MenuProvider.class));
        verify(mocked, never()).addIgnoredBlock(anyString(), anyString());
        verify(mocked, never()).clearIgnoredBlocks(anyString());
    }

    @Test
    void ignoreActionsRequireTheOperatorPermissionWhenClicked() {
        // A menu left open across a permission loss cannot perform the
        // action: the click-time re-check refuses it.
        Git4McService mocked = ignoreMockService(List.of());
        Git4McGui.openWorkspace(player, mocked, buildContext, "demo");
        materializedMenu(0, 1).clicked(24, 0, ContainerInput.PICKUP, player);
        GitChestMenu ignore = materializedMenu(1, 2);

        when(player.permissions()).thenReturn(PermissionSet.NO_PERMISSIONS);
        ignore.clicked(13, 0, ContainerInput.PICKUP, player);
        verify(mocked, never()).clearIgnoredBlocks(anyString());
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("You do not have permission")));

        // Opening the ignore menu directly is gated the same way.
        ServerPlayer nonOperator = mock(ServerPlayer.class);
        when(nonOperator.permissions()).thenReturn(PermissionSet.NO_PERMISSIONS);
        Git4McGui.openBlockIgnores(nonOperator, mocked, buildContext, "demo");
        verify(nonOperator, never()).openMenu(any(MenuProvider.class));
    }

    @Test
    void ignorePromptPersistsTheV1FormatAndRestoresAfterRestart() throws Exception {
        // The real-service flow runs the exact private methods the menu
        // actions invoke (the Git4McReleasePromptTest pattern) against a real
        // save below the temp directory.
        Method promptIgnoreAdd = Git4McGui.class.getDeclaredMethod(
                "promptIgnoreAdd", ServerPlayer.class, Git4McService.class,
                CommandBuildContext.class, String.class);
        promptIgnoreAdd.setAccessible(true);
        promptIgnoreAdd.invoke(null, player, service, buildContext, "demo");
        assertTrue(Git4McTextInput.isPending(player));

        assertFalse(allowChat("minecraft:oak_stairs[facing=north]"));
        assertFalse(Git4McTextInput.isPending(player));
        assertEquals(List.of("minecraft:oak_stairs"), service.ignoredBlocks("demo"));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Ignoring minecraft:oak_stairs in 'demo'")));

        // The persisted state uses the v1 header and the normalized block
        // registry ID in the semicolon-joined row.
        Path stateFile = tempDir.resolve(STATE_FILE);
        List<String> lines = Files.readAllLines(stateFile, StandardCharsets.UTF_8);
        assertEquals(2, lines.size());
        assertEquals("# git4mc block ignore rules v1", lines.get(0));
        assertEquals("demo\tminecraft:oak_stairs", lines.get(1));

        // A fresh service below the same save — a server restart — restores
        // the ignore list.
        Git4McCommands.close(server);
        Git4McService restarted = Git4McCommands.service(server);
        assertEquals(List.of("minecraft:oak_stairs"), restarted.ignoredBlocks("demo"));

        // Invalid block input is rejected at the GUI boundary without
        // changing the saved list.
        promptIgnoreAdd.invoke(null, player, restarted, buildContext, "demo");
        assertFalse(allowChat("minecraft:not_a_block"));
        assertEquals(List.of("minecraft:oak_stairs"), restarted.ignoredBlocks("demo"));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Invalid block state")));

        // The remove prompt drops the entry and the row with it.
        Method promptIgnoreRemove = Git4McGui.class.getDeclaredMethod(
                "promptIgnoreRemove", ServerPlayer.class, Git4McService.class,
                CommandBuildContext.class, String.class);
        promptIgnoreRemove.setAccessible(true);
        promptIgnoreRemove.invoke(null, player, restarted, buildContext, "demo");
        assertFalse(allowChat("minecraft:oak_stairs"));
        assertTrue(restarted.ignoredBlocks("demo").isEmpty());
        assertEquals(List.of("# git4mc block ignore rules v1"),
                Files.readAllLines(stateFile, StandardCharsets.UTF_8));
    }

    /** Opens the workspace menu and clicks through to the ignore menu. */
    private void openIgnoreMenu(Git4McService mocked) {
        Git4McGui.openWorkspace(player, mocked, buildContext, "demo");
        materializedMenu(0, 1).clicked(24, 0, ContainerInput.PICKUP, player);
    }

    /** A mocked service reporting the given ignore list for "demo". */
    private Git4McService ignoreMockService(List<String> ignored) {
        Git4McService mocked = mock(Git4McService.class);
        when(mocked.listRepositories()).thenReturn(List.of(
                new RepoInfo("demo", tempDir.resolve("repositories/demo"))));
        when(mocked.ignoredBlocks("demo")).thenReturn(ignored);
        when(mocked.workspaceManager()).thenReturn(mock(WorkspaceManager.class));
        when(mocked.repositories()).thenReturn(mock(RepoManager.class));
        when(mocked.status(anyString())).thenReturn(new StatusInfo(
                true, Set.of(), Set.of(), Set.of(), Set.of(),
                Set.of(), Set.of(), Set.of(), Set.of()));
        return mocked;
    }

    /**
     * Materializes the menu shown to the player at the given 0-based
     * {@code openMenu} index and returns its real {@link GitChestMenu}.
     */
    private GitChestMenu materializedMenu(int menuIndex, int containerId) {
        ArgumentCaptor<MenuProvider> provider = ArgumentCaptor.forClass(MenuProvider.class);
        verify(player, atLeast(menuIndex + 1)).openMenu(provider.capture());
        Inventory inventory = new Inventory(player, new EntityEquipment());
        return (GitChestMenu) provider.getAllValues().get(menuIndex)
                .createMenu(containerId, inventory, player);
    }

    private boolean allowChat(String text) {
        return Git4McTextInput.allowChat(
                PlayerChatMessage.unsigned(PLAYER_UUID, text), player, null);
    }

    private List<String> sentText(ServerPlayer target) {
        ArgumentCaptor<Component> captor = ArgumentCaptor.forClass(Component.class);
        verify(target, atLeastOnce()).sendSystemMessage(captor.capture());
        return captor.getAllValues().stream().map(Component::getString).toList();
    }
}