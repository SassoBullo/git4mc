package com.sassobullo.git4mc;

import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.server.level.ServerPlayer;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * A small chat-backed text prompt used by the server-side chest menus.
 *
 * <p>Chest inventories are deliberately not text editors. When a menu needs a
 * commit message, release notes, or a custom block id, it closes the menu and
 * asks for one chat message. {@link #allowChat} consumes that message only while
 * a prompt is pending; all other chat is left to vanilla.</p>
 *
 * <p>Every prompt displays {@code '-'} as its cancellation token. The word
 * {@code cancel} remains accepted, case-insensitively, as a hidden compatibility
 * token so older prompts and habits keep working.</p>
 */
public final class Git4McTextInput {
    /** The cancellation token displayed in every prompt hint. */
    static final String CANCEL_TOKEN = "-";
    /** Hidden compatibility token, retained so pre-task-22 prompts keep working. */
    private static final String COMPATIBILITY_CANCEL_TOKEN = "cancel";

    private static final Map<UUID, Pending> PENDING = new ConcurrentHashMap<>();

    private Git4McTextInput() {
    }

    /** Registers the cancellable chat hook. Call once from mod initialization. */
    public static void register() {
        ServerMessageEvents.ALLOW_CHAT_MESSAGE.register(Git4McTextInput::allowChat);
    }

    /** Asks for one line of chat input and closes the current menu. */
    public static void request(ServerPlayer player, String prompt, Consumer<String> callback) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(prompt, "prompt");
        Objects.requireNonNull(callback, "callback");
        player.closeContainer();
        PENDING.put(player.getUUID(), new Pending(prompt, callback));
        player.sendSystemMessage(Component.literal(prompt).withStyle(ChatFormatting.YELLOW));
        player.sendSystemMessage(Component.literal(
                "Type your answer in chat, or '" + CANCEL_TOKEN + "' to cancel.")
                .withStyle(ChatFormatting.GRAY));
    }

    /**
     * Fabric ALLOW_CHAT_MESSAGE callback. Return false only for a consumed
     * prompt message, which prevents it from being broadcast to other players.
     */
    public static boolean allowChat(
            PlayerChatMessage message, ServerPlayer player, ChatType.Bound chatType
    ) {
        Pending pending = PENDING.get(player.getUUID());
        if (pending == null) {
            return true;
        }
        String text = message.signedBody() == null
                ? message.unsignedContent().getString()
                : message.signedBody().content();
        if (isCancelToken(text)) {
            PENDING.remove(player.getUUID());
            player.sendSystemMessage(Component.literal("git4mc input cancelled.")
                    .withStyle(ChatFormatting.GRAY));
            return false;
        }
        if (text.isBlank()) {
            player.sendSystemMessage(Component.literal(
                    "Please enter a non-empty answer or '" + CANCEL_TOKEN + "' to cancel.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        PENDING.remove(player.getUUID());
        try {
            pending.callback.accept(text);
        } catch (RuntimeException e) {
            Git4Mc.LOGGER.warn("git4mc text prompt callback failed for {}", player.getName().getString(), e);
            player.sendSystemMessage(Component.literal("git4mc: " + e.getMessage())
                    .withStyle(ChatFormatting.RED));
        }
        return false;
    }

    /**
     * Returns whether {@code text} cancels a pending prompt. The displayed
     * token is {@code '-'}; the word {@code cancel} is still accepted,
     * case-insensitively, as a hidden compatibility token.
     */
    static boolean isCancelToken(String text) {
        return text.equals(CANCEL_TOKEN)
                || text.equalsIgnoreCase(COMPATIBILITY_CANCEL_TOKEN);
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

    public static boolean isPending(ServerPlayer player) {
        return PENDING.containsKey(player.getUUID());
    }

    private record Pending(String prompt, Consumer<String> callback) {
    }
}
