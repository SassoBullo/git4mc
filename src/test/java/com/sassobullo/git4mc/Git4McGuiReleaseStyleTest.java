package com.sassobullo.git4mc;

import com.sassobullo.git4mc.gui.GitChestMenu;
import com.sassobullo.git4mc.gui.GuiItems;
import com.sassobullo.git4mc.repo.RepoManager;
import com.sassobullo.git4mc.repo.ReleaseInfo;
import com.sassobullo.git4mc.repo.StatusInfo;
import com.sassobullo.git4mc.workspace.WorkspaceManager;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.EntityEquipment;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.Fireworks;
import net.minecraft.world.item.component.ItemLore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tasks 43, 50, and 53: the client-feedback GUI fixes.
 *
 * <ul>
 *   <li>Task 43: every release-related firework stack is tooltip-safe — the
 *       vanilla {@code minecraft:fireworks} component that appends the
 *       "Flight Duration: 1" line is removed, while the custom name, notes,
 *       commit id, and click-to-load lore are preserved.</li>
 *   <li>Task 50: neither main-menu variant carries the duplicate
 *       "Select repository" compass; "Repositories" is the single entry.</li>
 *   <li>Task 53: the workspace delete button displays exactly
 *       {@code DELETE REPOSITORY} in bold red on the TNT item.</li>
 * </ul>
 *
 * <p>The test drives the real {@code Git4McGui} entry points with a mocked
 * service and materializes the real {@link GitChestMenu} from the captured
 * {@link MenuProvider} (the {@code Git4McGuiRepositoryIconTest} pattern).
 * The actual client tooltip rendering remains real-client verification; the
 * unit assertions prove the offending component is absent from the stacks.</p>
 */
class Git4McGuiReleaseStyleTest {
    private static final UUID PLAYER_UUID =
            UUID.fromString("24b1c9d0-0000-4000-8000-000000000053");
    private static final String COMMIT_ID = "0123456789abcdef0123456789abcdef01234567";

    @BeforeEach
    void setUp() {
        // No selection until a test opts in; the empty main menu needs it.
        PlayerSelectionSync.selection().clear(PLAYER_UUID);
    }

    @AfterEach
    void tearDown() {
        PlayerSelectionSync.selection().clear(PLAYER_UUID);
        Git4McTextInput.clear();
    }

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        bindStyleMenuItems();
    }

    /**
     * Binds empty data-component prototypes for every item the driven menus
     * render (the {@code Git4McGuiRepositoryIconTest} pattern): 26.x only
     * builds prototypes during a datapack reload, which unit tests never run.
     */
    private static void bindStyleMenuItems() {
        Set<Item> menuItems = Set.of(
                Items.CHEST, Items.WRITABLE_BOOK, Items.LANTERN, Items.EMERALD, Items.ANVIL,
                Items.BOOK, Items.REDSTONE, Items.FIREWORK_ROCKET, Items.KNOWLEDGE_BOOK,
                Items.STRUCTURE_BLOCK, Items.STRUCTURE_VOID, Items.ENDER_PEARL,
                Items.GRASS_BLOCK, Items.ARROW, Items.BARRIER, Items.COMPASS, Items.PAPER,
                Items.TNT,
                // Task 35: the workspace "Base configuration" action renders
                // as bricks.
                Items.BRICKS);
        BuiltInRegistries.ITEM.listElements()
                .filter(reference -> menuItems.contains(reference.value()))
                .forEach(reference -> reference.bindComponents(DataComponentMap.EMPTY));
    }

    // ------------------------------------------------------------------
    // Task 43: tooltip-safe release fireworks
    // ------------------------------------------------------------------

    @Test
    void fireworkHelperRemovesTheFlightDurationTooltipComponent() {
        // A default firework-rocket stack can carry the fireworks component
        // whose TooltipProvider appends the vanilla "Flight Duration" line.
        ItemStack vanilla = new ItemStack(Items.FIREWORK_ROCKET);
        vanilla.set(DataComponents.FIREWORKS, new Fireworks(1, List.of()));
        assertTrue(vanilla.has(DataComponents.FIREWORKS));

        // The GUI helper always strips it, keeping the custom name/lore.
        ItemStack safe = GuiItems.fireworkRocket(
                GuiItems.text("v1.0"), List.of(GuiItems.text("notes")));
        assertFalse(safe.has(DataComponents.FIREWORKS));
        assertEquals(Items.FIREWORK_ROCKET, safe.getItem());
        assertEquals("v1.0", safe.get(DataComponents.CUSTOM_NAME).getString());
        assertEquals("notes", safe.getOrDefault(DataComponents.LORE,
                ItemLore.EMPTY).lines().get(0).getString());
    }

    @Test
    void workspaceAndSchematicReleaseButtonsAreTooltipSafe() {
        Git4ChestMenuHolder holder = openWorkspaceMenu();
        GitChestMenu workspace = holder.menu;

        ItemStack releases = workspace.getItem(14);
        assertEquals(Items.FIREWORK_ROCKET, releases.getItem());
        assertFalse(releases.has(DataComponents.FIREWORKS),
                "the workspace Releases button must not carry the flight-duration tooltip");
        assertEquals("Releases", releases.get(DataComponents.CUSTOM_NAME).getString());

        // The schematic menu's "Export a release" button is tooltip-safe too.
        ServerPlayer player = holder.player;
        Git4McService service = holder.service;
        Git4McGui.openSchematics(player, service, holder.buildContext, "demo");
        GitChestMenu schematics = materializedMenu(player, 1);
        ItemStack exportRelease = schematics.getItem(14);
        assertEquals(Items.FIREWORK_ROCKET, exportRelease.getItem());
        assertFalse(exportRelease.has(DataComponents.FIREWORKS));
        assertEquals("Export a release", exportRelease.get(DataComponents.CUSTOM_NAME).getString());
    }

    @Test
    void releaseEntriesKeepTheirLoreWithoutTheFlightDurationLine() {
        ServerPlayer player = mockPlayer();
        Git4McService service = mock(Git4McService.class);
        when(service.listReleases("demo")).thenReturn(List.of(
                new ReleaseInfo("v1.0", "the first notes", COMMIT_ID),
                new ReleaseInfo("v2.0", "", COMMIT_ID)));
        CommandBuildContext buildContext = mock(CommandBuildContext.class);

        Git4McGui.openReleases(player, service, buildContext, "demo");
        GitChestMenu menu = materializedMenu(player, 0);

        // Slot 0 is the create-release action; the two release entries follow.
        assertEquals(Items.KNOWLEDGE_BOOK, menu.getItem(0).getItem());
        for (int slot : new int[] {1, 2}) {
            ItemStack entry = menu.getItem(slot);
            assertEquals(Items.FIREWORK_ROCKET, entry.getItem());
            assertFalse(entry.has(DataComponents.FIREWORKS),
                    "release entries must not carry the flight-duration tooltip component");
        }
        ItemStack first = menu.getItem(1);
        assertEquals("v1.0", first.get(DataComponents.CUSTOM_NAME).getString());
        List<Component> lore = first.getOrDefault(DataComponents.LORE,
                ItemLore.EMPTY).lines();
        assertEquals("the first notes", lore.get(0).getString());
        assertEquals("Commit: " + COMMIT_ID.substring(0, 12), lore.get(1).getString());
        assertEquals("Click to load this release into the workspace", lore.get(2).getString());

        // A release without notes keeps the explicit no-notes text.
        ItemStack second = menu.getItem(2);
        assertEquals("v2.0", second.get(DataComponents.CUSTOM_NAME).getString());
        assertEquals("No release notes", second.getOrDefault(DataComponents.LORE,
                ItemLore.EMPTY).lines().get(0).getString());
    }

    // ------------------------------------------------------------------
    // Task 50: no duplicate Select repository button
    // ------------------------------------------------------------------

    @Test
    void mainMenuKeepsOnlyTheRepositoriesEntry() {
        PlayerSelectionSync.selection().select(PLAYER_UUID, "demo");
        ServerPlayer player = mockPlayer();
        int count = openMenu(player, mock(Git4McService.class), mock(CommandBuildContext.class));
        GitChestMenu menu = materializedMenu(player, count - 1);

        // Slot 10 "Repositories" remains the single list/select entry...
        assertEquals(Items.CHEST, menu.getItem(10).getItem());
        assertEquals("Repositories", menu.getItem(10).get(DataComponents.CUSTOM_NAME).getString());
        // ...and the duplicate compass slot is empty in the populated menu.
        assertTrue(menu.getItem(12).isEmpty(), "the duplicate Select repository button is removed");
    }

    @Test
    void emptyMainMenuKeepsOnlyTheRepositoriesEntry() {
        // No selection and no pool dimension: the empty create/select menu.
        ServerPlayer player = mockPlayer();
        int count = openMenu(player, mock(Git4McService.class), mock(CommandBuildContext.class));
        GitChestMenu menu = materializedMenu(player, count - 1);

        assertEquals(Items.BARRIER, menu.getItem(10).getItem());
        assertEquals(Items.CHEST, menu.getItem(11).getItem());
        assertEquals("Repositories", menu.getItem(11).get(DataComponents.CUSTOM_NAME).getString());
        assertTrue(menu.getItem(13).isEmpty(), "the duplicate Select repository button is removed");
    }

    // ------------------------------------------------------------------
    // Task 53: DELETE REPOSITORY styling
    // ------------------------------------------------------------------

    @Test
    void deleteButtonDisplaysBoldRedUpperCaseLabel() {
        Git4ChestMenuHolder holder = openWorkspaceMenu();
        ItemStack tnt = holder.menu.getItem(26);

        assertEquals(Items.TNT, tnt.getItem());
        Component name = tnt.get(DataComponents.CUSTOM_NAME);
        assertEquals("DELETE REPOSITORY", name.getString());
        assertTrue(name.getStyle().isBold(), "the delete label must be bold");
        // RED is a color format; the style stores it as its legacy TextColor.
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.RED), name.getStyle().getColor(),
                "the delete label must be red");
        // The explanatory lore is preserved.
        List<Component> lore = tnt.getOrDefault(DataComponents.LORE,
                ItemLore.EMPTY).lines();
        assertTrue(lore.get(0).getString().startsWith("Permanently delete 'demo'"));
        assertEquals("Type the repository name in chat to confirm", lore.get(1).getString());
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private record Git4ChestMenuHolder(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext,
            GitChestMenu menu
    ) {
    }

    /** Opens the real workspace menu for a mocked player and materializes it. */
    private Git4ChestMenuHolder openWorkspaceMenu() {
        ServerPlayer player = mockPlayer();
        Git4McService service = mock(Git4McService.class);
        when(service.repositories()).thenReturn(mock(RepoManager.class));
        when(service.status(anyString())).thenReturn(new StatusInfo(
                true, Set.of(), Set.of(), Set.of(), Set.of(),
                Set.of(), Set.of(), Set.of(), Set.of()));
        when(service.workspaceManager()).thenReturn(mock(WorkspaceManager.class));
        CommandBuildContext buildContext = mock(CommandBuildContext.class);

        Git4McGui.openWorkspace(player, service, buildContext, "demo");
        int menuIndex = captureMenuCount(player) - 1;
        GitChestMenu menu = materializedMenu(player, menuIndex);
        return new Git4ChestMenuHolder(player, service, buildContext, menu);
    }

    /** Opens the main menu (populated or empty depending on the selection). */
    private static int openMenu(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext
    ) {
        Git4McGui.openMainMenu(player, service, buildContext);
        return captureMenuCount(player);
    }

    private static int captureMenuCount(ServerPlayer player) {
        ArgumentCaptor<MenuProvider> provider = ArgumentCaptor.forClass(MenuProvider.class);
        verify(player, org.mockito.Mockito.atLeastOnce()).openMenu(provider.capture());
        return provider.getAllValues().size();
    }

    private static ServerPlayer mockPlayer() {
        ServerPlayer player = mock(ServerPlayer.class);
        when(player.permissions()).thenReturn(PermissionSet.ALL_PERMISSIONS);
        when(player.getUUID()).thenReturn(PLAYER_UUID);
        return player;
    }

    private static GitChestMenu materializedMenu(ServerPlayer player, int menuIndex) {
        ArgumentCaptor<MenuProvider> provider = ArgumentCaptor.forClass(MenuProvider.class);
        verify(player, org.mockito.Mockito.atLeast(menuIndex + 1)).openMenu(provider.capture());
        Inventory inventory = new Inventory(player, new EntityEquipment());
        return (GitChestMenu) provider.getAllValues().get(menuIndex)
                .createMenu(1, inventory, player);
    }
}