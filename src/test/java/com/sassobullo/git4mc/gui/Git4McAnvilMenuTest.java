package com.sassobullo.git4mc.gui;

import com.sassobullo.git4mc.Git4McAnvilPrompt;
import net.minecraft.SharedConstants;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.StringUtil;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.EntityEquipment;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Task 49: the mechanics of the {@link Git4McAnvilMenu} prompt anvil — the
 * placeholder/result-slot behavior, the text mirroring, the take gating,
 * and the click consumption rule. The state-machine level (submit, cancel,
 * replacement, disconnect) lives in {@code Git4McAnvilPromptTest}; the full
 * vanilla click chain through a real client remains task 41's verification.
 */
class Git4McAnvilMenuTest {
    private static final UUID PLAYER_UUID =
            UUID.fromString("49b1c9d0-0000-4000-8000-000000000051");

    private ServerPlayer player;
    private Inventory inventory;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        // The prompt anvil renders a paper placeholder; unit tests must bind
        // the component prototype the ItemStack constructors require (the
        // Git4McGuiBlockIgnoreTest pattern — datapack baking never runs).
        Set<Item> menuItems = Set.of(Items.PAPER);
        BuiltInRegistries.ITEM.listElements()
                .filter(reference -> menuItems.contains(reference.value()))
                .forEach(reference -> reference.bindComponents(DataComponentMap.EMPTY));
    }

    @BeforeEach
    void setUp() {
        player = mock(ServerPlayer.class);
        when(player.getUUID()).thenReturn(PLAYER_UUID);
        when(player.getName()).thenReturn(Component.literal("Steve"));
        inventory = new Inventory(player, new EntityEquipment());
    }

    @AfterEach
    void clearPendingPrompts() {
        Git4McAnvilPrompt.clear();
    }

    @Test
    void theMenuStartsWithATakeableUnnamedPlaceholder() {
        Git4McAnvilMenu menu = new Git4McAnvilMenu(1, inventory);

        assertEquals(Items.PAPER, menu.getSlot(AnvilMenu.INPUT_SLOT).getItem().getItem());
        ItemStack result = menu.getSlot(AnvilMenu.RESULT_SLOT).getItem();
        assertEquals(Items.PAPER, result.getItem());
        assertNull(result.get(DataComponents.CUSTOM_NAME));
        assertFalse(result.isEmpty(),
                "the result stays takeable before any typing (empty-value submission)");
    }

    @Test
    void typedTextNamesTheResultItem() {
        Git4McAnvilMenu menu = new Git4McAnvilMenu(1, inventory);

        assertTrue(menu.setItemName("Add a farm"));

        assertEquals("Add a farm", menu.submittedValue());
        Component name = menu.getSlot(AnvilMenu.RESULT_SLOT).getItem()
                .get(DataComponents.CUSTOM_NAME);
        assertNotNull(name);
        assertEquals("Add a farm", name.getString());
    }

    @Test
    void clearingTheTextKeepsTheResultTakeableAndUnnamed() {
        Git4McAnvilMenu menu = new Git4McAnvilMenu(1, inventory);
        menu.setItemName("draft");

        // Vanilla would empty the result slot for a blank name, hiding the
        // submit action; the prompt anvil keeps it takeable and unnamed.
        assertTrue(menu.setItemName(""));

        assertEquals("", menu.submittedValue());
        ItemStack result = menu.getSlot(AnvilMenu.RESULT_SLOT).getItem();
        assertEquals(Items.PAPER, result.getItem());
        assertNull(result.get(DataComponents.CUSTOM_NAME));
        assertFalse(result.isEmpty());
    }

    @Test
    void anUntouchedMenuSubmitsTheEmptyString() {
        assertEquals("", new Git4McAnvilMenu(1, inventory).submittedValue());
    }

    @Test
    void overlongNamesAreRejectedAndLeaveTheTextUnchanged() {
        Git4McAnvilMenu menu = new Git4McAnvilMenu(1, inventory);
        String atLimit = "a".repeat(AnvilMenu.MAX_NAME_LENGTH);

        assertTrue(menu.setItemName(atLimit));
        assertEquals(atLimit, menu.submittedValue());

        assertFalse(menu.setItemName(atLimit + "b"),
                "beyond the vanilla max name length the text is not tracked");
        assertEquals(atLimit, menu.submittedValue());
    }

    @Test
    void repeatingTheSameTextIsANoOp() {
        Git4McAnvilMenu menu = new Git4McAnvilMenu(1, inventory);

        assertTrue(menu.setItemName("same"));
        assertFalse(menu.setItemName("same"));
        assertEquals("same", menu.submittedValue());
    }

    @Test
    void trackedTextMirrorsTheVanillaNameValidation() {
        // The menu tracks its own text because AnvilMenu.itemName is
        // private; it must evolve exactly like validateName (filterText).
        Git4McAnvilMenu menu = new Git4McAnvilMenu(1, inventory);
        String raw = "fix: bug\u0000control";

        menu.setItemName(raw);

        assertEquals(StringUtil.filterText(raw), menu.submittedValue());
    }

    @Test
    void blankRequiredTakesAreRejectedByTheMenuGate() {
        AtomicReference<String> submitted = new AtomicReference<>();
        Git4McAnvilPrompt.open(player, new Git4McAnvilPrompt.Request(
                "New repository name", null, true, submitted::set));
        Git4McAnvilMenu menu = materializedAnvil(0);

        // The pre-grant gate: a blank required take is rejected before the
        // item is granted, so nothing materializes.
        assertFalse(menu.mayPickup(player, false));
        assertNull(submitted.get());

        menu.setItemName("demo-repo");
        assertTrue(menu.mayPickup(player, false));
    }

    @Test
    void aMenuWithoutAPromptCanNeverBeTaken() {
        // A bare menu (no pending record) rejects every take: the identity
        // guard leaves no path to a submit without a registered prompt.
        Git4McAnvilMenu menu = new Git4McAnvilMenu(1, inventory);
        menu.setItemName("value");

        assertFalse(menu.mayPickup(player, false));
    }

    @Test
    void nonTakeClicksCannotModifyTheMenu() {
        Git4McAnvilMenu menu = new Git4McAnvilMenu(1, inventory);
        menu.setItemName("value");
        ItemStack inputBefore = menu.getSlot(AnvilMenu.INPUT_SLOT).getItem().copy();
        ItemStack resultBefore = menu.getSlot(AnvilMenu.RESULT_SLOT).getItem().copy();

        // Every interaction except a primary left-click on the result slot
        // is consumed and resynced (the GitChestMenu action rule).
        menu.clicked(AnvilMenu.INPUT_SLOT, 0, ContainerInput.PICKUP, player);
        menu.clicked(AnvilMenu.ADDITIONAL_SLOT, 0, ContainerInput.PICKUP, player);
        menu.clicked(AnvilMenu.RESULT_SLOT, 1, ContainerInput.PICKUP, player);
        menu.clicked(AnvilMenu.RESULT_SLOT, 0, ContainerInput.SWAP, player);
        menu.clicked(AnvilMenu.RESULT_SLOT, 0, ContainerInput.QUICK_MOVE, player);
        menu.clicked(36, 0, ContainerInput.PICKUP, player);

        assertEquals(ItemStack.EMPTY, menu.quickMoveStack(player, AnvilMenu.RESULT_SLOT),
                "shift-clicking never moves items inside the prompt anvil");
        assertTrue(menu.getCarried().isEmpty(), "no click may put an item on the cursor");
        assertSameStack(inputBefore, menu.getSlot(AnvilMenu.INPUT_SLOT).getItem());
        assertSameStack(resultBefore, menu.getSlot(AnvilMenu.RESULT_SLOT).getItem());
    }

    /**
     * ItemStack comparison helper: this Minecraft version's {@link ItemStack}
     * does not override {@code equals} (identity semantics), so stacks must
     * be compared through the vanilla component/item helpers.
     */
    private static void assertSameStack(ItemStack expected, ItemStack actual) {
        assertEquals(expected.getCount(), actual.getCount());
        assertTrue(ItemStack.isSameItemSameComponents(expected, actual),
                "the slot content must not change");
    }

    @Test
    void closingTheMenuCancelsItsPrompt() {
        AtomicReference<String> submitted = new AtomicReference<>();
        Git4McAnvilPrompt.open(player, new Git4McAnvilPrompt.Request(
                "Commit message", null, true, submitted::set));
        Git4McAnvilMenu menu = materializedAnvil(0);
        menu.setItemName("typed but never taken");

        menu.removed(player);

        assertFalse(Git4McAnvilPrompt.isPending(player));
        assertNull(submitted.get(), "closing without taking never submits");
    }

    /**
     * Materializes the anvil menu shown to the player at the given 0-based
     * {@code openMenu} index (the {@code Git4McGuiBlockIgnoreTest} pattern).
     */
    private Git4McAnvilMenu materializedAnvil(int menuIndex) {
        ArgumentCaptor<MenuProvider> provider = ArgumentCaptor.forClass(MenuProvider.class);
        verify(player, atLeastOnce()).openMenu(provider.capture());
        return (Git4McAnvilMenu) provider.getAllValues().get(menuIndex)
                .createMenu(menuIndex + 1, inventory, player);
    }
}
