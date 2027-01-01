package com.sassobullo.git4mc.gui;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * A reusable, fully server-side chest GUI based on a vanilla {@link ChestMenu}.
 *
 * <p>The menu owns a {@link SimpleContainer} that only holds cosmetic GUI items.
 * Every click is consumed by this class: the vanilla click logic is never run, so
 * items can neither be taken out of the GUI nor inserted into it, and clicks on the
 * player inventory are cancelled as well (unless explicitly allowed).
 *
 * <p>Typical usage:
 * <pre>{@code
 * GitChestMenu.open(player, Component.literal("Git4MC"), 3, menu -> {
 *     menu.setItem(4, GuiItems.named(Items.EMERALD, "Repositories"));
 *     menu.setAction(4, click -> openRepositoryList(click.player()));
 *     menu.setNavigationButtons(true);
 *     menu.setPageChangeListener(page -> menu.setItems(pageItems(page)));
 * });
 * }</pre>
 *
 * <p>The class knows nothing about repositories, commits or releases; it only
 * provides items, click callbacks and pagination, so any screen can be built on top
 * of it.
 */
public class GitChestMenu extends ChestMenu {
    public static final int SLOTS_PER_ROW = 9;
    public static final int MIN_ROWS = 1;
    public static final int MAX_ROWS = 6;
    /** Number of slots the player inventory occupies below the chest area. */
    public static final int PLAYER_INVENTORY_SLOT_COUNT = 36;

    private final SimpleContainer guiContainer;
    private final int rows;
    private final Map<Integer, GuiAction> slotActions = new HashMap<>();

    private GuiAction clickListener;
    private IntConsumer pageChangeListener;
    private int page;
    private int pageCount = 1;
    private boolean navigationButtons;
    private boolean cancelPlayerInventoryClicks = true;

    /**
     * Creates a menu with a fresh, empty container of {@code rows * 9} slots.
     *
     * @param containerId      the container id assigned by the server
     * @param playerInventory  the inventory of the player viewing the menu
     * @param rows             chest rows, between {@link #MIN_ROWS} and {@link #MAX_ROWS}
     */
    public GitChestMenu(int containerId, Inventory playerInventory, int rows) {
        this(containerId, playerInventory, rows, createContainer(rows));
    }

    private GitChestMenu(int containerId, Inventory playerInventory, int rows, SimpleContainer container) {
        super(menuTypeForRows(rows), containerId, playerInventory, container, rows);
        this.guiContainer = container;
        this.rows = rows;
    }

    /**
     * Opens a new chest GUI for the given player.
     *
     * <p>The initializer runs on the server thread while the menu is being created,
     * before it is shown to the client, so it can safely fill items and register
     * click actions.
     *
     * @param player      the player to open the menu for
     * @param title       the chest screen title
     * @param rows        chest rows, between {@link #MIN_ROWS} and {@link #MAX_ROWS}
     * @param initializer configures the freshly created menu (may be {@code null})
     */
    public static void open(ServerPlayer player, Component title, int rows, Consumer<GitChestMenu> initializer) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(title, "title");
        validateRows(rows);
        player.openMenu(new SimpleMenuProvider((containerId, inventory, ignored) -> {
            GitChestMenu menu = new GitChestMenu(containerId, inventory, rows);
            if (initializer != null) {
                initializer.accept(menu);
            }
            return menu;
        }, title));
    }

    /** @see #open(ServerPlayer, Component, int, Consumer) */
    public static void open(ServerPlayer player, String title, int rows, Consumer<GitChestMenu> initializer) {
        open(player, Component.literal(title), rows, initializer);
    }

    // ------------------------------------------------------------------
    // Container and slot helpers
    // ------------------------------------------------------------------

    @Override
    public SimpleContainer getContainer() {
        return guiContainer;
    }

    public int getRows() {
        return rows;
    }

    /** Number of chest slots (rows * 9); player inventory slots come after these. */
    public int getChestSlotCount() {
        return rows * SLOTS_PER_ROW;
    }

    /** Returns whether the given slot index belongs to the chest area. */
    public boolean isChestSlot(int slot) {
        return slot >= 0 && slot < getChestSlotCount();
    }

    /** Returns whether the given slot index belongs to the player inventory area. */
    public boolean isPlayerInventorySlot(int slot) {
        return slot >= getChestSlotCount() && slot < getChestSlotCount() + PLAYER_INVENTORY_SLOT_COUNT;
    }

    public ItemStack getItem(int slot) {
        checkChestSlot(slot);
        return guiContainer.getItem(slot);
    }

    /** Sets a chest slot item and refreshes the client. */
    public void setItem(int slot, ItemStack stack) {
        checkChestSlot(slot);
        guiContainer.setItem(slot, stack == null ? ItemStack.EMPTY : stack);
        refresh();
    }

    /**
     * Replaces the whole chest area with the given items and refreshes once.
     * Slots not present in the map are cleared. When navigation buttons are
     * enabled they are re-applied afterwards, so their slots stay reserved.
     */
    public void setItems(Map<Integer, ItemStack> items) {
        guiContainer.clearContent();
        if (items != null) {
            items.forEach((slot, stack) -> {
                checkChestSlot(slot);
                guiContainer.setItem(slot, stack == null ? ItemStack.EMPTY : stack);
            });
        }
        if (navigationButtons) {
            updateNavigationButtons();
        }
        refresh();
    }

    /** Clears every chest slot and refreshes the client. */
    public void clearItems() {
        guiContainer.clearContent();
        if (navigationButtons) {
            updateNavigationButtons();
        }
        refresh();
    }

    // ------------------------------------------------------------------
    // Click actions
    // ------------------------------------------------------------------

    /** Registers the action run when the given chest slot is clicked. */
    public void setAction(int slot, GuiAction action) {
        checkChestSlot(slot);
        if (action == null) {
            slotActions.remove(slot);
        } else {
            slotActions.put(slot, action);
        }
    }

    /** Removes every per-slot action. */
    public void clearActions() {
        slotActions.clear();
    }

    /**
     * Sets a fallback action used for chest slots that have no per-slot action.
     * Pass {@code null} to remove it.
     */
    public void setClickListener(GuiAction listener) {
        this.clickListener = listener;
    }

    // ------------------------------------------------------------------
    // Refreshing
    // ------------------------------------------------------------------

    /** Pushes pending item changes to the viewing client. */
    public void refresh() {
        broadcastChanges();
    }

    /** Pushes the full menu state to the viewing client. */
    public void refreshAll() {
        sendAllDataToRemote();
    }

    // ------------------------------------------------------------------
    // Pagination
    // ------------------------------------------------------------------

    public int getPage() {
        return page;
    }

    public int getPageCount() {
        return pageCount;
    }

    /** Sets the number of pages (at least 1) and clamps the current page if needed. */
    public void setPageCount(int pageCount) {
        int count = Math.max(1, pageCount);
        this.pageCount = count;
        int clamped = Math.min(page, count - 1);
        if (clamped != page) {
            this.page = clamped;
            onPageChanged(clamped);
        }
        updateNavigationButtons();
        refresh();
    }

    /** Switches to the given page, clamped to the valid range. */
    public void setPage(int page) {
        int clamped = Math.max(0, Math.min(page, pageCount - 1));
        if (clamped == this.page) {
            return;
        }
        this.page = clamped;
        onPageChanged(clamped);
        updateNavigationButtons();
        refresh();
    }

    public void nextPage() {
        setPage(page + 1);
    }

    public void previousPage() {
        setPage(page - 1);
    }

    /**
     * Called whenever the current page changes. The default implementation forwards
     * to the listener registered with {@link #setPageChangeListener(IntConsumer)};
     * subclasses may override it instead.
     */
    protected void onPageChanged(int page) {
        if (pageChangeListener != null) {
            pageChangeListener.accept(page);
        }
    }

    public void setPageChangeListener(IntConsumer listener) {
        this.pageChangeListener = listener;
    }

    /**
     * Enables or disables the automatic previous/next page buttons. They are placed
     * in the first and last slot of the bottom chest row and show the current page;
     * those two slots are reserved while navigation is enabled.
     */
    public void setNavigationButtons(boolean enabled) {
        if (this.navigationButtons == enabled) {
            return;
        }
        this.navigationButtons = enabled;
        if (enabled) {
            updateNavigationButtons();
        } else {
            clearNavigationButtons();
        }
        refresh();
    }

    public boolean hasNavigationButtons() {
        return navigationButtons;
    }

    private int previousPageSlot() {
        return (rows - 1) * SLOTS_PER_ROW;
    }

    private int nextPageSlot() {
        return getChestSlotCount() - 1;
    }

    /** Removes the buttons placed by {@link #setNavigationButtons(boolean)}. */
    private void clearNavigationButtons() {
        guiContainer.setItem(previousPageSlot(), ItemStack.EMPTY);
        guiContainer.setItem(nextPageSlot(), ItemStack.EMPTY);
        slotActions.remove(previousPageSlot());
        slotActions.remove(nextPageSlot());
    }

    /** Re-renders the navigation buttons for the current page. No-op when disabled. */
    private void updateNavigationButtons() {
        if (!navigationButtons) {
            return;
        }
        boolean hasPrevious = page > 0;
        boolean hasNext = page < pageCount - 1;
        guiContainer.setItem(previousPageSlot(), navigationItem(hasPrevious, "Previous page"));
        guiContainer.setItem(nextPageSlot(), navigationItem(hasNext, "Next page"));
        if (hasPrevious) {
            setAction(previousPageSlot(), click -> previousPage());
        } else {
            setAction(previousPageSlot(), null);
        }
        if (hasNext) {
            setAction(nextPageSlot(), click -> nextPage());
        } else {
            setAction(nextPageSlot(), null);
        }
    }

    private ItemStack navigationItem(boolean available, String name) {
        return GuiItems.lore(
            available ? Items.ARROW : Items.BARRIER,
            GuiItems.text(name, available ? ChatFormatting.YELLOW : ChatFormatting.DARK_GRAY),
            List.of(GuiItems.text("Page " + (page + 1) + " of " + pageCount, ChatFormatting.GRAY))
        );
    }

    // ------------------------------------------------------------------
    // Player inventory interaction
    // ------------------------------------------------------------------

    /**
     * Controls whether clicks on the player inventory slots are forwarded to the
     * vanilla logic. Defaults to {@code true} (cancelled), which keeps the player's
     * items untouched while the GUI is open.
     *
     * <p>Note that shift-clicking (quick move) stays disabled either way, because
     * {@link #quickMoveStack(Player, int)} always returns an empty stack.
     */
    public void setCancelPlayerInventoryClicks(boolean cancel) {
        this.cancelPlayerInventoryClicks = cancel;
    }

    public boolean isCancellingPlayerInventoryClicks() {
        return cancelPlayerInventoryClicks;
    }

    // ------------------------------------------------------------------
    // Vanilla menu hooks
    // ------------------------------------------------------------------

    /**
     * Consumes every click. Chest slot clicks are dispatched to the registered
     * {@link GuiAction}s; everything else is cancelled so the virtual container can
     * never be modified through the client.
     */
    @Override
    public void clicked(int slot, int button, ContainerInput input, Player player) {
        if (isChestSlot(slot)) {
            // Only a primary left-click activates a button.  In particular,
            // drags, double-clicks, middle-clicks, Q, number keys and
            // shift-clicks must not perform a repository or world operation.
            if (input == ContainerInput.PICKUP && button == 0
                    && player instanceof ServerPlayer serverPlayer) {
                GuiAction action = slotActions.get(slot);
                if (action == null) {
                    action = clickListener;
                }
                if (action != null) {
                    action.onClick(new GuiClick(this, serverPlayer, slot, button, input));
                }
            }
            refresh();
            return;
        }
        if (isPlayerInventorySlot(slot) && !cancelPlayerInventoryClicks) {
            super.clicked(slot, button, input, player);
            return;
        }
        // Cancelled click: re-sync so the client cannot desync from the server state.
        refresh();
    }

    /** Shift-clicking must never move items inside the virtual container. */
    @Override
    public ItemStack quickMoveStack(Player player, int slot) {
        return ItemStack.EMPTY;
    }

    @Override
    public void removed(Player player) {
        super.removed(player);
        // The container only holds cosmetic items; make sure none of them can leak
        // into the world through another code path while the menu is being closed.
        guiContainer.clearContent();
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private static SimpleContainer createContainer(int rows) {
        return new SimpleContainer(validateRows(rows) * SLOTS_PER_ROW);
    }

    private static MenuType<?> menuTypeForRows(int rows) {
        return switch (validateRows(rows)) {
            case 1 -> MenuType.GENERIC_9x1;
            case 2 -> MenuType.GENERIC_9x2;
            case 3 -> MenuType.GENERIC_9x3;
            case 4 -> MenuType.GENERIC_9x4;
            case 5 -> MenuType.GENERIC_9x5;
            case 6 -> MenuType.GENERIC_9x6;
            default -> throw new IllegalArgumentException("Unsupported row count: " + rows);
        };
    }

    /**
     * Validates the row count and returns it unchanged.  Protected so
     * subclasses such as {@link GitIgnoreMenu} can validate eagerly in their
     * own {@code open} factories, mirroring {@link #open}.
     */
    protected static int validateRows(int rows) {
        if (rows < MIN_ROWS || rows > MAX_ROWS) {
            throw new IllegalArgumentException(
                "rows must be between " + MIN_ROWS + " and " + MAX_ROWS + ", got " + rows);
        }
        return rows;
    }

    /** Throws {@link IndexOutOfBoundsException} unless the slot is a chest slot. */
    protected void checkChestSlot(int slot) {
        if (!isChestSlot(slot)) {
            throw new IndexOutOfBoundsException(
                "Slot " + slot + " is outside the chest area (0.." + (getChestSlotCount() - 1) + ")");
        }
    }
}
