package com.sassobullo.git4mc;

import com.sassobullo.git4mc.gui.Git4McAnvilMenu;
import net.minecraft.SharedConstants;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.EntityEquipment;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Task 49: the anvil-backed single-line prompt state machine. The tests
 * drive the real {@link Git4McAnvilPrompt} record with mocked
 * {@link ServerPlayer}s and real {@link Git4McAnvilMenu} instances
 * materialized from the {@link MenuProvider} the prompt opened — the
 * {@code Git4McGuiBlockIgnoreTest} menu-capture pattern. Taking the result
 * is simulated at the prompt gate ({@link Git4McAnvilPrompt#allowsTake}
 * plus {@link Git4McAnvilPrompt#complete}); the full vanilla click chain
 * through a real client remains task 41's verification.
 */
class Git4McAnvilPromptTest {
    private static final UUID PLAYER_UUID =
            UUID.fromString("49b1c9d0-0000-4000-8000-000000000049");
    private static final UUID OTHER_UUID =
            UUID.fromString("49b1c9d0-0000-4000-8000-000000000050");

    private ServerPlayer player;
    private ServerPlayer other;
    private AtomicReference<String> submitted;
    private int submittedCount;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        // The prompt anvil renders a paper placeholder; unit tests must bind
        // the component prototype the ItemStack constructors require (the
        // Git4McGuiBlockIgnoreTest pattern — datapack baking never runs).
        BuiltInRegistries.ITEM.listElements()
                .filter(reference -> reference.value() == Items.PAPER)
                .forEach(reference -> reference.bindComponents(DataComponentMap.EMPTY));
    }

    @BeforeEach
    void setUp() {
        player = mockPlayer(PLAYER_UUID);
        other = mockPlayer(OTHER_UUID);
        submitted = new AtomicReference<>();
        submittedCount = 0;
    }

    @AfterEach
    void clearPendingPrompts() {
        Git4McAnvilPrompt.clear();
        Git4McTextInput.clear();
    }

    @Test
    void openAdvertisesThePromptHintsAndRegistersThePendingRecord() {
        Git4McAnvilPrompt.open(player, request("Commit message for 'demo'",
                "initial commit", true));

        assertTrue(Git4McAnvilPrompt.isPending(player));
        verify(player).openMenu(any(MenuProvider.class));
        List<String> lines = sentText(player);
        assertTrue(lines.contains("Commit message for 'demo'"), "the prompt line is shown");
        assertTrue(lines.stream().anyMatch(line -> line.startsWith(
                "Type your answer in the anvil and take the result item")),
                "the take-to-submit hint is shown");
        assertTrue(lines.contains("Suggestion: initial commit"),
                "the suggestion is advertised because the anvil field cannot be pre-filled");
        assertFalse(lines.stream().anyMatch(line -> line.contains("empty name")),
                "a required prompt does not advertise the empty-value submission");
        assertEquals(0, submittedCount, "opening never submits");
    }

    @Test
    void optionalPromptsAdvertiseTheEmptyNameSubmission() {
        Git4McAnvilPrompt.open(player, request("Block to remove", null, false));

        assertTrue(sentText(player).stream().anyMatch(line ->
                line.equals("Take the item with an empty name to submit an empty value.")));
        assertTrue(sentText(player).stream().noneMatch(line -> line.startsWith("Suggestion:")),
                "no suggestion line without a suggestion");
    }

    @Test
    void takingTheResultSubmitsTheTypedValue() {
        Git4McAnvilPrompt.open(player, request("Commit message for 'demo'", null, true));
        Git4McAnvilMenu menu = materializedAnvil(0);
        menu.setItemName("Add a farm");

        assertTrue(Git4McAnvilPrompt.allowsTake(menu, player));
        Git4McAnvilPrompt.complete(menu, player);

        assertEquals("Add a farm", submitted.get());
        assertEquals(1, submittedCount);
        assertFalse(Git4McAnvilPrompt.isPending(player), "the record is consumed by the submit");
    }

    @Test
    void optionalFieldSubmitsAnEmptyValueWhenTakenUnnamed() {
        // The anvil replacement for the chat 'none' sentinel: an untouched
        // (or cleared) optional field submits the empty string, not a cancel.
        Git4McAnvilPrompt.open(player, request("Release notes", null, false));
        Git4McAnvilMenu menu = materializedAnvil(0);

        assertTrue(Git4McAnvilPrompt.allowsTake(menu, player),
                "an optional field never rejects a blank take");
        Git4McAnvilPrompt.complete(menu, player);
        assertEquals("", submitted.get());

        // A typed-then-cleared field submits the empty value as well.
        Git4McAnvilPrompt.open(player, request("Release notes", null, false));
        Git4McAnvilMenu cleared = materializedAnvil(1);
        cleared.setItemName("draft notes");
        cleared.setItemName("");
        assertTrue(Git4McAnvilPrompt.allowsTake(cleared, player));
        Git4McAnvilPrompt.complete(cleared, player);
        assertEquals("", submitted.get());
        assertEquals(2, submittedCount);
    }

    @Test
    void requiredFieldRejectsABlankTakeWithoutSubmitting() {
        Git4McAnvilPrompt.open(player, request("New repository name", null, true));
        Git4McAnvilMenu menu = materializedAnvil(0);

        assertFalse(Git4McAnvilPrompt.allowsTake(menu, player),
                "a blank take is rejected before the item is granted");
        assertTrue(sentText(player).stream().anyMatch(line ->
                line.equals("This value cannot be empty; type something, or close the anvil to cancel.")));
        assertEquals(0, submittedCount);
        assertTrue(Git4McAnvilPrompt.isPending(player), "the prompt stays open for a retry");

        // The same prompt accepts a real answer after the rejection.
        menu.setItemName("demo-repo");
        assertTrue(Git4McAnvilPrompt.allowsTake(menu, player));
        Git4McAnvilPrompt.complete(menu, player);
        assertEquals("demo-repo", submitted.get());
        assertFalse(Git4McAnvilPrompt.isPending(player));
    }

    @Test
    void closingTheAnvilCancelsWithoutSideEffects() {
        Git4McAnvilPrompt.open(player, request("New repository name", null, true));
        Git4McAnvilMenu menu = materializedAnvil(0);
        menu.setItemName("typed but never taken");

        // The server close path (ESC / GUI replacement) ends in removed().
        menu.removed(player);

        assertFalse(Git4McAnvilPrompt.isPending(player), "closing cancels the prompt");
        assertEquals(0, submittedCount, "cancellation never runs the callback");
        assertNull(submitted.get());
        assertTrue(sentText(player).stream().noneMatch(line -> line.contains("cancelled")),
                "closing is a silent cancel: no confirmation chat noise");
    }

    @Test
    void openingAnAnvilPromptReplacesAPendingChatPrompt() {
        AtomicReference<String> chat = new AtomicReference<>();
        Git4McTextInput.request(player, "Chat prompt", chat::set);
        assertTrue(Git4McTextInput.isPending(player));

        Git4McAnvilPrompt.open(player, request("Anvil prompt", null, true));

        assertFalse(Git4McTextInput.isPending(player),
                "the chat prompt is replaced (one pending input per player)");
        assertTrue(Git4McAnvilPrompt.isPending(player));
        assertNull(chat.get(), "the replaced chat prompt never runs");
    }

    @Test
    void aChatPromptReplacesAnOpenAnvilPrompt() {
        Git4McAnvilPrompt.open(player, request("Anvil prompt", null, true));
        Git4McAnvilMenu menu = materializedAnvil(0);

        // Git4McTextInput.request closes the current container; the real
        // server routes that close through the menu's removed() hook.
        menu.removed(player);
        AtomicReference<String> chat = new AtomicReference<>();
        Git4McTextInput.request(player, "Chat prompt", chat::set);

        assertFalse(Git4McAnvilPrompt.isPending(player),
                "closing the anvil for a chat prompt cancels it");
        assertTrue(Git4McTextInput.isPending(player));
        assertEquals(0, submittedCount);
    }

    @Test
    void aStaleMenuCannotSubmitAfterTheRecordWasReplaced() {
        AtomicReference<String> first = new AtomicReference<>();
        Git4McAnvilPrompt.open(player, new Git4McAnvilPrompt.Request(
                "First prompt", null, true, first::set));
        Git4McAnvilMenu stale = materializedAnvil(0);
        stale.setItemName("value for the first prompt");

        // A second prompt for the same player replaces the record.
        Git4McAnvilPrompt.open(player, request("Second prompt", null, true));
        Git4McAnvilMenu current = materializedAnvil(1);

        assertFalse(Git4McAnvilPrompt.allowsTake(stale, player),
                "the replaced menu can no longer take");
        Git4McAnvilPrompt.complete(stale, player);
        assertNull(first.get(), "the replaced record never runs its callback");

        current.setItemName("value for the second prompt");
        assertTrue(Git4McAnvilPrompt.allowsTake(current, player));
        Git4McAnvilPrompt.complete(current, player);
        assertEquals("value for the second prompt", submitted.get());
        assertFalse(Git4McAnvilPrompt.isPending(player));
    }

    @Test
    void aWrongPlayerCannotActOnThePrompt() {
        Git4McAnvilPrompt.open(player, request("Commit message", null, true));
        Git4McAnvilMenu menu = materializedAnvil(0);
        menu.setItemName("stolen value");

        // The other player has no pending record at all.
        assertFalse(Git4McAnvilPrompt.allowsTake(menu, other));
        Git4McAnvilPrompt.complete(menu, other);
        assertEquals(0, submittedCount);
        assertTrue(Git4McAnvilPrompt.isPending(player), "the owner's prompt is untouched");

        // Even a player with their own pending prompt cannot act: the menu's
        // record is not theirs (identity guard).
        Git4McAnvilPrompt.open(other, request("Other player's prompt", null, true));
        assertFalse(Git4McAnvilPrompt.allowsTake(menu, other));
        Git4McAnvilPrompt.complete(menu, other);
        assertEquals(0, submittedCount);
        assertTrue(Git4McAnvilPrompt.isPending(player));
        assertTrue(Git4McAnvilPrompt.isPending(other));
    }

    @Test
    void disconnectCancelsThePendingAnvilPrompt() {
        // The session-end cleanup (the DISCONNECT handler entry point): the
        // record dies with the player and no late take can ever submit.
        Git4McAnvilPrompt.open(player, request("Commit message", null, true));
        Git4McAnvilMenu menu = materializedAnvil(0);
        menu.setItemName("typed before disconnecting");

        Git4McAnvilPrompt.cancel(player);

        assertFalse(Git4McAnvilPrompt.isPending(player));
        assertFalse(Git4McAnvilPrompt.allowsTake(menu, player));
        Git4McAnvilPrompt.complete(menu, player);
        assertEquals(0, submittedCount, "a post-disconnect take never submits");
    }

    @Test
    void serverStopClearsAllPrompts() {
        Git4McAnvilPrompt.open(player, request("Commit message", null, true));
        Git4McAnvilPrompt.open(other, request("Release name", null, true));

        Git4McAnvilPrompt.clear();

        assertFalse(Git4McAnvilPrompt.isPending(player));
        assertFalse(Git4McAnvilPrompt.isPending(other));
    }

    @Test
    void aCallbackFailureIsReportedAndThePromptIsStillConsumed() {
        Git4McAnvilPrompt.open(player, new Git4McAnvilPrompt.Request(
                "Commit message", null, true,
                value -> {
                    submittedCount++;
                    throw new IllegalArgumentException("boom");
                }));
        Git4McAnvilMenu menu = materializedAnvil(0);
        menu.setItemName("value");

        assertTrue(Git4McAnvilPrompt.allowsTake(menu, player));
        Git4McAnvilPrompt.complete(menu, player);

        assertEquals(1, submittedCount);
        assertFalse(Git4McAnvilPrompt.isPending(player),
                "a failing submit is consumed, not retried silently");
        assertTrue(sentText(player).stream().anyMatch(line -> line.equals("git4mc: boom")));
    }

    @Test
    void submitClosesTheAnvilOnlyWhileItIsStillTheOpenContainer() {
        Git4McAnvilPrompt.open(player, request("Commit message", null, true));
        Git4McAnvilMenu menu = materializedAnvil(0);
        menu.setItemName("value");
        // The real server has the anvil as the player's open container.
        player.containerMenu = menu;

        Git4McAnvilPrompt.complete(menu, player);

        verify(player).closeContainer();

        // A callback that already replaced the menu (a follow-up prompt or
        // GUI screen) must not be closed by the submit.
        Git4McAnvilPrompt.open(player, request("Commit message", null, true));
        Git4McAnvilMenu replaced = materializedAnvil(1);
        replaced.setItemName("value");
        player.containerMenu = mock(net.minecraft.world.inventory.AbstractContainerMenu.class);

        Git4McAnvilPrompt.complete(replaced, player);

        verify(player, org.mockito.Mockito.times(1)).closeContainer();
    }

    @Test
    void removedAfterSubmitIsANoOp() {
        Git4McAnvilPrompt.open(player, request("Commit message", null, true));
        Git4McAnvilMenu menu = materializedAnvil(0);
        menu.setItemName("value");
        Git4McAnvilPrompt.complete(menu, player);

        // The close that follows a submit reaches removed() as well; the
        // consumed record must not run anything a second time.
        menu.removed(player);

        assertEquals(1, submittedCount);
        assertFalse(Git4McAnvilPrompt.isPending(player));
    }

    /** A mocked player with the stubs the prompt flow reads. */
    private static ServerPlayer mockPlayer(UUID uuid) {
        ServerPlayer player = mock(ServerPlayer.class);
        when(player.getUUID()).thenReturn(uuid);
        when(player.getName()).thenReturn(Component.literal("Steve"));
        return player;
    }

    /** A request recording every submitted value. */
    private Git4McAnvilPrompt.Request request(String prompt, String suggestion, boolean required) {
        return new Git4McAnvilPrompt.Request(prompt, suggestion, required, value -> {
            submittedCount++;
            submitted.set(value);
        });
    }

    /**
     * Materializes the anvil menu shown to the player at the given 0-based
     * {@code openMenu} index (the {@code Git4McGuiBlockIgnoreTest} pattern).
     */
    private Git4McAnvilMenu materializedAnvil(int menuIndex) {
        ArgumentCaptor<MenuProvider> provider = ArgumentCaptor.forClass(MenuProvider.class);
        verify(player, atLeastOnce()).openMenu(provider.capture());
        Inventory inventory = new Inventory(player, new EntityEquipment());
        return (Git4McAnvilMenu) provider.getAllValues().get(menuIndex)
                .createMenu(menuIndex + 1, inventory, player);
    }

    private List<String> sentText(ServerPlayer target) {
        ArgumentCaptor<Component> captor = ArgumentCaptor.forClass(Component.class);
        verify(target, atLeastOnce()).sendSystemMessage(captor.capture());
        return captor.getAllValues().stream().map(Component::getString).toList();
    }
}
