package com.sassobullo.git4mc.gui;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.ContainerInput;

/**
 * Immutable description of a single click inside a {@link GitChestMenu}.
 *
 * <p>Instances are created by the menu itself; click handlers never need to
 * construct them.
 *
 * @param menu   the menu that was clicked
 * @param player the player who clicked (always a server player)
 * @param slot   the clicked slot index, as sent by the client
 * @param button the clicked mouse button
 * @param input  the click input (pickup, quick move, swap, ...)
 */
public record GuiClick(GitChestMenu menu, ServerPlayer player, int slot, int button, ContainerInput input) {
    /** Returns whether the clicked slot is part of the chest area (not the player inventory). */
    public boolean isChestSlot() {
        return menu.isChestSlot(slot);
    }
}
