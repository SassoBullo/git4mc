package com.sassobullo.git4mc;

import com.sassobullo.git4mc.gui.Git4McAnvilMenu;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Player;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Task 49: the anvil-backed counterpart of {@link Git4McTextInput} for every
 * single-line git4mc prompt (repository names, commit subjects, checkout
 * refs, release names, block states/ids, HTTP ports, repository icons, and
 * ignore add/remove ids). Multiline fields (commit descriptions, release
 * notes) and the delete confirmation stay on the chat prompt.
 *
 * <p>The flow is fully server-side: opening a prompt opens a vanilla
 * {@link net.minecraft.world.inventory.AnvilMenu} (via
 * {@link Git4McAnvilMenu}), which dedicated-server clients render as the
 * regular anvil screen — no client mod is involved. The player types the
 * value into the anvil's text field; taking the result item submits it.
 * Closing the anvil without taking the result cancels the prompt: no
 * callback runs and nothing is committed, created, deleted, or changed.</p>
 *
 * <p>The anvil text field is client-local and cannot be pre-filled from the
 * server, so a {@code suggestion} is advertised as a chat hint when the
 * anvil opens (for example {@code initial commit} for a first commit).</p>
 *
 * <p>Semantics, mirroring the chat prompt's one-pending-input-per-player
 * rule:</p>
 * <ul>
 *   <li>Opening an anvil prompt cancels any pending chat prompt for the
 *       player; conversely, opening a chat prompt closes the anvil, whose
 *       {@code removed()} hook cancels the pending anvil prompt.</li>
 *   <li>A required field rejects a blank take before the item is granted;
 *       the anvil stays open for a retry. An optional field submits an empty
 *       value when the player takes the item with an empty name — the
 *       anvil replacement for the chat {@code none} sentinel.</li>
 *   <li>Taking the result is the submit action and is gated to a primary
 *       left-click on the result slot by {@link Git4McAnvilMenu}.</li>
 *   <li>Disconnects, server stops, menu replacement, and plain cancellation
 *       all clean up the pending record; a record whose menu is no longer
 *       current can never submit (identity-guarded).</li>
 * </ul>
 */
public final class Git4McAnvilPrompt {
    /**
     * One prompt request. {@code prompt} is the chat hint line shown when
     * the anvil opens; {@code suggestion} (nullable) is advertised as a
     * second hint line because the anvil text field cannot be pre-filled
     * server-side; {@code required} distinguishes blank rejection from an
     * empty-value submission; {@code onSubmit} receives the submitted
     * value (never blank for a required field, possibly empty for an
     * optional one).
     */
    public record Request(String prompt, String suggestion, boolean required,
                          Consumer<String> onSubmit) {
        public Request {
            Objects.requireNonNull(prompt, "prompt");
            Objects.requireNonNull(onSubmit, "onSubmit");
        }
    }

    private static final Map<UUID, Request> PENDING = new ConcurrentHashMap<>();

    private Git4McAnvilPrompt() {
    }

    /**
     * Opens the anvil prompt for the player. Any pending chat prompt is
     * cancelled first (one pending input per player); opening the menu also
     * closes whatever screen the player had open, whose {@code removed()}
     * hook leaves the replaced record alone.
     */
    public static void open(ServerPlayer player, Request request) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(request, "request");
        // Replace a pending chat prompt: the two prompt machines are mutually
        // exclusive per player.
        Git4McTextInput.cancel(player);
        // Register before opening the menu: the previously open menu is
        // closed inside openMenu(), and its identity guard must see this
        // record as already replaced (so it cancels nothing).
        PENDING.put(player.getUUID(), request);
        player.openMenu(new SimpleMenuProvider(
                (containerId, inventory, ignored) ->
                        new Git4McAnvilMenu(containerId, inventory, request),
                Component.literal(request.prompt())));
        sendHints(player, request);
    }

    private static void sendHints(ServerPlayer player, Request request) {
        player.sendSystemMessage(Component.literal(request.prompt())
                .withStyle(ChatFormatting.YELLOW));
        player.sendSystemMessage(Component.literal(
                "Type your answer in the anvil and take the result item to submit, "
                        + "or close the anvil to cancel.")
                .withStyle(ChatFormatting.GRAY));
        if (!request.required()) {
            player.sendSystemMessage(Component.literal(
                    "Take the item with an empty name to submit an empty value.")
                    .withStyle(ChatFormatting.GRAY));
        }
        if (request.suggestion() != null) {
            player.sendSystemMessage(Component.literal("Suggestion: " + request.suggestion())
                    .withStyle(ChatFormatting.GRAY));
        }
    }

    /**
     * The result-slot pickup gate, called from {@link Git4McAnvilMenu}'s
     * {@code mayPickup} override — before any item is granted. A required
     * field with a blank value is rejected with a message and the anvil
     * stays open for a retry; every other pending prompt may take.
     */
    public static boolean allowsTake(Git4McAnvilMenu menu, Player player) {
        ServerPlayer serverPlayer = serverPlayerOf(menu, player);
        if (serverPlayer == null) {
            return false;
        }
        if (menu.request().required() && menu.submittedValue().isBlank()) {
            serverPlayer.sendSystemMessage(Component.literal(
                    "This value cannot be empty; type something, or close the anvil to cancel.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        return true;
    }

    /**
     * The submit point, called from {@link Git4McAnvilMenu}'s {@code onTake}
     * override once the player holds the renamed result item. The pending
     * record is consumed before the callback runs, so a callback that opens
     * the next prompt (or another menu) is never cancelled by the anvil
     * closing afterwards.
     */
    public static void complete(Git4McAnvilMenu menu, Player player) {
        ServerPlayer serverPlayer = serverPlayerOf(menu, player);
        if (serverPlayer == null) {
            return;
        }
        // Consume the record atomically: the identity guard above verified
        // it is the menu's own, so a stale or replaced record is untouched.
        PENDING.remove(serverPlayer.getUUID(), menu.request());
        try {
            menu.request().onSubmit().accept(menu.submittedValue());
        } catch (RuntimeException e) {
            Git4Mc.LOGGER.warn("git4mc anvil prompt callback failed for {}",
                    serverPlayer.getName().getString(), e);
            serverPlayer.sendSystemMessage(Component.literal("git4mc: " + e.getMessage())
                    .withStyle(ChatFormatting.RED));
        }
        // Close the anvil unless the callback already replaced it with
        // another menu (a follow-up prompt or GUI screen).
        if (serverPlayer.containerMenu == menu) {
            serverPlayer.closeContainer();
        }
    }

    /**
     * The cancel-on-close hook, called from {@link Git4McAnvilMenu}'s
     * {@code removed()} override: closing the anvil without taking the
     * result cancels the prompt silently — no callback runs and nothing is
     * committed, created, deleted, or changed.
     */
    public static void cancelIfPending(Git4McAnvilMenu menu, Player player) {
        if (!(player instanceof ServerPlayer serverPlayer) || menu.request() == null) {
            return;
        }
        PENDING.remove(serverPlayer.getUUID(), menu.request());
    }

    /**
     * Resolves the pending server player for a menu take/cancel: only the
     * menu's own request record, still current for the player, may act.
     * Returns {@code null} for a stale menu, a replaced record, a wrong
     * player, or a non-player source.
     */
    private static ServerPlayer serverPlayerOf(Git4McAnvilMenu menu, Player player) {
        if (!(player instanceof ServerPlayer serverPlayer)) {
            return null;
        }
        Request current = PENDING.get(serverPlayer.getUUID());
        if (current == null || current != menu.request()) {
            return null;
        }
        return serverPlayer;
    }

    public static boolean isPending(ServerPlayer player) {
        return player != null && PENDING.containsKey(player.getUUID());
    }

    /** Cancels a prompt when its player disconnects. */
    public static void cancel(ServerPlayer player) {
        if (player != null) {
            PENDING.remove(player.getUUID());
        }
    }

    /** Clears all prompts when a server stops. */
    public static void clear() {
        PENDING.clear();
    }
}
