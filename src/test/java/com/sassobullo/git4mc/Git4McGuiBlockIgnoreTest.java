package com.sassobullo.git4mc;

import com.sassobullo.git4mc.gui.Git4McAnvilMenu;
import com.sassobullo.git4mc.gui.GitChestMenu;
import com.sassobullo.git4mc.gui.GitIgnoreMenu;
import com.sassobullo.git4mc.repo.RepoInfo;
import com.sassobullo.git4mc.repo.RepoManager;
import com.sassobullo.git4mc.repo.StatusInfo;
import com.sassobullo.git4mc.workspace.EntityPreset;
import com.sassobullo.git4mc.workspace.WorkspaceManager;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.Commands;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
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

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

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
 * Tasks 30, 46, and 47: the GUI {@code .gitignore} feature.  The workspace
 * menu carries the action at slot 24 (task 46 wording: the display name is
 * {@code .gitignore}, mirroring the {@code /git4mc gitignore} command
 * subtree), and the ignore menu is a container-first GUI (task 47): ignored
 * blocks render as virtual item entries in slots 0..26, chat carries only
 * the entries that do not fit, and the move-out gesture — pick an entry up
 * with a primary left-click, then drop it onto the player-inventory area —
 * removes exactly that one rule and persists it immediately.
 *
 * <p>The test styles follow the existing precedents: the mocked-service
 * tests drive real {@code Git4McGui} entry points and real chest-menu
 * clicks (the {@code Git4McGuiRepositoryIconTest} pattern), and the
 * real-service tests run against a real {@link Git4McService} below a
 * {@code @TempDir} save path to prove the persisted v1 format round trip and
 * the restart restore.  Only a primary left-click may trigger an action or
 * pick an entry up, every removal-type action re-checks the operator
 * permission when clicked, and no path ever spawns an item entity, alters a
 * live block, or duplicates an entry or rule.</p>
 *
 * <p>Task 49 moved the add/remove block-id prompts from chat to the anvil
 * GUI ({@link Git4McAnvilPrompt}): the id is typed into the anvil and
 * submitted by taking the result item; the remove prompt advertises the
 * first currently-ignored id as its suggestion. The move-out gesture and
 * the container rendering are untouched.</p>
 */
class Git4McGuiBlockIgnoreTest {
    private static final UUID PLAYER_UUID =
            UUID.fromString("24b1c9d0-0000-4000-8000-000000000031");
    private static final String STATE_FILE = "git4mc/block-ignores.tsv";
    /** First player-inventory slot of the four-row ignore menu. */
    private static final int PLAYER_INV_SLOT = 36;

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
        bindIgnoreGuiItemComponents();
    }

    /**
     * Binds empty data-component prototypes for every item the driven menus
     * render, mirroring {@code Git4McGuiRepositoryIconTest}: the tests only
     * assert item identity per slot, so empty prototypes are sufficient.
     * Task 47 adds the entry item forms (stone, dirt, oak stairs) and the
     * dirt stacks used to fill the inventory in the full-inventory test.
     */
    private static void bindIgnoreGuiItemComponents() {
        Set<Item> menuItems = Set.of(
                Items.EMERALD, Items.ANVIL, Items.BOOK, Items.REDSTONE, Items.FIREWORK_ROCKET,
                Items.KNOWLEDGE_BOOK, Items.STRUCTURE_BLOCK, Items.LANTERN, Items.CHEST,
                Items.GRASS_BLOCK, Items.ENDER_PEARL, Items.STRUCTURE_VOID, Items.ARROW,
                Items.BARRIER, Items.WRITABLE_BOOK, Items.PAPER,
                // Task 38: the workspace menu now renders the delete action.
                Items.TNT,
                // Task 47: .gitignore entry item forms and inventory filler.
                Items.STONE, Items.DIRT, Items.OAK_STAIRS,
                // Task 48: the entity preset control renders in the ignore menu.
                Items.SPAWNER,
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
        // The move-out gesture materializes stacks into the player's real
        // inventory, so the mocked player carries a real one.
        playerInventory = new Inventory(player, new EntityEquipment());
        when(player.getInventory()).thenReturn(playerInventory);
        // Ignore flows parse block identifiers against the real built-in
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

    // ------------------------------------------------------------------
    // Task 46: wording — the workspace entry and the prompt messages
    // ------------------------------------------------------------------

    @Test
    void workspaceMenuCarriesTheGitignoreActionAndOpensTheIgnoreMenu() {
        Git4McService mocked = ignoreMockService(List.of());
        Git4McGui.openWorkspace(player, mocked, buildContext, "demo");
        GitChestMenu workspace = materializedMenu(0, 1);

        // Slot 24 carries the .gitignore action (task 46 wording); the
        // neighbouring workspace actions and navigation are unchanged.
        assertEquals(Items.PAPER, workspace.getItem(24).getItem());
        assertEquals(".gitignore", customName(workspace.getItem(24)));
        assertEquals(Items.LANTERN, workspace.getItem(17).getItem());
        assertEquals(Items.CHEST, workspace.getItem(22).getItem());
        assertEquals(Items.ARROW, workspace.getItem(23).getItem());

        // A primary left-click opens the container-first ignore menu:
        // add/remove/clear actions and navigation in the bottom row, the
        // empty-state barrier in the entry area.
        workspace.clicked(24, 0, ContainerInput.PICKUP, player);
        GitIgnoreMenu ignore = materializedIgnoreMenu(1);
        assertEquals(Items.WRITABLE_BOOK, ignore.getItem(27).getItem());
        assertEquals(Items.REDSTONE, ignore.getItem(28).getItem());
        assertEquals(Items.CHEST, ignore.getItem(29).getItem());
        assertEquals(Items.ARROW, ignore.getItem(33).getItem());
        assertEquals(Items.CHEST, ignore.getItem(34).getItem());
        assertEquals(Items.BARRIER, ignore.getItem(0).getItem());
        assertEquals(".gitignore is empty", customName(ignore.getItem(0)));
    }

    @Test
    void ignoreAddPromptValidatesAtTheGuiBoundaryAndPersistsTheNormalizedId() {
        Git4McService mocked = ignoreMockService(List.of());
        openIgnoreMenu(mocked);

        // Clicking "Add to .gitignore" starts the anvil prompt (task 49),
        // and a valid block-state answer persists only the normalized block
        // registry ID: capture exclusion is whole-block, so block-state
        // properties are irrelevant and dropped like in the display-icon
        // flow. Menu order: workspace #0, ignore menu #1, anvil #2.
        materializedIgnoreMenu(1).clicked(27, 0, ContainerInput.PICKUP, player);
        assertTrue(Git4McAnvilPrompt.isPending(player));
        submitAnvilValue(2, "minecraft:oak_stairs[facing=north]");
        verify(mocked).addIgnoredBlock("demo", "minecraft:oak_stairs");
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Added minecraft:oak_stairs to the .gitignore of 'demo'")));
    }

    @Test
    void invalidIgnoreInputIsRejectedWithoutChangingTheList() {
        Git4McService mocked = ignoreMockService(List.of("minecraft:stone"));
        openIgnoreMenu(mocked);

        materializedIgnoreMenu(1).clicked(27, 0, ContainerInput.PICKUP, player);
        assertTrue(Git4McAnvilPrompt.isPending(player));
        submitAnvilValue(2, "minecraft:not_a_block");

        // The rejected answer never reaches the persisted list; the take
        // still consumed the prompt (the error replaces the cancel path).
        verify(mocked, never()).addIgnoredBlock(anyString(), anyString());
        assertFalse(Git4McAnvilPrompt.isPending(player));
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

        materializedIgnoreMenu(1).clicked(28, 0, ContainerInput.PICKUP, player);
        assertTrue(Git4McAnvilPrompt.isPending(player));
        // Task 49: the remove prompt suggests the first currently-ignored
        // id — exactly the set of valid removal targets.
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.equals("Suggestion: minecraft:not_a_real_block")));
        submitAnvilValue(2, "minecraft:not_a_real_block");
        verify(mocked).removeIgnoredBlock("demo", "minecraft:not_a_real_block");
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Removed minecraft:not_a_real_block from the .gitignore of 'demo'")));
    }

    @Test
    void ignoreRemoveOfAnUnlistedIdChangesNothing() {
        Git4McService mocked = ignoreMockService(List.of("minecraft:stone"));
        openIgnoreMenu(mocked);

        materializedIgnoreMenu(1).clicked(28, 0, ContainerInput.PICKUP, player);
        assertTrue(Git4McAnvilPrompt.isPending(player));
        submitAnvilValue(2, "minecraft:dirt");
        verify(mocked, never()).removeIgnoredBlock(anyString(), anyString());
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("The .gitignore of 'demo' does not contain minecraft:dirt")));
    }

    // ------------------------------------------------------------------
    // Task 47: container rendering, empty state, and chat overflow
    // ------------------------------------------------------------------

    @Test
    void ignoreListRendersEntriesInTheContainerNotChat() {
        Git4McService mocked = ignoreMockService(List.of("minecraft:dirt", "minecraft:stone"));
        openIgnoreMenu(mocked);
        GitIgnoreMenu ignore = materializedIgnoreMenu(1);

        // The entries are item representations in the container, named with
        // the stored identifiers...
        assertEquals(Items.DIRT, ignore.getItem(0).getItem());
        assertEquals("minecraft:dirt", customName(ignore.getItem(0)));
        assertEquals(Items.STONE, ignore.getItem(1).getItem());
        assertEquals("minecraft:stone", customName(ignore.getItem(1)));
        assertTrue(ignore.getItem(2).isEmpty());
        List<Component> lore = lore(ignore.getItem(1));
        assertEquals("New captures of 'demo' omit this block", lore.get(0).getString());
        assertTrue(lore.get(1).getString().startsWith("Click to pick up"));

        // ...not chat lines: opening the menu sent nothing at all.
        verify(player, never()).sendSystemMessage(any());
    }

    @Test
    void ignoreMenuShowsTheEmptyStateWithoutChat() {
        Git4McService mocked = ignoreMockService(List.of());
        openIgnoreMenu(mocked);
        GitIgnoreMenu ignore = materializedIgnoreMenu(1);

        assertEquals(Items.BARRIER, ignore.getItem(0).getItem());
        assertEquals(".gitignore is empty", customName(ignore.getItem(0)));
        assertTrue(lore(ignore.getItem(0)).get(0).getString()
                .contains("New captures in 'demo' include every block"));
        verify(player, never()).sendSystemMessage(any());
    }

    @Test
    void ignoreClearResetsTheListAndRendersTheEmptyStateInPlace() {
        Git4McService mocked = statefulIgnoreMockService(List.of("minecraft:dirt", "minecraft:stone"));
        openIgnoreMenu(mocked);
        GitIgnoreMenu ignore = materializedIgnoreMenu(1);

        ignore.clicked(29, 0, ContainerInput.PICKUP, player);
        verify(mocked).clearIgnoredBlocks("demo");
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Cleared the .gitignore of 'demo'")));
        // The menu re-renders in place: the empty state replaces the entries.
        assertEquals(Items.BARRIER, ignore.getItem(0).getItem());
        assertEquals(".gitignore is empty", customName(ignore.getItem(0)));
        assertTrue(ignore.getItem(1).isEmpty());
    }

    @Test
    void ignoreListOverflowGoesToChat() {
        // Thirty unresolvable identifiers: the first 27 render as barrier
        // placeholders in the container, the remaining 3 go to chat.
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            ids.add("demo:block_" + i);
        }
        Git4McService mocked = ignoreMockService(ids);
        openIgnoreMenu(mocked);
        GitIgnoreMenu ignore = materializedIgnoreMenu(1);

        for (int slot = 0; slot < 27; slot++) {
            assertEquals(Items.BARRIER, ignore.getItem(slot).getItem(),
                    "slot " + slot + " must render the placeholder entry");
            assertEquals("demo:block_" + slot, customName(ignore.getItem(slot)));
        }
        // The overflow indicator names the number of chat-only entries.
        assertEquals(Items.PAPER, ignore.getItem(31).getItem());
        assertEquals("3 more in chat", customName(ignore.getItem(31)));

        List<String> lines = sentText(player);
        assertTrue(lines.stream().anyMatch(line ->
                line.contains("only 27 fit in the container")));
        assertTrue(lines.stream().anyMatch(line -> line.equals("demo:block_27")));
        assertTrue(lines.stream().anyMatch(line -> line.equals("demo:block_28")));
        assertTrue(lines.stream().anyMatch(line -> line.equals("demo:block_29")));
        // Fitting entries stay in the container; chat never repeats them.
        assertFalse(lines.stream().anyMatch(line -> line.equals("demo:block_0")));
    }

    @Test
    void ignoreOverflowIndicatorRelistsTheOverflowInChat() {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            ids.add("demo:block_" + i);
        }
        Git4McService mocked = ignoreMockService(ids);
        openIgnoreMenu(mocked);
        GitIgnoreMenu ignore = materializedIgnoreMenu(1);

        ignore.clicked(31, 0, ContainerInput.PICKUP, player);
        List<String> lines = sentText(player);
        // The open and the indicator click each listed the overflow once.
        assertEquals(2, lines.stream()
                .filter(line -> line.contains("only 27 fit in the container")).count());
        assertEquals(2, lines.stream().filter(line -> line.equals("demo:block_29")).count());
        verify(mocked, never()).removeIgnoredBlock(anyString(), anyString());
    }

    // ------------------------------------------------------------------
    // Task 47: the move-out gesture
    // ------------------------------------------------------------------

    @Test
    void ignoreEntryMoveOutRemovesExactlyTheRuleAndMaterializesTheStack() {
        Git4McService mocked = statefulIgnoreMockService(
                List.of("minecraft:stone", "minecraft:dirt"));
        openIgnoreMenu(mocked);
        GitIgnoreMenu ignore = materializedIgnoreMenu(1);

        // Pick up the stone entry with a primary left-click...
        ignore.clicked(0, 0, ContainerInput.PICKUP, player);
        assertTrue(ignore.isHolding());
        assertEquals(0, ignore.getHeldSlot());
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.startsWith("Picked up 'minecraft:stone'")));
        // ...the held variant carries the gesture lore...
        assertTrue(lore(ignore.getItem(0)).get(0).getString().startsWith("Held —"));

        // ...then drop it onto the player-inventory area.
        ignore.clicked(PLAYER_INV_SLOT, 0, ContainerInput.PICKUP, player);
        assertFalse(ignore.isHolding());
        verify(mocked, times(1)).removeIgnoredBlock("demo", "minecraft:stone");
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Removed minecraft:stone from the .gitignore of 'demo'")));

        // Exactly one materialized stack of count 1 — no duplication.
        assertEquals(1, countStacks(playerInventory, Items.STONE));
        // The in-place re-render keeps only the remaining entry.
        assertEquals(Items.DIRT, ignore.getItem(0).getItem());
        assertEquals("minecraft:dirt", customName(ignore.getItem(0)));
        assertTrue(ignore.getItem(1).isEmpty());
    }

    @Test
    void ignoreEntryMoveOutWithFullInventoryKeepsTheRule() {
        Git4McService mocked = statefulIgnoreMockService(List.of("minecraft:stone"));
        // Fill every inventory slot with a full dirt stack: the stone entry
        // has nowhere to go.
        for (int i = 0; i < playerInventory.getContainerSize(); i++) {
            playerInventory.setItem(i, new ItemStack(Items.DIRT, 64));
        }
        openIgnoreMenu(mocked);
        GitIgnoreMenu ignore = materializedIgnoreMenu(1);

        ignore.clicked(0, 0, ContainerInput.PICKUP, player);
        ignore.clicked(PLAYER_INV_SLOT, 0, ContainerInput.PICKUP, player);

        // The rule was kept, the entry returned to its slot, and the
        // inventory gained nothing.
        assertFalse(ignore.isHolding());
        verify(mocked, never()).removeIgnoredBlock(anyString(), anyString());
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Your inventory is full")));
        assertEquals(Items.STONE, ignore.getItem(0).getItem());
        assertEquals("minecraft:stone", customName(ignore.getItem(0)));
        for (int i = 0; i < playerInventory.getContainerSize(); i++) {
            assertTrue(playerInventory.getItem(i).is(Items.DIRT.asItem())
                    && playerInventory.getItem(i).getCount() == 64);
        }
    }

    @Test
    void ignoreEntryMoveOutRechecksTheOperatorPermissionAtClickTime() {
        // A menu left open across a permission loss cannot perform the
        // removal: the drop click is refused and the entry returns.
        Git4McService mocked = statefulIgnoreMockService(List.of("minecraft:stone"));
        openIgnoreMenu(mocked);
        GitIgnoreMenu ignore = materializedIgnoreMenu(1);

        ignore.clicked(0, 0, ContainerInput.PICKUP, player);
        when(player.permissions()).thenReturn(PermissionSet.NO_PERMISSIONS);
        ignore.clicked(PLAYER_INV_SLOT, 0, ContainerInput.PICKUP, player);

        assertFalse(ignore.isHolding());
        verify(mocked, never()).removeIgnoredBlock(anyString(), anyString());
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("You do not have permission")));
        assertEquals(Items.STONE, ignore.getItem(0).getItem());
        assertEquals(0, countStacks(playerInventory, Items.STONE));
    }

    @Test
    void ignoreEntryStaleIdRendersPlaceholderAndMovesOutThroughTheRemovePath() {
        // A stale identifier stays listable (barrier placeholder) and
        // removable: the move-out goes through removeIgnoredBlock, which
        // deliberately skips the registry check.
        Git4McService mocked = statefulIgnoreMockService(
                List.of("minecraft:not_a_real_block"));
        openIgnoreMenu(mocked);
        GitIgnoreMenu ignore = materializedIgnoreMenu(1);

        assertEquals(Items.BARRIER, ignore.getItem(0).getItem());
        assertEquals("minecraft:not_a_real_block", customName(ignore.getItem(0)));
        assertEquals("Unresolvable block id; captures skip it", lore(ignore.getItem(0)).get(0).getString());

        ignore.clicked(0, 0, ContainerInput.PICKUP, player);
        ignore.clicked(PLAYER_INV_SLOT, 0, ContainerInput.PICKUP, player);

        verify(mocked).removeIgnoredBlock("demo", "minecraft:not_a_real_block");
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Removed minecraft:not_a_real_block from the .gitignore of 'demo'")));
        // The placeholder stack materialized exactly once; the list is now
        // empty and shows the empty state.
        assertEquals(1, countStacks(playerInventory, Items.BARRIER));
        assertEquals(".gitignore is empty", customName(ignore.getItem(0)));
    }

    @Test
    void ignoreEntryPutBackRestoresTheEntryWithoutRemoving() {
        Git4McService mocked = statefulIgnoreMockService(List.of("minecraft:stone"));
        openIgnoreMenu(mocked);
        GitIgnoreMenu ignore = materializedIgnoreMenu(1);

        ignore.clicked(0, 0, ContainerInput.PICKUP, player);
        assertTrue(ignore.isHolding());
        // Clicking the held entry again puts it back...
        ignore.clicked(0, 0, ContainerInput.PICKUP, player);
        assertFalse(ignore.isHolding());
        assertEquals(Items.STONE, ignore.getItem(0).getItem());
        assertEquals("minecraft:stone", customName(ignore.getItem(0)));
        assertEquals("New captures of 'demo' omit this block", lore(ignore.getItem(0)).get(0).getString());
        verify(mocked, never()).removeIgnoredBlock(anyString(), anyString());
        assertEquals(0, countStacks(playerInventory, Items.STONE));
    }

    @Test
    void anyOtherClickAbortsTheMoveOutWithoutRemoving() {
        Git4McService mocked = statefulIgnoreMockService(List.of("minecraft:stone"));
        openIgnoreMenu(mocked);
        GitIgnoreMenu ignore = materializedIgnoreMenu(1);

        // A right-click on the inventory area while held aborts...
        ignore.clicked(0, 0, ContainerInput.PICKUP, player);
        ignore.clicked(PLAYER_INV_SLOT, 1, ContainerInput.PICKUP, player);
        assertFalse(ignore.isHolding());
        // ...a number-key style swap aborts...
        ignore.clicked(0, 0, ContainerInput.PICKUP, player);
        ignore.clicked(PLAYER_INV_SLOT, 0, ContainerInput.SWAP, player);
        assertFalse(ignore.isHolding());
        // ...a quick move or Q drop aborts...
        ignore.clicked(0, 0, ContainerInput.PICKUP, player);
        ignore.clicked(PLAYER_INV_SLOT, 0, ContainerInput.QUICK_MOVE, player);
        assertFalse(ignore.isHolding());
        ignore.clicked(0, 0, ContainerInput.PICKUP, player);
        ignore.clicked(PLAYER_INV_SLOT, 0, ContainerInput.THROW, player);
        assertFalse(ignore.isHolding());
        // ...and a primary left-click on any other slot aborts without
        // running that slot's action (here: no prompt of either kind
        // starts — task 49 moved the add action to the anvil).
        ignore.clicked(0, 0, ContainerInput.PICKUP, player);
        ignore.clicked(27, 0, ContainerInput.PICKUP, player);
        assertFalse(ignore.isHolding());
        assertFalse(Git4McTextInput.isPending(player));
        assertFalse(Git4McAnvilPrompt.isPending(player));

        verify(mocked, never()).removeIgnoredBlock(anyString(), anyString());
        assertEquals(Items.STONE, ignore.getItem(0).getItem());
        assertEquals(0, countStacks(playerInventory, Items.STONE));
    }

    // ------------------------------------------------------------------
    // Click rules: only a primary left-click acts or picks up
    // ------------------------------------------------------------------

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
    void nonPrimaryClicksNeverPickUpOrMoveOutIgnoreEntries() {
        Git4McService mocked = statefulIgnoreMockService(List.of("minecraft:stone"));
        openIgnoreMenu(mocked);
        GitIgnoreMenu ignore = materializedIgnoreMenu(1);

        // No input other than a primary left-click may pick an entry up or
        // complete a move: right/middle clicks, quick moves, clones, throws,
        // and pickup-all never enter the hold state.
        ignore.clicked(0, 1, ContainerInput.PICKUP, player);
        ignore.clicked(0, 2, ContainerInput.PICKUP, player);
        ignore.clicked(0, 0, ContainerInput.QUICK_MOVE, player);
        ignore.clicked(0, 0, ContainerInput.CLONE, player);
        ignore.clicked(0, 0, ContainerInput.THROW, player);
        ignore.clicked(0, 0, ContainerInput.PICKUP_ALL, player);

        assertFalse(ignore.isHolding());
        verify(mocked, never()).removeIgnoredBlock(anyString(), anyString());
        // Only the workspace and ignore menus were opened, and shift-clicking
        // never extracts anything from the virtual container.
        verify(player, times(2)).openMenu(any(MenuProvider.class));
        assertTrue(ignore.quickMoveStack(player, 0).isEmpty());
    }

    @Test
    void ignoreActionsRequireTheOperatorPermissionWhenClicked() {
        // A menu left open across a permission loss cannot perform the
        // action: the click-time re-check refuses it.
        Git4McService mocked = ignoreMockService(List.of());
        Git4McGui.openWorkspace(player, mocked, buildContext, "demo");
        materializedMenu(0, 1).clicked(24, 0, ContainerInput.PICKUP, player);
        GitIgnoreMenu ignore = materializedIgnoreMenu(1);

        when(player.permissions()).thenReturn(PermissionSet.NO_PERMISSIONS);
        ignore.clicked(29, 0, ContainerInput.PICKUP, player);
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
    void closingTheIgnoreMenuClearsTheVirtualEntries() {
        // The entries are virtual: closing the menu clears the container so
        // nothing can leak into the world, and no rule was touched.
        Git4McService mocked = statefulIgnoreMockService(List.of("minecraft:stone"));
        openIgnoreMenu(mocked);
        GitIgnoreMenu ignore = materializedIgnoreMenu(1);

        ignore.clicked(0, 0, ContainerInput.PICKUP, player); // hold on close
        ignore.removed(player);
        assertTrue(ignore.getItem(0).isEmpty());
        verify(mocked, never()).removeIgnoredBlock(anyString(), anyString());
    }

    // ------------------------------------------------------------------
    // Real-service persistence: prompt round trip and move-out removal
    // ------------------------------------------------------------------

    @Test
    void ignorePromptPersistsTheV1FormatAndRestoresAfterRestart() throws Exception {
        // The real-service flow runs the exact private methods the menu
        // actions invoke (the Git4McReleasePromptTest pattern) against a real
        // save below the temp directory. Task 49: both prompts are anvils.
        Method promptIgnoreAdd = Git4McGui.class.getDeclaredMethod(
                "promptIgnoreAdd", ServerPlayer.class, Git4McService.class,
                CommandBuildContext.class, String.class);
        promptIgnoreAdd.setAccessible(true);
        promptIgnoreAdd.invoke(null, player, service, buildContext, "demo");
        assertTrue(Git4McAnvilPrompt.isPending(player));

        submitAnvilValue(0, "minecraft:oak_stairs[facing=north]");
        assertFalse(Git4McAnvilPrompt.isPending(player));
        assertEquals(List.of("minecraft:oak_stairs"), service.ignoredBlocks("demo"));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Added minecraft:oak_stairs to the .gitignore of 'demo'")));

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
        // changing the saved list. Menus opened so far: anvil #0, the
        // ignore menu the add callback reopened #1 — the invalid attempt is
        // anvil #2.
        promptIgnoreAdd.invoke(null, player, restarted, buildContext, "demo");
        submitAnvilValue(2, "minecraft:not_a_block");
        assertEquals(List.of("minecraft:oak_stairs"), restarted.ignoredBlocks("demo"));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Invalid block state")));

        // The remove prompt (anvil #3) drops the entry and the row with it.
        Method promptIgnoreRemove = Git4McGui.class.getDeclaredMethod(
                "promptIgnoreRemove", ServerPlayer.class, Git4McService.class,
                CommandBuildContext.class, String.class);
        promptIgnoreRemove.setAccessible(true);
        promptIgnoreRemove.invoke(null, player, restarted, buildContext, "demo");
        submitAnvilValue(3, "minecraft:oak_stairs");
        assertTrue(restarted.ignoredBlocks("demo").isEmpty());
        assertEquals(List.of("# git4mc block ignore rules v1"),
                Files.readAllLines(stateFile, StandardCharsets.UTF_8));
    }

    @Test
    void ignoreEntryMoveOutPersistsTheRemovalAndRestoresAfterRestart() throws Exception {
        // Seed two rules through the real service, then move the stone entry
        // out through the real menu: exactly that rule is removed, the state
        // file loses its id, and a restart restores the shortened list.
        service.addIgnoredBlock("demo", "minecraft:oak_stairs");
        service.addIgnoredBlock("demo", "minecraft:stone");

        Git4McGui.openBlockIgnores(player, service, buildContext, "demo");
        GitIgnoreMenu ignore = materializedIgnoreMenu(0);
        // Sorted order: oak_stairs before stone.
        assertEquals("minecraft:oak_stairs", customName(ignore.getItem(0)));
        assertEquals("minecraft:stone", customName(ignore.getItem(1)));

        ignore.clicked(1, 0, ContainerInput.PICKUP, player);
        ignore.clicked(PLAYER_INV_SLOT, 0, ContainerInput.PICKUP, player);

        assertEquals(List.of("minecraft:oak_stairs"), service.ignoredBlocks("demo"));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.contains("Removed minecraft:stone from the .gitignore of 'demo'")));
        assertEquals(List.of("# git4mc block ignore rules v1", "demo\tminecraft:oak_stairs"),
                Files.readAllLines(tempDir.resolve(STATE_FILE), StandardCharsets.UTF_8));
        // Exactly one materialized stack; the in-place re-render shows only
        // the remaining entry (no duplicate).
        assertEquals(1, countStacks(playerInventory, Items.STONE));
        assertEquals("minecraft:oak_stairs", customName(ignore.getItem(0)));
        assertTrue(ignore.getItem(1).isEmpty());

        // A fresh service below the same save — a server restart — restores
        // the shortened list.
        Git4McCommands.close(server);
        Git4McService restarted = Git4McCommands.service(server);
        assertEquals(List.of("minecraft:oak_stairs"), restarted.ignoredBlocks("demo"));
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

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
        // Task 48: the ignore menu renders the entity preset control; the
        // default preset keeps these tests focused on the ignore list.
        when(mocked.entityPreset("demo")).thenReturn(EntityPreset.NONE);
        when(mocked.workspaceManager()).thenReturn(mock(WorkspaceManager.class));
        when(mocked.repositories()).thenReturn(mock(RepoManager.class));
        when(mocked.status(anyString())).thenReturn(new StatusInfo(
                true, Set.of(), Set.of(), Set.of(), Set.of(),
                Set.of(), Set.of(), Set.of(), Set.of()));
        return mocked;
    }

    /**
     * A mocked service whose ignore list actually changes through the store
     * methods, so the in-place re-renders after a clear or a move-out observe
     * the new state.
     */
    private Git4McService statefulIgnoreMockService(List<String> initial) {
        Git4McService mocked = mock(Git4McService.class);
        List<String> state = new ArrayList<>(initial);
        when(mocked.listRepositories()).thenReturn(List.of(
                new RepoInfo("demo", tempDir.resolve("repositories/demo"))));
        when(mocked.ignoredBlocks("demo")).thenAnswer(invocation -> List.copyOf(state));
        // Task 48: the ignore menu renders the entity preset control.
        when(mocked.entityPreset("demo")).thenReturn(EntityPreset.NONE);
        doAnswer(invocation -> {
            state.remove((String) invocation.getArgument(1));
            return null;
        }).when(mocked).removeIgnoredBlock(eq("demo"), anyString());
        doAnswer(invocation -> {
            state.clear();
            return null;
        }).when(mocked).clearIgnoredBlocks("demo");
        when(mocked.workspaceManager()).thenReturn(mock(WorkspaceManager.class));
        when(mocked.repositories()).thenReturn(mock(RepoManager.class));
        when(mocked.status(anyString())).thenReturn(new StatusInfo(
                true, Set.of(), Set.of(), Set.of(), Set.of(),
                Set.of(), Set.of(), Set.of(), Set.of()));
        return mocked;
    }

    /**
     * Materializes the menu shown to the player at the given 0-based
     * {@code openMenu} index and returns its real menu.
     */
    private GitChestMenu materializedMenu(int menuIndex, int containerId) {
        ArgumentCaptor<MenuProvider> provider = ArgumentCaptor.forClass(MenuProvider.class);
        verify(player, atLeast(menuIndex + 1)).openMenu(provider.capture());
        Inventory inventory = new Inventory(player, new EntityEquipment());
        return (GitChestMenu) provider.getAllValues().get(menuIndex)
                .createMenu(containerId, inventory, player);
    }

    /** Materializes the ignore menu opened by {@link #openIgnoreMenu}. */
    private GitIgnoreMenu materializedIgnoreMenu(int menuIndex) {
        return (GitIgnoreMenu) materializedMenu(menuIndex, menuIndex + 1);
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
