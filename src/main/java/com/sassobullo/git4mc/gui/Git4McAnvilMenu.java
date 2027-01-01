package com.sassobullo.git4mc.gui;

import com.sassobullo.git4mc.Git4McAnvilPrompt;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.StringUtil;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Task 49: a vanilla {@link AnvilMenu} used as a single-line text input by
 * {@link Git4McAnvilPrompt}. Dedicated-server clients render it as the
 * regular anvil screen (the menu keeps {@link net.minecraft.world.inventory.MenuType#ANVIL}),
 * so no client mod is involved.
 *
 * <p>The input slot holds a plain paper placeholder; the result slot always
 * holds a takeable copy of it — renamed to the typed text, or unnamed when
 * the text is blank. Vanilla empties the result slot for a blank name,
 * which would make an empty-name submission impossible; taking the result
 * item is therefore the submit action even for an empty value. The menu
 * never charges experience and never gates taking on the player's level:
 * the cost data slot stays at its initial zero (the client only renders a
 * cost label above zero), {@code mayPickup} is overridden, and {@code
 * onTake} submits instead of spending levels.</p>
 *
 * <p>Only a primary left-click on the result slot may trigger a take; every
 * other interaction (input slots, player inventory, drags, shift-clicks,
 * drops, number-key swaps, outside clicks) is consumed and resynced, so the
 * placeholder and the submitted value cannot be modified through the
 * container. Closing the menu without taking the result cancels the prompt
 * through {@link Git4McAnvilPrompt}.</p>
 */
public class Git4McAnvilMenu extends AnvilMenu {
    /**
     * The item rendered in the input slot and handed back as the result.
     * Created lazily per menu: an eagerly initialized constant would run
     * before the item component prototypes are bound (unit tests bootstrap
     * the registries without datapack baking), which poisons the whole
     * class.
     */
    private static ItemStack placeholderItem() {
        return new ItemStack(Items.PAPER);
    }

    /**
     * The prompt record this menu submits for, or {@code null} for a bare
     * menu that participates in no prompt (plain menu-mechanics use).
     */
    private final Git4McAnvilPrompt.Request request;

    /**
     * The last validated text received from the client, or {@code null}
     * while the player has not typed anything. {@code AnvilMenu.itemName}
     * is private, so the tracked value mirrors {@code validateName}
     * ({@link StringUtil#filterText}, rejected above
     * {@link AnvilMenu#MAX_NAME_LENGTH}) to stay in lockstep with it.
     */
    private String text;

    public Git4McAnvilMenu(int containerId, Inventory playerInventory) {
        this(containerId, playerInventory, null);
    }

    public Git4McAnvilMenu(int containerId, Inventory playerInventory,
                           Git4McAnvilPrompt.Request request) {
        super(containerId, playerInventory);
        this.request = request;
        // Filling the input slot fires setChanged -> slotsChanged ->
        // createResult(), which needs the (now initialized) menu state.
        inputSlots.setItem(INPUT_SLOT, placeholderItem());
    }

    /** @see Git4McAnvilPrompt#open for the prompt contract */
    public Git4McAnvilPrompt.Request request() {
        return request;
    }

    /**
     * The value this menu submits: the current text, trimmed of nothing and
     * never null — an untouched or cleared field submits the empty string
     * (the optional-field "empty value" submission).
     */
    public String submittedValue() {
        return text == null ? "" : text;
    }

    /**
     * Always keeps a takeable result item. Vanilla empties the result slot
     * whenever the name is blank, which would hide the submit action for an
     * empty value; here the placeholder stays takeable and simply loses its
     * custom name.
     */
    @Override
    public void createResult() {
        ItemStack base = inputSlots.getItem(INPUT_SLOT);
        if (base.isEmpty()) {
            resultSlots.setItem(RESULT_SLOT, ItemStack.EMPTY);
            return;
        }
        ItemStack result = base.copy();
        String value = submittedValue();
        if (!value.isBlank()) {
            result.set(DataComponents.CUSTOM_NAME, Component.literal(value));
        }
        resultSlots.setItem(RESULT_SLOT, result);
        broadcastChanges();
    }

    /**
     * Mirrors the vanilla validation so the tracked text and the private
     * {@code itemName} field evolve identically; {@code super} re-validates
     * and drives the result slot through {@link #createResult()}.
     */
    @Override
    public boolean setItemName(String name) {
        String filtered = StringUtil.filterText(name);
        if (filtered.length() > MAX_NAME_LENGTH || filtered.equals(text)) {
            return false;
        }
        text = filtered;
        super.setItemName(name);
        return true;
    }

    /**
     * The pre-grant gate: a required field with a blank value is rejected
     * here, before the result item is granted to the player, so a rejected
     * take never materializes the item. Taking is otherwise free — no
     * experience level is required and none is spent.
     */
    @Override
    protected boolean mayPickup(Player player, boolean blocked) {
        return Git4McAnvilPrompt.allowsTake(this, player);
    }

    /**
     * The submit point: the player already holds the renamed result item
     * (the vanilla take grants it before this hook runs). The pending
     * prompt is consumed, the callback fires, and the anvil closes.
     */
    @Override
    protected void onTake(Player player, ItemStack stack) {
        Git4McAnvilPrompt.complete(this, player);
    }

    /** Closing without taking cancels the prompt (unless already submitted). */
    @Override
    public void removed(Player player) {
        super.removed(player);
        Git4McAnvilPrompt.cancelIfPending(this, player);
    }

    /**
     * Consumes every click except a primary left-click on the result slot,
     * mirroring the {@link GitChestMenu} action rule: taking the result is
     * the prompt's action, and no other interaction may modify the menu.
     */
    @Override
    public void clicked(int slot, int button, ContainerInput input, Player player) {
        if (slot == RESULT_SLOT && input == ContainerInput.PICKUP && button == 0) {
            super.clicked(slot, button, input, player);
            return;
        }
        // Resync so a cancelled click cannot desync the client.
        broadcastChanges();
    }

    /** Shift-clicking must never move items inside the prompt anvil. */
    @Override
    public ItemStack quickMoveStack(Player player, int slot) {
        return ItemStack.EMPTY;
    }
}
