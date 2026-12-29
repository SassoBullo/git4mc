package com.sassobullo.git4mc;

import net.minecraft.SharedConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Task 22: {@code '-'} is the displayed cancellation token for every chat
 * prompt, while the word {@code cancel} remains accepted case-insensitively
 * as a hidden compatibility token.
 *
 * <p>The tests drive the real {@link Git4McTextInput} state machine with a
 * mocked {@link ServerPlayer} and real {@link PlayerChatMessage} instances
 * ({@code PlayerChatMessage.unsigned}), following the mocked-server pattern of
 * {@code Git4McCommandsRootTest}. Chat consumption inside a real client
 * remains real-client verification.</p>
 */
class Git4McTextInputTest {
    private static final UUID PLAYER_UUID =
            UUID.fromString("22b1c9d0-0000-4000-8000-000000000022");

    private ServerPlayer player;
    private Consumer<String> callback;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @AfterEach
    void clearPendingPrompts() {
        Git4McTextInput.clear();
    }

    @Test
    void isCancelTokenAcceptsOnlyTheExactDisplayedAndCompatibilityTokens() {
        assertTrue(Git4McTextInput.isCancelToken("-"));
        assertTrue(Git4McTextInput.isCancelToken("cancel"));
        assertTrue(Git4McTextInput.isCancelToken("CANCEL"));
        assertTrue(Git4McTextInput.isCancelToken("cAnCeL"));
        // Near-misses must stay ordinary input.
        assertFalse(Git4McTextInput.isCancelToken("--"));
        assertFalse(Git4McTextInput.isCancelToken("- cancel"));
        assertFalse(Git4McTextInput.isCancelToken("cancelled"));
        assertFalse(Git4McTextInput.isCancelToken("cancel -"));
    }

    @Test
    void requestDisplaysThePromptWithTheDashCancelToken() {
        prompt();
        Git4McTextInput.request(player, "Commit message for 'demo'", callback);

        verify(player).closeContainer();
        List<String> messages = sentText(player);
        assertEquals("Commit message for 'demo'", messages.get(0));
        assertEquals("Type your answer in chat, or '-' to cancel.", messages.get(1));
        assertTrue(Git4McTextInput.isPending(player));
        verify(callback, never()).accept(any());
    }

    @Test
    void dashTokenCancelsThePendingPrompt() {
        prompt();
        Git4McTextInput.request(player, "Commit message", callback);

        assertFalse(allowChat("-"));
        assertTrue(sentText(player).contains("git4mc input cancelled."));
        assertFalse(Git4McTextInput.isPending(player));
        verify(callback, never()).accept(any());
    }

    @Test
    void compatibilityCancelTokenStillCancelsCaseInsensitively() {
        for (String token : List.of("cancel", "CANCEL", "cAnCeL")) {
            prompt();
            Git4McTextInput.request(player, "Commit message", callback);
            assertFalse(allowChat(token), token + " should cancel");
            assertFalse(Git4McTextInput.isPending(player), token + " should clear the prompt");
        }
        verify(callback, never()).accept(any());
    }

    @Test
    void normalTextReachesTheCallbackUnchanged() {
        prompt();
        Git4McTextInput.request(player, "Commit message", callback);

        // A '-' inside ordinary text is not a cancellation, and the answer is
        // passed through byte-for-byte (trimming is the callback's job).
        assertFalse(allowChat("  fixed the - bug  "));
        verify(callback).accept("  fixed the - bug  ");
        assertFalse(Git4McTextInput.isPending(player));
        assertTrue(sentText(player).stream().noneMatch(
                line -> line.contains("cancelled")));
    }

    @Test
    void blankAnswerIsRejectedWithTheDisplayedTokenAndStaysPending() {
        prompt();
        Git4McTextInput.request(player, "Commit message", callback);

        assertFalse(allowChat("   "));
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.equals("Please enter a non-empty answer or '-' to cancel.")));
        assertTrue(Git4McTextInput.isPending(player));
        verify(callback, never()).accept(any());

        // The same prompt still accepts a real answer after the rejection.
        assertFalse(allowChat("ok"));
        verify(callback).accept("ok");
        assertFalse(Git4McTextInput.isPending(player));
    }

    @Test
    void chatWithoutAPendingPromptIsLeftToVanilla() {
        prompt();
        assertTrue(Git4McTextInput.allowChat(chat("-"), player, null));
        assertTrue(Git4McTextInput.allowChat(chat("hello"), player, null));
        verify(player, never()).sendSystemMessage(any());
        verify(player, never()).closeContainer();
    }

    /** Stubs a fresh mocked player and answer callback. */
    private void prompt() {
        player = mock(ServerPlayer.class);
        when(player.getUUID()).thenReturn(PLAYER_UUID);
        @SuppressWarnings("unchecked")
        Consumer<String> mockedCallback = mock(Consumer.class);
        callback = mockedCallback;
    }

    private static PlayerChatMessage chat(String text) {
        return PlayerChatMessage.unsigned(PLAYER_UUID, text);
    }

    private boolean allowChat(String text) {
        return Git4McTextInput.allowChat(chat(text), player, null);
    }

    private static List<String> sentText(ServerPlayer player) {
        ArgumentCaptor<Component> captor = ArgumentCaptor.forClass(Component.class);
        verify(player, atLeastOnce()).sendSystemMessage(captor.capture());
        return captor.getAllValues().stream().map(Component::getString).toList();
    }
}
