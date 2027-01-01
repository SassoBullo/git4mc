package com.sassobullo.git4mc;

import com.sassobullo.git4mc.gui.Git4McAnvilMenu;
import com.sassobullo.git4mc.gui.GitChestMenu;
import com.sassobullo.git4mc.repo.RepoInfo;
import com.sassobullo.git4mc.repo.RepoManager;
import com.sassobullo.git4mc.repo.StatusInfo;
import com.sassobullo.git4mc.workspace.DimensionMetadata;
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
import net.minecraft.world.level.block.Blocks;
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
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Task 24: the per-repository display icon.  The repository list renders the
 * persisted icon block when it resolves and falls back to the default chest
 * representation when the setting is missing or unresolvable; the workspace
 * menu configures the icon through the existing chat-prompt pattern, which
 * validates the entered block at the GUI boundary and persists only the
 * normalized block registry ID.
 *
 * <p>Two test styles are combined here, following existing precedents: the
 * mocked-service tests drive real {@code Git4McGui} entry points and real
 * chest-menu clicks (the {@code Git4McGuiPaletteTest} component-binding
 * pattern plus {@code GitChestMenu.clicked}), and the real-service test runs
 * against a real {@link Git4McService} below a {@code @TempDir} save path
 * (the {@code Git4McReleasePromptTest} pattern) to prove the persisted v2
 * metadata round trip and the restart restore.  Actual client rendering of
 * the icons remains real-client verification.</p>
 *
 * <p>Task 49 moved the icon prompt from chat to the anvil GUI
 * ({@link Git4McAnvilPrompt}): the block state is typed into the anvil and
 * submitted by taking the result item; an already configured icon is
 * advertised as the suggestion (the anvil field cannot be pre-filled).</p>
 */
class Git4McGuiRepositoryIconTest {
    private static final UUID PLAYER_UUID =
            UUID.fromString("24b1c9d0-0000-4000-8000-000000000024");
    private static final String STATE_FILE = "git4mc/dimension-metadata.tsv";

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
        bindIconGuiItemComponents();
    }

    /**
     * Binds empty data-component prototypes for every item the driven menus
     * render. Since Minecraft 26.x prototypes are normally built only during
     * a datapack reload, {@code new ItemStack(...)} throws "Components not
     * bound yet" in unit tests; the tests only assert item identity per slot,
     * so empty prototypes are sufficient. Mirrors {@code Git4McGuiPaletteTest}.
     */
    private static void bindIconGuiItemComponents() {
        Set<Item> menuItems = Set.of(
                Items.CHEST, Items.WRITABLE_BOOK, Items.LANTERN, Items.EMERALD, Items.ANVIL,
                Items.BOOK, Items.REDSTONE, Items.FIREWORK_ROCKET, Items.KNOWLEDGE_BOOK,
                Items.STRUCTURE_BLOCK, Items.STRUCTURE_VOID, Items.ENDER_PEARL,
                Items.GRASS_BLOCK, Items.ARROW, Items.BARRIER,
                Blocks.STONE.asItem(), Blocks.OAK_STAIRS.asItem(),
                // Task 38: the workspace menu now renders the delete action.
                Items.TNT,
                // Task 46/47: the workspace ".gitignore" action renders as paper.
                Items.PAPER,
                // Task 35: the workspace "Base configuration" action renders
                // as bricks.
                Items.BRICKS);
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
        // Icon flows parse block identifiers against the real built-in
        // registries, exactly like Commands.createValidationContext provides
        // for a running server.
        buildContext = Commands.createValidationContext(
                RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
    }

    @AfterEach
    void tearDown() {
        Git4McTextInput.clear();
        Git4McAnvilPrompt.clear();
        Git4McCommands.close(server);
    }

    @Test
    void repositoryListUsesThePersistedIconAndFallsBackForUnresolvableValues() {
        Git4McService mocked = iconMockService(Optional.empty(), Optional.of("minecraft:stone"));
        openRepositoryList(mocked);
        GitChestMenu menu = materializedMenu(0, 1);

        // Slot 0 is the create-repository action; repository entries follow
        // in list order: "another" has no icon (default chest), "demo" uses
        // its persisted stone icon.
        assertEquals(Items.WRITABLE_BOOK, menu.getItem(0).getItem());
        assertEquals(Items.CHEST, menu.getItem(1).getItem());
        assertEquals(Blocks.STONE.asItem(), menu.getItem(2).getItem());

        // An unresolvable stored icon falls back to the chest instead of
        // crashing the list.
        Git4McService broken = iconMockService(Optional.of("notablock"), Optional.of("minecraft:stone"));
        openRepositoryList(broken);
        GitChestMenu brokenMenu = materializedMenu(0, 1);
        assertEquals(Items.CHEST, brokenMenu.getItem(1).getItem());
        assertEquals(Blocks.STONE.asItem(), brokenMenu.getItem(2).getItem());
    }

    @Test
    void repositoryEntriesRemainClickToSelect() {
        Git4McService mocked = iconMockService(Optional.empty(), Optional.of("minecraft:stone"));
        openRepositoryList(mocked);
        GitChestMenu list = materializedMenu(0, 1);

        // Click the "demo" entry (slot 2) exactly like a client would.
        list.clicked(2, 0, ContainerInput.PICKUP, player);
        // Task 29: the click is per-player — the task 28 select+teleport API
        // replaces the server-global selectWorkspace, so only the clicking
        // player is selected and moved.
        verify(mocked).selectAndTeleport(player, "demo");
        verify(mocked.workspaceManager(), never()).selectWorkspace(anyString());
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Selected repository 'demo' and teleported to its workspace.")));

        // The click opens the workspace menu, which carries the icon action.
        // Task 44: the reset button is gone; slot 18 stays empty while the
        // set-icon lantern remains in slot 17.
        GitChestMenu workspace = materializedMenu(1, 2);
        assertEquals(Items.LANTERN, workspace.getItem(17).getItem());
        assertEquals(net.minecraft.world.item.ItemStack.EMPTY, workspace.getItem(18));
    }

    @Test
    void workspaceMenuConfiguresTheIconThroughAPrompt() {
        Git4McService mocked = iconMockService(Optional.empty(), Optional.empty());
        Git4McGui.openWorkspace(player, mocked, buildContext, "demo");
        GitChestMenu menu = materializedMenu(0, 1);

        assertEquals(Items.LANTERN, menu.getItem(17).getItem());
        // Task 44: no reset button remains in the workspace menu.
        assertEquals(net.minecraft.world.item.ItemStack.EMPTY, menu.getItem(18));
        // The other workspace actions and navigation are unchanged.
        assertEquals(Items.STRUCTURE_BLOCK, menu.getItem(16).getItem());
        assertEquals(Items.CHEST, menu.getItem(22).getItem());
        assertEquals(Items.ARROW, menu.getItem(23).getItem());

        // Clicking "Set repository icon" starts the anvil prompt (task 49),
        // and a valid block-state answer persists only the normalized block
        // registry ID: the list renders the block's item form, which
        // ignores properties. Menu order: workspace #0, anvil #1.
        menu.clicked(17, 0, ContainerInput.PICKUP, player);
        assertTrue(Git4McAnvilPrompt.isPending(player));
        submitAnvilValue(1, "minecraft:oak_stairs[facing=north]");
        verify(mocked).setRepositoryIcon("demo", "minecraft:oak_stairs");
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Repository icon for 'demo' set to minecraft:oak_stairs.")));
    }

    @Test
    void invalidIconInputIsRejectedWithoutChangingTheSetting() {
        Git4McService mocked = iconMockService(Optional.of("minecraft:stone"), Optional.of("minecraft:stone"));
        Git4McGui.openWorkspace(player, mocked, buildContext, "demo");
        GitChestMenu menu = materializedMenu(0, 1);

        menu.clicked(17, 0, ContainerInput.PICKUP, player);
        assertTrue(Git4McAnvilPrompt.isPending(player));
        submitAnvilValue(1, "minecraft:not_a_block");

        // The rejected answer never reaches the persisted setting; the take
        // still consumed the prompt (the error replaces the cancel path).
        verify(mocked, never()).setRepositoryIcon(anyString(), anyString());
        assertFalse(Git4McAnvilPrompt.isPending(player));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Invalid block state")));
    }

    @Test
    void iconPromptPersistsTheV3FormatAndRestoresAfterRestart() throws Exception {
        // The real-service flow runs the exact private method the "Set
        // repository icon" menu action invokes (the Git4McReleasePromptTest
        // pattern) against a real save below the temp directory. Task 49:
        // the prompt is an anvil.
        Method promptIcon = Git4McGui.class.getDeclaredMethod(
                "promptIcon", ServerPlayer.class, Git4McService.class,
                CommandBuildContext.class, String.class);
        promptIcon.setAccessible(true);
        promptIcon.invoke(null, player, service, buildContext, "demo");
        assertTrue(Git4McAnvilPrompt.isPending(player));

        // Anvil #0; the callback reopens the workspace menu as #1.
        submitAnvilValue(0, "minecraft:oak_stairs[facing=north]");
        assertFalse(Git4McAnvilPrompt.isPending(player));
        assertEquals(Optional.of("minecraft:oak_stairs"), service.repositoryIcon("demo"));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Repository icon for 'demo' set to minecraft:oak_stairs.")));

        // The persisted state uses the v3 header (task 35) and the
        // ten-field row with the normalized block registry ID and the empty
        // default foundation-material field.
        Path stateFile = tempDir.resolve(STATE_FILE);
        List<String> lines = Files.readAllLines(stateFile, StandardCharsets.UTF_8);
        assertEquals(2, lines.size());
        assertEquals("# git4mc dimension metadata v3", lines.get(0));
        assertEquals(DimensionMetadata.hashPoolIndex("demo") + "\tdemo\t0\t0\t0\t64\t256\t64"
                + "\tminecraft:oak_stairs\t", lines.get(1));

        // A fresh service below the same save — a server restart — restores
        // the icon.
        Git4McCommands.close(server);
        Git4McService restarted = Git4McCommands.service(server);
        assertEquals(Optional.of("minecraft:oak_stairs"), restarted.repositoryIcon("demo"));

        // Invalid block input is rejected at the GUI boundary without
        // changing the saved setting. Menus so far: anvil #0, the workspace
        // menu the callback reopened #1 — the invalid attempt is anvil #2.
        promptIcon.invoke(null, player, restarted, buildContext, "demo");
        submitAnvilValue(2, "minecraft:not_a_block");
        assertEquals(Optional.of("minecraft:oak_stairs"), restarted.repositoryIcon("demo"));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Invalid block state")));

        // An unresolvable stored icon falls back to the chest in the list
        // instead of crashing it.
        restarted.setRepositoryIcon("demo", "notablock");
        openRepositoryList(restarted);
        // The repository list is the fourth menu opened (anvil #0, workspace
        // #1, anvil #2, list #3).
        GitChestMenu menu = materializedMenu(3, 1);
        assertEquals(Items.WRITABLE_BOOK, menu.getItem(0).getItem());
        assertEquals(Items.CHEST, menu.getItem(1).getItem());

        // A wholly malformed state file still fails loudly (the task 18
        // contract) instead of silently resetting metadata; the GUI reports
        // it rather than crashing.
        Files.writeString(stateFile, "# git4mc dimension metadata v9\n", StandardCharsets.UTF_8);
        Git4McGui.openRepositories(player, restarted, buildContext);
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Invalid dimension metadata state")));
    }

    /** A mocked service listing "another" and "demo" with the given icons. */
    private Git4McService iconMockService(Optional<String> anotherIcon, Optional<String> demoIcon) {
        Git4McService mocked = mock(Git4McService.class);
        when(mocked.listRepositories()).thenReturn(List.of(
                new RepoInfo("another", tempDir.resolve("repositories/another")),
                new RepoInfo("demo", tempDir.resolve("repositories/demo"))));
        when(mocked.repositoryIcon("another")).thenReturn(anotherIcon);
        when(mocked.repositoryIcon("demo")).thenReturn(demoIcon);
        when(mocked.workspaceManager()).thenReturn(mock(WorkspaceManager.class));
        when(mocked.repositories()).thenReturn(mock(RepoManager.class));
        when(mocked.status(anyString())).thenReturn(new StatusInfo(
                true, Set.of(), Set.of(), Set.of(), Set.of(),
                Set.of(), Set.of(), Set.of(), Set.of()));
        return mocked;
    }

    private void openRepositoryList(Git4McService target) {
        Git4McGui.openRepositories(player, target, buildContext);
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

    /**
     * Materializes the anvil prompt menu shown to the player at the given
     * 0-based {@code openMenu} index (task 49).
     */
    private Git4McAnvilMenu materializedAnvil(int menuIndex) {
        ArgumentCaptor<MenuProvider> provider = ArgumentCaptor.forClass(MenuProvider.class);
        verify(player, atLeast(menuIndex + 1)).openMenu(provider.capture());
        Inventory inventory = new Inventory(player, new EntityEquipment());
        return (Git4McAnvilMenu) provider.getAllValues().get(menuIndex)
                .createMenu(menuIndex + 1, inventory, player);
    }

    /** Submits {@code value} through the anvil prompt at the given index. */
    private void submitAnvilValue(int menuIndex, String value) {
        Git4McAnvilMenu menu = materializedAnvil(menuIndex);
        menu.setItemName(value);
        assertTrue(Git4McAnvilPrompt.allowsTake(menu, player));
        Git4McAnvilPrompt.complete(menu, player);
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
