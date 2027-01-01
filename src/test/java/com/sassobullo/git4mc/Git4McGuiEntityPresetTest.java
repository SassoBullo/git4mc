package com.sassobullo.git4mc;

import com.sassobullo.git4mc.gui.GitChestMenu;
import com.sassobullo.git4mc.gui.GitIgnoreMenu;
import com.sassobullo.git4mc.workspace.EntityPreset;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.Commands;
import net.minecraft.core.RegistryAccess;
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

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Task 48: the GUI exposure of the per-repository entity capture presets
 * inside the {@code .gitignore} menu.  The bottom-row slot 30 carries a
 * preset control (a spawner-icon button) which shows the repository's current
 * preset — name plus the command-side capture-policy wording — and cycles
 * none → items → all on a primary left-click.  Every click replaces the
 * previous selection (the presets are mutually exclusive), persists through
 * {@link Git4McService#setEntityPreset}, and re-renders the control in place.
 *
 * <p>The test styles follow {@link Git4McGuiBlockIgnoreTest}: item components
 * are bound in {@code @BeforeAll} BEFORE any menu is constructed (task 49
 * lesson), the mocked-service tests drive the real {@code Git4McGui} entry
 * point and real chest-menu clicks, and the real-service test runs against a
 * real {@link Git4McService} below a {@code @TempDir} save path to prove the
 * v1 state file round trip and the restart restore.  {@code ItemStack} does
 * not override {@code equals} — stacks are compared with
 * {@link ItemStack#isSameItemSameComponents} plus count.  Only a primary
 * left-click may change the preset, the operator permission is re-checked at
 * click time, and the task 47 move-out gesture keeps working alongside the
 * new control.</p>
 */
class Git4McGuiEntityPresetTest {
    private static final UUID PLAYER_UUID =
            UUID.fromString("24b1c9d0-0000-4000-8000-000000000032");
    private static final String PRESET_STATE_FILE = "git4mc/entity-presets.tsv";
    /** First player-inventory slot of the four-row ignore menu. */
    private static final int PLAYER_INV_SLOT = 36;
    /** The entity preset control's slot. */
    private static final int PRESET_SLOT = 30;

    @TempDir
    Path tempDir;

    private MinecraftServer server;
    private ServerPlayer player;
    private Git4McService service;
    private CommandBuildContext buildContext;
    /** The real inventory behind {@code player.getInventory()}. */
    private Inventory playerInventory;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        bindEntityPresetGuiItemComponents();
    }

    /**
     * Binds empty data-component prototypes for every item the driven ignore
     * menu renders (the {@code Git4McGuiBlockIgnoreTest} pattern: binding must
     * happen before any menu is constructed).
     */
    private static void bindEntityPresetGuiItemComponents() {
        Set<Item> menuItems = Set.of(
                Items.BARRIER, Items.WRITABLE_BOOK, Items.REDSTONE, Items.CHEST,
                Items.PAPER, Items.ARROW,
                // Task 48: the entity preset control and the entry item form
                // used by the move-out-alongside test.
                Items.SPAWNER, Items.STONE);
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
        // The move-out gesture materializes stacks into the player's real
        // inventory, so the mocked player carries a real one.
        playerInventory = new Inventory(player, new EntityEquipment());
        when(player.getInventory()).thenReturn(playerInventory);
        buildContext = Commands.createValidationContext(
                RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
    }

    @AfterEach
    void tearDown() {
        Git4McTextInput.clear();
        Git4McAnvilPrompt.clear();
        Git4McCommands.close(server);
    }

    // ------------------------------------------------------------------
    // Current-preset display
    // ------------------------------------------------------------------

    @Test
    void ignoreMenuShowsTheCurrentEntityPreset() {
        Git4McService mocked = presetMockService(List.of(), EntityPreset.ITEMS);
        Git4McGui.openBlockIgnores(player, mocked, buildContext, "demo");
        GitIgnoreMenu ignore = materializedIgnoreMenu(0);

        ItemStack control = ignore.getItem(PRESET_SLOT);
        assertEquals(Items.SPAWNER, control.getItem());
        assertEquals("Entity preset: items", customName(control));
        List<Component> lore = lore(control);
        // The capture-policy wording matches the command side exactly.
        assertEquals("new captures omit dropped item entities.", lore.get(0).getString());
        assertTrue(lore.get(1).getString()
                .contains("Players are never captured under any preset"));
        assertTrue(lore.get(1).getString().contains("existing snapshots keep entities"));
        assertEquals("Click to switch to all: new captures omit every non-player entity",
                lore.get(2).getString());
        // Rendering alone sends nothing to chat.
        verify(player, never()).sendSystemMessage(any());
    }

    // ------------------------------------------------------------------
    // Cycling and persistence
    // ------------------------------------------------------------------

    @Test
    void presetClickCyclesToTheNextPresetAndPersistsIt() {
        Git4McService mocked = presetMockService(List.of(), EntityPreset.NONE);
        Git4McGui.openBlockIgnores(player, mocked, buildContext, "demo");
        GitIgnoreMenu ignore = materializedIgnoreMenu(0);

        ignore.clicked(PRESET_SLOT, 0, ContainerInput.PICKUP, player);

        // The selection replaced the previous one (mutual exclusivity) and
        // persisted immediately through the service.
        verify(mocked).setEntityPreset("demo", EntityPreset.ITEMS);
        assertTrue(sentText(player).stream().anyMatch(line -> line.equals(
                "Set the entity preset of 'demo' to items: new captures omit dropped item"
                + " entities; existing snapshots keep them.")));
        // The control re-rendered in place: it shows the new preset and the
        // next step of the cycle.
        assertEquals("Entity preset: items", customName(ignore.getItem(PRESET_SLOT)));
        assertEquals("Click to switch to all: new captures omit every non-player entity",
                lore(ignore.getItem(PRESET_SLOT)).get(2).getString());
    }

    @Test
    void presetCycleIsMutuallyExclusiveNoneItemsAllNone() {
        Git4McService mocked = presetMockService(List.of(), EntityPreset.NONE);
        Git4McGui.openBlockIgnores(player, mocked, buildContext, "demo");
        GitIgnoreMenu ignore = materializedIgnoreMenu(0);

        ignore.clicked(PRESET_SLOT, 0, ContainerInput.PICKUP, player);
        ignore.clicked(PRESET_SLOT, 0, ContainerInput.PICKUP, player);
        ignore.clicked(PRESET_SLOT, 0, ContainerInput.PICKUP, player);

        // Exactly three selections, in cycle order; every one replaced the
        // previous — the store keeps a single preset, never a combination.
        ArgumentCaptor<EntityPreset> captor = ArgumentCaptor.forClass(EntityPreset.class);
        verify(mocked, times(3)).setEntityPreset(eq("demo"), captor.capture());
        assertEquals(List.of(EntityPreset.ITEMS, EntityPreset.ALL, EntityPreset.NONE),
                captor.getAllValues());
        // Back at the default: the control shows none and points at items.
        assertEquals("Entity preset: none", customName(ignore.getItem(PRESET_SLOT)));
        assertEquals("Click to switch to items: new captures omit dropped item entities",
                lore(ignore.getItem(PRESET_SLOT)).get(2).getString());
    }

    // ------------------------------------------------------------------
    // Invariants: click-time permission, primary-left-click only
    // ------------------------------------------------------------------

    @Test
    void presetClickAfterPermissionLossIsRejectedAtClickTime() {
        // Changing the capture policy is a sensitive GUI action: a menu left
        // open after a permission loss refuses the click.
        Git4McService mocked = presetMockService(List.of(), EntityPreset.NONE);
        Git4McGui.openBlockIgnores(player, mocked, buildContext, "demo");
        GitIgnoreMenu ignore = materializedIgnoreMenu(0);

        when(player.permissions()).thenReturn(PermissionSet.NO_PERMISSIONS);
        ignore.clicked(PRESET_SLOT, 0, ContainerInput.PICKUP, player);

        verify(mocked, never()).setEntityPreset(anyString(), any(EntityPreset.class));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("You do not have permission")));
        // The displayed preset is untouched.
        assertEquals("Entity preset: none", customName(ignore.getItem(PRESET_SLOT)));
    }

    @Test
    void nonPrimaryClicksNeverChangeTheEntityPreset() {
        Git4McService mocked = presetMockService(List.of(), EntityPreset.NONE);
        Git4McGui.openBlockIgnores(player, mocked, buildContext, "demo");
        GitIgnoreMenu ignore = materializedIgnoreMenu(0);

        // Drags, double-clicks, middle- and right-clicks, quick moves,
        // clones, throws, and pickup-all never perform the change.
        ignore.clicked(PRESET_SLOT, 1, ContainerInput.PICKUP, player);
        ignore.clicked(PRESET_SLOT, 2, ContainerInput.PICKUP, player);
        ignore.clicked(PRESET_SLOT, 0, ContainerInput.QUICK_MOVE, player);
        ignore.clicked(PRESET_SLOT, 0, ContainerInput.CLONE, player);
        ignore.clicked(PRESET_SLOT, 0, ContainerInput.THROW, player);
        ignore.clicked(PRESET_SLOT, 0, ContainerInput.PICKUP_ALL, player);

        verify(mocked, never()).setEntityPreset(anyString(), any(EntityPreset.class));
        assertEquals("Entity preset: none", customName(ignore.getItem(PRESET_SLOT)));
        // Only the ignore menu itself was ever opened.
        verify(player, times(1)).openMenu(any(MenuProvider.class));
    }

    // ------------------------------------------------------------------
    // The task 47 move-out gesture keeps working alongside the control
    // ------------------------------------------------------------------

    @Test
    void moveOutStillWorksAlongsideThePresetControl() {
        Git4McService mocked = presetMockService(List.of("minecraft:stone"), EntityPreset.NONE);
        Git4McGui.openBlockIgnores(player, mocked, buildContext, "demo");
        GitIgnoreMenu ignore = materializedIgnoreMenu(0);

        // The entry's display representation, for the stack comparison below.
        ItemStack display = ignore.getItem(0).copy();

        ignore.clicked(0, 0, ContainerInput.PICKUP, player);
        assertTrue(ignore.isHolding());
        ignore.clicked(PLAYER_INV_SLOT, 0, ContainerInput.PICKUP, player);

        // The move-out removed exactly its rule and materialized the entry.
        verify(mocked).removeIgnoredBlock("demo", "minecraft:stone");
        assertEquals(1, countStacks(playerInventory, Items.STONE));
        // ItemStack does not override equals: compare item + components and
        // the count explicitly.
        ItemStack materialized = firstStackOf(playerInventory, Items.STONE);
        assertTrue(ItemStack.isSameItemSameComponents(display, materialized));
        assertEquals(1, materialized.getCount());

        // The preset control was untouched by the gesture.
        verify(mocked, never()).setEntityPreset(anyString(), any(EntityPreset.class));
        assertEquals("Entity preset: none", customName(ignore.getItem(PRESET_SLOT)));
    }

    @Test
    void presetSlotClickWhileHoldingAbortsTheMoveOutWithoutCycling() {
        // While an entry is held, every click except the two move-out
        // gestures aborts the hold — including a click on the preset control,
        // which must not cycle the preset either.
        Git4McService mocked = presetMockService(List.of("minecraft:stone"), EntityPreset.NONE);
        Git4McGui.openBlockIgnores(player, mocked, buildContext, "demo");
        GitIgnoreMenu ignore = materializedIgnoreMenu(0);

        ignore.clicked(0, 0, ContainerInput.PICKUP, player);
        assertTrue(ignore.isHolding());
        ignore.clicked(PRESET_SLOT, 0, ContainerInput.PICKUP, player);

        assertFalse(ignore.isHolding());
        verify(mocked, never()).setEntityPreset(anyString(), any(EntityPreset.class));
        verify(mocked, never()).removeIgnoredBlock(anyString(), anyString());
        // The entry is back in its slot.
        assertEquals("minecraft:stone", customName(ignore.getItem(0)));
    }

    // ------------------------------------------------------------------
    // Empty and overflow states are unaffected
    // ------------------------------------------------------------------

    @Test
    void emptyAndOverflowStatesKeepThePresetControl() {
        // Empty state: the barrier replaces the entries, the control stays.
        Git4McService mocked = presetMockService(List.of(), EntityPreset.ALL);
        Git4McGui.openBlockIgnores(player, mocked, buildContext, "demo");
        GitIgnoreMenu ignore = materializedIgnoreMenu(0);

        assertEquals(Items.BARRIER, ignore.getItem(0).getItem());
        assertEquals(".gitignore is empty", customName(ignore.getItem(0)));
        assertEquals("Entity preset: all", customName(ignore.getItem(PRESET_SLOT)));
        assertEquals("Click to switch to none: new captures include every non-player entity",
                lore(ignore.getItem(PRESET_SLOT)).get(2).getString());

        // Overflow state: 30 unresolvable ids — the first 27 render as
        // placeholders, 3 go to chat, and the control is unaffected.
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            ids.add("demo:block_" + i);
        }
        Git4McService overflowed = presetMockService(ids, EntityPreset.ITEMS);
        Git4McGui.openBlockIgnores(player, overflowed, buildContext, "demo");
        GitIgnoreMenu ignore2 = materializedIgnoreMenu(1);

        assertEquals("3 more in chat", customName(ignore2.getItem(31)));
        assertEquals("Entity preset: items", customName(ignore2.getItem(PRESET_SLOT)));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("only 27 fit in the container")));
    }

    // ------------------------------------------------------------------
    // Real-service persistence: state file, mutual exclusivity, restart
    // ------------------------------------------------------------------

    @Test
    void presetChangePersistsToTheStoreAndRestoresAfterRestart() throws Exception {
        service.repositories().createRepository("other");
        Git4McGui.openBlockIgnores(player, service, buildContext, "demo");
        GitIgnoreMenu ignore = materializedIgnoreMenu(0);

        // First click: none → items, persisted immediately.
        ignore.clicked(PRESET_SLOT, 0, ContainerInput.PICKUP, player);
        assertEquals(EntityPreset.ITEMS, service.entityPreset("demo"));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.startsWith("Set the entity preset of 'demo' to items")));

        Path stateFile = tempDir.resolve(PRESET_STATE_FILE);
        assertEquals(List.of("# git4mc entity presets v1", "demo\titems"),
                Files.readAllLines(stateFile, StandardCharsets.UTF_8));

        // Mutually exclusive: the second click replaces the selection.
        ignore.clicked(PRESET_SLOT, 0, ContainerInput.PICKUP, player);
        assertEquals(EntityPreset.ALL, service.entityPreset("demo"));
        assertEquals(List.of("# git4mc entity presets v1", "demo\tall"),
                Files.readAllLines(stateFile, StandardCharsets.UTF_8));

        // Per repository: the untouched repository keeps the default none.
        assertEquals(EntityPreset.NONE, service.entityPreset("other"));

        // A fresh service below the same save — a server restart — restores
        // the stored preset.
        Git4McCommands.close(server);
        Git4McService restarted = Git4McCommands.service(server);
        assertEquals(EntityPreset.ALL, restarted.entityPreset("demo"));
        assertEquals(EntityPreset.NONE, restarted.entityPreset("other"));
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    /**
     * A mocked service whose ignore list and entity preset actually change,
     * so the in-place re-renders after a move-out or a preset click observe
     * the new state.
     */
    private Git4McService presetMockService(List<String> initialIgnored, EntityPreset initialPreset) {
        Git4McService mocked = mock(Git4McService.class);
        List<String> ignored = new ArrayList<>(initialIgnored);
        AtomicReference<EntityPreset> preset = new AtomicReference<>(initialPreset);
        when(mocked.ignoredBlocks("demo")).thenAnswer(invocation -> List.copyOf(ignored));
        when(mocked.entityPreset("demo")).thenAnswer(invocation -> preset.get());
        doAnswer(invocation -> {
            preset.set(invocation.getArgument(1));
            return null;
        }).when(mocked).setEntityPreset(eq("demo"), any(EntityPreset.class));
        doAnswer(invocation -> {
            ignored.remove((String) invocation.getArgument(1));
            return null;
        }).when(mocked).removeIgnoredBlock(eq("demo"), anyString());
        return mocked;
    }

    /**
     * Materializes the ignore menu shown to the player at the given 0-based
     * {@code openMenu} index and returns its real menu (the
     * {@code Git4McGuiBlockIgnoreTest} pattern).
     */
    private GitIgnoreMenu materializedIgnoreMenu(int menuIndex) {
        ArgumentCaptor<MenuProvider> provider = ArgumentCaptor.forClass(MenuProvider.class);
        verify(player, atLeast(menuIndex + 1)).openMenu(provider.capture());
        Inventory inventory = new Inventory(player, new EntityEquipment());
        GitChestMenu menu = (GitChestMenu) provider.getAllValues().get(menuIndex)
                .createMenu(menuIndex + 1, inventory, player);
        return (GitIgnoreMenu) menu;
    }

    private static String customName(ItemStack stack) {
        Component name = stack.get(DataComponents.CUSTOM_NAME);
        return name == null ? null : name.getString();
    }

    private static List<Component> lore(ItemStack stack) {
        return stack.getOrDefault(DataComponents.LORE, ItemLore.EMPTY).lines();
    }

    private static int countStacks(Inventory inventory, Item item) {
        int count = 0;
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            if (inventory.getItem(i).getItem() == item) {
                count++;
            }
        }
        return count;
    }

    private static ItemStack firstStackOf(Inventory inventory, Item item) {
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            if (inventory.getItem(i).getItem() == item) {
                return inventory.getItem(i);
            }
        }
        return ItemStack.EMPTY;
    }

    private List<String> sentText(ServerPlayer target) {
        ArgumentCaptor<Component> captor = ArgumentCaptor.forClass(Component.class);
        verify(target, atLeastOnce()).sendSystemMessage(captor.capture());
        return captor.getAllValues().stream().map(Component::getString).toList();
    }
}
