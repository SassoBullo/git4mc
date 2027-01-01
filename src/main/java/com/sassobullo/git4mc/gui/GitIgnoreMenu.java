package com.sassobullo.git4mc.gui;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Task 47: a {@link GitChestMenu} whose chest slots can carry virtual
 * ".gitignore entries" that support the move-out gesture.
 *
 * <p>Base {@link GitChestMenu} treats every item as cosmetic and consumes
 * every click, so nothing can ever be taken out of the GUI.  This subclass
 * keeps that guarantee — vanilla item taking, drag-to-hotbar, number-key
 * swaps, quick moves, and drops remain rejected, and the container is still
 * cleared on close — and adds exactly one interaction on top:</p>
 *
 * <ul>
 *   <li>A primary left-click on a registered entry slot <b>picks up</b> the
 *       entry: the menu enters a server-side hold state and the slot switches
 *       to the held variant (the {@link #setPickUpListener(GuiAction)} hook
 *       reports the pickup).</li>
 *   <li>The next primary left-click on any <b>player-inventory</b> slot
 *       completes the move: the registered {@link MoveOut} handler runs.  It
 *       owns the semantics (permission re-check, materializing the stack,
 *       removing the rule, persistence, re-render) and returns whether the
 *       entry was consumed.</li>
 *   <li>Clicking the held entry again <b>puts it back</b>; every other click
 *       — drag, double-click, middle/right-click, quick move, number-key
 *       swap, Q drop, or a click on any other slot — <b>aborts</b> the
 *       move-out and is consumed without running any action.</li>
 * </ul>
 *
 * <p>The entry is a virtual representation: this class never spawns item
 * entities, never alters live world blocks, and never moves anything through
 * the container itself — a completed move only invokes the handler, and the
 * owner decides what that means.  A handler returning {@code true} consumes
 * the entry (the owner is then expected to re-render the menu); {@code false}
 * or a thrown exception returns the entry to its slot.</p>
 */
public class GitIgnoreMenu extends GitChestMenu {
    /** Registered virtual entries, keyed by their chest slot. */
    private final Map<Integer, Entry> entries = new HashMap<>();

    private int heldSlot = -1;
    private Entry heldEntry;
    private GuiAction pickUpListener;

    /**
     * Creates a menu with a fresh, empty container of {@code rows * 9} slots.
     *
     * @param containerId     the container id assigned by the server
     * @param playerInventory the inventory of the player viewing the menu
     * @param rows            chest rows, between {@link #MIN_ROWS} and {@link #MAX_ROWS}
     */
    public GitIgnoreMenu(int containerId, Inventory playerInventory, int rows) {
        super(containerId, playerInventory, rows);
    }

    /**
     * Opens a new move-out GUI for the given player.  Mirrors
     * {@link GitChestMenu#open(ServerPlayer, Component, int, Consumer)} (the
     * different name avoids clashing with the inherited static factory, which
     * takes a {@code Consumer<GitChestMenu>}); the initializer runs on the
     * server thread while the menu is being created.
     */
    public static void openMoveOut(ServerPlayer player, Component title, int rows, Consumer<GitIgnoreMenu> initializer) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(title, "title");
        validateRows(rows);
        player.openMenu(new SimpleMenuProvider((containerId, inventory, ignored) -> {
            GitIgnoreMenu menu = new GitIgnoreMenu(containerId, inventory, rows);
            if (initializer != null) {
                initializer.accept(menu);
            }
            return menu;
        }, title));
    }

    /** @see #openMoveOut(ServerPlayer, Component, int, Consumer) */
    public static void openMoveOut(ServerPlayer player, String title, int rows, Consumer<GitIgnoreMenu> initializer) {
        openMoveOut(player, Component.literal(title), rows, initializer);
    }

    // ------------------------------------------------------------------
    // Virtual entries and the move-out gesture
    // ------------------------------------------------------------------

    /**
     * Registers a virtual entry at the given chest slot.  {@code display} is
     * the stack shown normally and {@code heldDisplay} the variant shown
     * while the entry is held; {@code moveOut} runs when the held entry is
     * dropped onto the player-inventory area.  Registering replaces any
     * earlier entry or action at the slot.
     */
    public void setEntry(int slot, ItemStack display, ItemStack heldDisplay, MoveOut moveOut) {
        Objects.requireNonNull(display, "display");
        Objects.requireNonNull(heldDisplay, "heldDisplay");
        Objects.requireNonNull(moveOut, "moveOut");
        checkChestSlot(slot);
        entries.put(slot, new Entry(display, heldDisplay, moveOut));
        setItem(slot, display);
        setAction(slot, click -> pickUp(click));
    }

    /**
     * Removes every entry registration (and its slot action), including any
     * held entry.  The caller is responsible for the slot items themselves.
     */
    public void clearEntries() {
        for (Integer slot : entries.keySet()) {
            setAction(slot, null);
        }
        entries.clear();
        heldSlot = -1;
        heldEntry = null;
    }

    /** Sets the listener invoked when an entry is picked up; {@code null} removes it. */
    public void setPickUpListener(GuiAction listener) {
        this.pickUpListener = listener;
    }

    /** Returns whether an entry is currently held. */
    public boolean isHolding() {
        return heldSlot >= 0;
    }

    /** Returns the held entry's slot, or {@code -1} when nothing is held. */
    public int getHeldSlot() {
        return heldSlot;
    }

    /**
     * The move-out handler of one virtual entry.  It runs on the server
     * thread when the held entry is dropped onto the player-inventory area;
     * the owner performs the permission re-check and the rule/persistence
     * work and reports the outcome.
     */
    @FunctionalInterface
    public interface MoveOut {
        /**
         * @return {@code true} when the entry was consumed (the owner is
         *         expected to re-render), {@code false} when it should be
         *         returned to its slot
         */
        boolean onMoveOut(GuiClick click);
    }

    private record Entry(ItemStack display, ItemStack heldDisplay, MoveOut moveOut) {
    }

    private void pickUp(GuiClick click) {
        if (heldSlot >= 0) {
            // Defensive: while holding, every click is intercepted by the
            // override below, so a dispatched action never reaches here.
            return;
        }
        Entry entry = entries.get(click.slot());
        if (entry == null) {
            return;
        }
        heldSlot = click.slot();
        heldEntry = entry;
        setItem(click.slot(), entry.heldDisplay());
        if (pickUpListener != null) {
            pickUpListener.onClick(click);
        }
    }

    /** Returns the held entry to its slot and clears the hold state. */
    private void cancelHold() {
        if (heldSlot < 0) {
            return;
        }
        int slot = heldSlot;
        Entry entry = heldEntry;
        heldSlot = -1;
        heldEntry = null;
        if (entry != null) {
            setItem(slot, entry.display());
        }
        refresh();
    }

    private void completeMoveOut(ServerPlayer player) {
        int slot = heldSlot;
        Entry entry = heldEntry;
        heldSlot = -1;
        heldEntry = null;
        if (entry == null) {
            refresh();
            return;
        }
        boolean consumed = false;
        try {
            consumed = entry.moveOut().onMoveOut(
                    new GuiClick(this, player, slot, 0, ContainerInput.PICKUP));
        } finally {
            if (!consumed) {
                // Rejected (no permission, full inventory, failed persist):
                // the entry returns to its slot and the rule stays untouched.
                setItem(slot, entry.display());
                refresh();
            }
        }
    }

    // ------------------------------------------------------------------
    // Click dispatch
    // ------------------------------------------------------------------

    /**
     * While an entry is held, only the two move-out gestures are permitted:
     * a primary left-click on the held slot puts the entry back, and a
     * primary left-click on the player-inventory area completes the move.
     * Every other click aborts the move-out and is consumed — no action runs
     * and no rule changes.  Without a held entry, clicks behave exactly like
     * the base {@link GitChestMenu}: primary left-clicks dispatch slot
     * actions, everything else is cancelled.
     */
    @Override
    public void clicked(int slot, int button, ContainerInput input, Player player) {
        if (heldSlot >= 0) {
            if (input == ContainerInput.PICKUP && button == 0 && player instanceof ServerPlayer serverPlayer) {
                if (isChestSlot(slot) && slot == heldSlot) {
                    cancelHold();
                    return;
                }
                if (isPlayerInventorySlot(slot)) {
                    completeMoveOut(serverPlayer);
                    return;
                }
            }
            // Every other click — drag, double-click, middle/right-click,
            // quick move, number-key swap, Q drop, or a click on any other
            // slot — aborts the move-out and is consumed.
            cancelHold();
            return;
        }
        super.clicked(slot, button, input, player);
    }
}
