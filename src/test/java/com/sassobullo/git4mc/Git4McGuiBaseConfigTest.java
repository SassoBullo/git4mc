package com.sassobullo.git4mc;

import com.sassobullo.git4mc.gui.Git4McAnvilMenu;
import com.sassobullo.git4mc.gui.GitChestMenu;
import com.sassobullo.git4mc.repo.RepoManager;
import com.sassobullo.git4mc.repo.StatusInfo;
import com.sassobullo.git4mc.workspace.DimensionMetadata;
import com.sassobullo.git4mc.workspace.WorkspaceManager;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.Vec3i;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.EntityEquipment;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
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
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Task 35 (GitHub issue #7): the GUI Base configuration flow — the workspace
 * menu's "Base configuration" action (slot 8) and its sub-menu, mirroring the
 * {@code /git4mc foundation} command branch.
 *
 * <p>Two test styles are combined here, following
 * {@code Git4McGuiRepositoryIconTest}: the mocked-service tests drive real
 * {@code Git4McGui} entry points and real chest-menu clicks (the
 * {@code Git4McGuiPaletteTest} component-binding pattern plus
 * {@code GitChestMenu.clicked}), and the real-service tests run against a
 * real {@link Git4McService} below a {@code @TempDir} save path to prove the
 * persisted v3 metadata round trip and the restart restore.  The material
 * prompt validates against the block registry at the GUI boundary and
 * persists only the normalized registry ID; the level and size prompts shape-
 * parse their answers here and leave every ceiling to the metadata store.
 * Actual client rendering of the menus remains real-client verification.
 *
 * <p>Task 35 design change (2027-01-01): the Base configuration sub-menu
 * carries the direct "No platform" selection (slot 14) and the material
 * prompt accepts the reserved 'none' token — both persist the
 * {@link DimensionMetadata#NO_PLATFORM_MATERIAL} sentinel.  The
 * "Initialize repository" creation flow (name &rarr; material &rarr; base
 * dimensions, empty answers keeping the defaults) is pinned against a
 * mocked facade: the shared apply step persists the configuration before the
 * workspace is initialized.</p>
 */
class Git4McGuiBaseConfigTest {
    private static final UUID PLAYER_UUID =
            UUID.fromString("24b1c9d0-0000-4000-8000-000000000036");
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
        bindBaseConfigGuiItemComponents();
    }

    /**
     * Binds empty data-component prototypes for every item the driven menus
     * render — the workspace menu, the Base configuration sub-menu, and the
     * anvil placeholder paper — mirroring {@code Git4McGuiRepositoryIconTest}.
     */
    private static void bindBaseConfigGuiItemComponents() {
        Set<Item> menuItems = Set.of(
                // The workspace menu actions and navigation.
                Items.EMERALD, Items.ANVIL, Items.BOOK, Items.REDSTONE, Items.FIREWORK_ROCKET,
                Items.KNOWLEDGE_BOOK, Items.STRUCTURE_BLOCK, Items.STRUCTURE_VOID,
                Items.LANTERN, Items.CHEST, Items.GRASS_BLOCK, Items.ENDER_PEARL,
                Items.ARROW, Items.BARRIER, Items.WRITABLE_BOOK, Items.PAPER, Items.TNT,
                // Task 35: the base configuration entry, sub-menu actions,
                // and the anvil placeholder.
                Items.BRICKS, Items.STONE, Items.LADDER, Items.MAP,
                // Task 35 design change (2027-01-01): the empty main menu's
                // Schematic HTTP compass (the creation-flow entry point).
                Items.COMPASS);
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
        // The flows parse block identifiers against the real built-in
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
    void workspaceMenuCarriesTheBaseConfigurationActionAndOpensTheSubMenu() {
        Git4McService mocked = baseConfigMockService();
        Git4McGui.openWorkspace(player, mocked, buildContext, "demo");
        GitChestMenu workspace = materializedMenu(0, 1);

        // Slot 8 carries the base configuration entry with the persisted
        // values in its lore.
        assertEquals(Items.BRICKS, workspace.getItem(8).getItem());
        assertEquals("Base configuration", customName(workspace.getItem(8)));
        List<String> entryLore = lore(workspace.getItem(8));
        assertTrue(entryLore.stream().anyMatch(line ->
                line.equals("Foundation material: minecraft:stone")), entryLore::toString);
        assertTrue(entryLore.stream().anyMatch(line ->
                line.equals("Foundation Y level: 32")));
        assertTrue(entryLore.stream().anyMatch(line ->
                line.equals("Base size: 32 x 128 x 32")));

        // The click opens the Base configuration sub-menu.
        workspace.clicked(8, 0, ContainerInput.PICKUP, player);
        GitChestMenu baseConfig = materializedMenu(1, 2);
        assertEquals(Items.BRICKS, baseConfig.getItem(10).getItem());
        assertEquals(Items.STONE, baseConfig.getItem(11).getItem());
        assertEquals(Items.LADDER, baseConfig.getItem(12).getItem());
        assertEquals(Items.MAP, baseConfig.getItem(13).getItem());
        assertEquals(Items.ARROW, baseConfig.getItem(22).getItem());
        assertEquals(Items.CHEST, baseConfig.getItem(23).getItem());
        assertTrue(lore(baseConfig.getItem(10)).stream().anyMatch(line ->
                line.equals("Foundation material: minecraft:stone")));
        // The material lore communicates the reset semantics.
        assertTrue(lore(baseConfig.getItem(11)).stream().anyMatch(line ->
                line.contains("An existing foundation is never rewritten")));

        // The back button returns to the workspace menu (menu #2).
        baseConfig.clicked(22, 0, ContainerInput.PICKUP, player);
        GitChestMenu back = materializedMenu(2, 3);
        assertEquals(Items.BRICKS, back.getItem(8).getItem());
    }

    @Test
    void materialPromptPersistsTheNormalizedIdAndRestoresAfterRestart() throws IOException {
        // The public sub-menu entry drives the flow directly: the workspace
        // menu materialization reads the live repository status, which only
        // a running server thread provides.
        Git4McGui.openBaseConfig(player, service, buildContext, "demo");
        // Menu #0: base configuration. Click 11 → #1: the material anvil
        // prompt.
        materializedMenu(0, 1).clicked(11, 0, ContainerInput.PICKUP, player);
        assertTrue(Git4McAnvilPrompt.isPending(player));

        // A block-state answer persists only the normalized registry ID;
        // the success message communicates the reset semantics, and the
        // callback reopens the sub-menu (#2) with the new value.
        submitAnvilValue(1, "minecraft:oak_stairs[facing=north]");
        assertFalse(Git4McAnvilPrompt.isPending(player));
        assertEquals(Optional.of("minecraft:oak_stairs"), service.foundationMaterial("demo"));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Set the foundation material of 'demo' to minecraft:oak_stairs.")));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("An existing foundation is never rewritten")));
        assertTrue(lore(materializedMenu(2, 3).getItem(10)).stream().anyMatch(line ->
                line.equals("Foundation material: minecraft:oak_stairs")));

        // The persisted state uses the v3 header and the ten-field row with
        // the normalized material.
        List<String> lines = Files.readAllLines(tempDir.resolve(STATE_FILE), StandardCharsets.UTF_8);
        assertEquals(2, lines.size());
        assertEquals("# git4mc dimension metadata v3", lines.get(0));
        assertEquals(DimensionMetadata.hashPoolIndex("demo") + "\tdemo\t0\t0\t0\t64\t256\t64"
                + "\t\tminecraft:oak_stairs", lines.get(1));

        // A fresh service below the same save — a server restart — restores
        // the material.
        Git4McCommands.close(server);
        service = Git4McCommands.service(server);
        assertEquals(Optional.of("minecraft:oak_stairs"), service.foundationMaterial("demo"));

        // An unresolvable answer is rejected at the GUI boundary without
        // changing the saved setting (sub-menu #3, anvil #4).
        Git4McGui.openBaseConfig(player, service, buildContext, "demo");
        materializedMenu(3, 4).clicked(11, 0, ContainerInput.PICKUP, player);
        submitAnvilValue(4, "minecraft:not_a_block");
        assertEquals(Optional.of("minecraft:oak_stairs"), service.foundationMaterial("demo"));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Invalid block state")));
    }

    @Test
    void levelAndSizePromptsDriveTheFacade() {
        Git4McService mocked = baseConfigMockService();
        Git4McGui.openWorkspace(player, mocked, buildContext, "demo");
        // #0 workspace, #1 base configuration.
        materializedMenu(0, 1).clicked(8, 0, ContainerInput.PICKUP, player);

        // Click 12 → #2: the Y level anvil prompt; "64" moves the level and
        // the success reopens the sub-menu (#3).
        materializedMenu(1, 2).clicked(12, 0, ContainerInput.PICKUP, player);
        submitAnvilValue(2, "64");
        verify(mocked).setFoundationYLevel("demo", 64);
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Set the foundation Y level of 'demo' to 64")));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("An existing foundation or build never moves")));

        // Click 13 on #3 → #4: the size anvil prompt; "32 128 32" sets the
        // size and reopens the sub-menu (#5).
        materializedMenu(3, 4).clicked(13, 0, ContainerInput.PICKUP, player);
        submitAnvilValue(4, "32 128 32");
        verify(mocked).setBaseSize("demo", new Vec3i(32, 128, 32));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Set the base size of 'demo' to 32 x 128 x 32")));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("An existing foundation or build never resizes")));

        // A malformed size answer (#6) is refused with a clear message; the
        // refused answer leaves no menu open, so the sub-menu is reopened
        // directly (#7) before the non-numeric level prompt (#8).  The
        // facade saw exactly one call each.
        materializedMenu(5, 6).clicked(13, 0, ContainerInput.PICKUP, player);
        submitAnvilValue(6, "32 128");
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Enter the base size as three whole numbers")));
        Git4McGui.openBaseConfig(player, mocked, buildContext, "demo");
        materializedMenu(7, 8).clicked(12, 0, ContainerInput.PICKUP, player);
        submitAnvilValue(8, "abc");
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("The foundation Y level must be a whole number")));
        verify(mocked, times(1)).setFoundationYLevel(anyString(), anyInt());
        verify(mocked, times(1)).setBaseSize(anyString(), any(Vec3i.class));
    }

    @Test
    void configSummaryRepeatsInChat() {
        Git4McService mocked = baseConfigMockService();
        Git4McGui.openWorkspace(player, mocked, buildContext, "demo");
        materializedMenu(0, 1).clicked(8, 0, ContainerInput.PICKUP, player);

        // Click 10 repeats the current summary in chat.
        materializedMenu(1, 2).clicked(10, 0, ContainerInput.PICKUP, player);
        List<String> chat = sentText(player);
        assertTrue(chat.stream().anyMatch(line ->
                line.equals("Base configuration of 'demo':")), chat::toString);
        assertTrue(chat.stream().anyMatch(line ->
                line.equals("Foundation material: minecraft:stone")));
        assertTrue(chat.stream().anyMatch(line -> line.equals("Foundation Y level: 32")));
        assertTrue(chat.stream().anyMatch(line -> line.equals("Base size: 32 x 128 x 32")));
    }

    @Test
    void baseConfigStaysOperatorGated() {
        Git4McService mocked = baseConfigMockService();

        // A player below the operator level cannot open the menus at all.
        when(player.permissions()).thenReturn(PermissionSet.NO_PERMISSIONS);
        Git4McGui.openWorkspace(player, mocked, buildContext, "demo");
        verify(player, never()).openMenu(any(MenuProvider.class));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("You do not have permission to use git4mc.")));

        // A menu left open across a permission loss cannot act: the
        // click-time re-check refuses it (the BlockIgnoreTest pattern).
        when(player.permissions()).thenReturn(PermissionSet.ALL_PERMISSIONS);
        Git4McGui.openWorkspace(player, mocked, buildContext, "demo");
        GitChestMenu workspace = materializedMenu(0, 1);
        when(player.permissions()).thenReturn(PermissionSet.NO_PERMISSIONS);
        workspace.clicked(8, 0, ContainerInput.PICKUP, player);
        verify(player, times(1)).openMenu(any(MenuProvider.class));
        verify(mocked, never()).setFoundationMaterial(anyString(), anyString());
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("You do not have permission")));
    }

    @Test
    void levelAndSizePersistThroughTheRealService() throws IOException {
        // The public sub-menu entry drives the flow directly: the workspace
        // menu materialization reads the live repository status, which only
        // a running server thread provides.
        Git4McGui.openBaseConfig(player, service, buildContext, "demo");
        // #0 sub-menu; click 13 → #1: the size anvil. "32 128 32" sets the
        // size and reopens the sub-menu (#2), which feeds the level prompt
        // (#3); "64" moves the origin Y and reopens the sub-menu (#4).
        materializedMenu(0, 1).clicked(13, 0, ContainerInput.PICKUP, player);
        submitAnvilValue(1, "32 128 32");
        materializedMenu(2, 3).clicked(12, 0, ContainerInput.PICKUP, player);
        submitAnvilValue(3, "64");

        assertEquals(new DimensionMetadata.Bounds(
                new BlockPos(0, 64, 0), new Vec3i(32, 128, 32)),
                service.workspaceBounds("demo").orElseThrow());
        // The reopened sub-menu (#4) shows the new values.
        GitChestMenu reopened = materializedMenu(4, 5);
        assertTrue(lore(reopened.getItem(10)).stream().anyMatch(line ->
                line.equals("Foundation Y level: 64")));
        assertTrue(lore(reopened.getItem(10)).stream().anyMatch(line ->
                line.equals("Base size: 32 x 128 x 32")));

        // The persisted v3 row carries the configured bounds.
        List<String> lines = Files.readAllLines(tempDir.resolve(STATE_FILE), StandardCharsets.UTF_8);
        assertEquals(2, lines.size());
        assertEquals("# git4mc dimension metadata v3", lines.get(0));
        assertEquals(DimensionMetadata.hashPoolIndex("demo") + "\tdemo\t0\t64\t0\t32\t128\t32\t\t",
                lines.get(1));

        // A fresh service below the same save restores the bounds.
        Git4McCommands.close(server);
        service = Git4McCommands.service(server);
        assertEquals(new DimensionMetadata.Bounds(
                new BlockPos(0, 64, 0), new Vec3i(32, 128, 32)),
                service.workspaceBounds("demo").orElseThrow());
    }

    @Test
    void noPlatformMenuItemPersistsTheSentinelAndRendersItInTheLore() {
        Git4McGui.openBaseConfig(player, service, buildContext, "demo");
        GitChestMenu baseConfig = materializedMenu(0, 1);
        // Slot 14 carries the direct "No platform" selection — the GUI
        // counterpart of the 'foundation material none' command form.
        assertEquals(Items.BARRIER, baseConfig.getItem(14).getItem());
        assertEquals("No platform", customName(baseConfig.getItem(14)));
        assertTrue(lore(baseConfig.getItem(14)).stream().anyMatch(line ->
                line.equals("The workspace bottom stays air;")),
                "the no-platform lore must describe the air bottom");

        baseConfig.clicked(14, 0, ContainerInput.PICKUP, player);
        assertEquals(Optional.of(DimensionMetadata.NO_PLATFORM_MATERIAL),
                service.foundationMaterial("demo"));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Set the foundation of 'demo' to no platform")));
        // The callback reopens the sub-menu (#1) with the sentinel rendering.
        GitChestMenu reopened = materializedMenu(1, 2);
        assertTrue(lore(reopened.getItem(10)).stream().anyMatch(line ->
                line.equals("Foundation material: none (no platform)")));
    }

    @Test
    void materialPromptAcceptsTheNoneToken() {
        Git4McGui.openBaseConfig(player, service, buildContext, "demo");
        // #0 sub-menu; click 11 → #1: the material anvil prompt.
        materializedMenu(0, 1).clicked(11, 0, ContainerInput.PICKUP, player);
        assertTrue(Git4McAnvilPrompt.isPending(player));
        // The reserved 'none' answer persists the sentinel; the reopened
        // sub-menu (#2) renders it through the shared display.
        submitAnvilValue(1, "none");
        assertEquals(Optional.of(DimensionMetadata.NO_PLATFORM_MATERIAL),
                service.foundationMaterial("demo"));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Set the foundation of 'demo' to no platform")));
        assertTrue(lore(materializedMenu(2, 3).getItem(10)).stream().anyMatch(line ->
                line.equals("Foundation material: none (no platform)")));
    }

    @Test
    void theInitializeRepositoryFlowAsksForNameMaterialAndSize() {
        // The creation flow runs against a mocked facade: the prompts are
        // the acceptance criteria, and the shared apply step is observed
        // through the facade calls.
        PlayerSelectionSync.selection().clear(PLAYER_UUID);
        RepoManager mockedRepositories = mock(RepoManager.class);
        WorkspaceManager mockedWorkspaces = mock(WorkspaceManager.class);
        Git4McService mocked = mock(Git4McService.class);
        when(mocked.repositories()).thenReturn(mockedRepositories);
        when(mocked.workspaceManager()).thenReturn(mockedWorkspaces);
        when(mocked.status(anyString())).thenReturn(new StatusInfo(
                true, Set.of(), Set.of(), Set.of(), Set.of(),
                Set.of(), Set.of(), Set.of(), Set.of()));
        when(mocked.foundationMaterial("garden")).thenReturn(Optional.empty());
        when(mocked.workspaceBounds("garden")).thenReturn(Optional.empty());

        // No selection and no dimension: the empty main menu (#0) with the
        // "Initialize repository" creation entry at slot 12.
        Git4McGui.openMainMenu(player, mocked, buildContext);
        GitChestMenu empty = materializedMenu(0, 1);
        assertEquals(Items.WRITABLE_BOOK, empty.getItem(12).getItem());
        assertEquals("Initialize repository", customName(empty.getItem(12)));

        empty.clicked(12, 0, ContainerInput.PICKUP, player);
        // #1: the name prompt (required); #2: the material prompt (optional,
        // 'none' selects the sentinel); #3: the size prompt (optional, an
        // empty answer keeps the default dimensions).
        assertTrue(Git4McAnvilPrompt.isPending(player));
        submitAnvilValue(1, "garden");
        assertTrue(Git4McAnvilPrompt.isPending(player));
        submitAnvilValue(2, "none");
        assertTrue(Git4McAnvilPrompt.isPending(player));
        submitAnvilValue(3, "");

        // The shared apply step: the Git repository first, then the
        // configuration (the sentinel material; NO size override for the
        // empty answer), and only then the workspace initialization — so
        // the first foundation lay already uses the configuration.
        verify(mockedRepositories).createRepository("garden");
        verify(mocked).setFoundationMaterial("garden",
                DimensionMetadata.NO_PLATFORM_MATERIAL);
        verify(mocked, never()).setBaseSize(anyString(), any(Vec3i.class));
        verify(mockedWorkspaces).initializeWorkspace("garden");
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.equals("Initialized repository 'garden' and its workspace.")));
        // The flow ends in the new repository's workspace menu (#4).
        assertEquals("Base configuration",
                customName(materializedMenu(4, 5).getItem(8)));
    }

    /** A mocked service with a configured material and bounds for "demo". */
    private Git4McService baseConfigMockService() {
        Git4McService mocked = mock(Git4McService.class);
        when(mocked.foundationMaterial("demo")).thenReturn(Optional.of("minecraft:stone"));
        when(mocked.workspaceBounds("demo")).thenReturn(Optional.of(new DimensionMetadata.Bounds(
                new BlockPos(0, 32, 0), new Vec3i(32, 128, 32))));
        when(mocked.workspaceManager()).thenReturn(mock(WorkspaceManager.class));
        when(mocked.repositories()).thenReturn(mock(RepoManager.class));
        when(mocked.status(anyString())).thenReturn(new StatusInfo(
                true, Set.of(), Set.of(), Set.of(), Set.of(),
                Set.of(), Set.of(), Set.of(), Set.of()));
        return mocked;
    }

    /**
     * Materializes the menu shown to the player at the given 0-based
     * {@code openMenu} index and returns its real {@link GitChestMenu} (the
     * {@code Git4McGuiRepositoryIconTest} pattern).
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
     * 0-based {@code openMenu} index and submits {@code value} through it.
     */
    private void submitAnvilValue(int menuIndex, String value) {
        ArgumentCaptor<MenuProvider> provider = ArgumentCaptor.forClass(MenuProvider.class);
        verify(player, atLeast(menuIndex + 1)).openMenu(provider.capture());
        Inventory inventory = new Inventory(player, new EntityEquipment());
        Git4McAnvilMenu menu = (Git4McAnvilMenu) provider.getAllValues().get(menuIndex)
                .createMenu(menuIndex + 1, inventory, player);
        menu.setItemName(value);
        assertTrue(Git4McAnvilPrompt.allowsTake(menu, player));
        Git4McAnvilPrompt.complete(menu, player);
    }

    private static String customName(ItemStack stack) {
        return stack.getOrDefault(DataComponents.CUSTOM_NAME, Component.empty()).getString();
    }

    private static List<String> lore(ItemStack stack) {
        return stack.getOrDefault(DataComponents.LORE, ItemLore.EMPTY).lines().stream()
                .map(Component::getString).toList();
    }

    private List<String> sentText(ServerPlayer target) {
        ArgumentCaptor<Component> captor = ArgumentCaptor.forClass(Component.class);
        verify(target, atLeastOnce()).sendSystemMessage(captor.capture());
        return captor.getAllValues().stream().map(Component::getString).toList();
    }
}
