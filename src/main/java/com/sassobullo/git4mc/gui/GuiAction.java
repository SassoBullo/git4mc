package com.sassobullo.git4mc.gui;

/**
 * Callback invoked when a player clicks a slot of a {@link GitChestMenu}.
 *
 * <p>Implementations run on the server thread and may freely mutate the menu
 * (items, actions, page). The menu refreshes the client automatically after the
 * callback returns, so handlers do not need to call {@code refresh()} themselves.
 */
@FunctionalInterface
public interface GuiAction {
    void onClick(GuiClick click);
}
