package com.sassobullo.git4mc;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.sassobullo.git4mc.gui.GitChestMenu;
import com.sassobullo.git4mc.repo.CommitInfo;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.EntityEquipment;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.storage.LevelResource;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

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
 * Task 34: the current HEAD commit is clearly marked in both the {@code log}
 * command output ({@code HEAD ->} prefix, green) and the GUI commit log
 * ({@code (current HEAD)} lore line, green name), and a repository with no
 * commits (no HEAD) never errors.
 *
 * <p>The command tests follow the {@code Git4McReleasePromptTest} pattern:
 * the real dispatcher, real service, and real filesystem state below a
 * {@code @TempDir} save path, with the per-player runtime selection standing
 * in for the workspace dimension. The GUI test follows the
 * {@code Git4McGuiPaletteTest} pattern: the real {@code Git4McGui.openLog}
 * entry point with a mocked service, materialized into a real
 * {@link GitChestMenu}. Actual chest rendering remains real-client
 * verification.</p>
 */
class Git4McLogHeadMarkerTest {
    private static final UUID PLAYER_UUID =
            UUID.fromString("34b1c9d0-0000-4000-8000-000000000034");
    private static final String FIRST_ID = "1111111111111111111111111111111111111111";
    private static final String SECOND_ID = "2222222222222222222222222222222222222222";

    @TempDir
    Path tempDir;

    private MinecraftServer server;
    private ServerPlayer player;
    private Git4McService service;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        bindHeadMarkerItemComponents();
    }

    /**
     * Binds empty data-component prototypes for the items the driven log
     * menus render (commit entries, the empty-list barrier, and the
     * navigation/back arrows). Mirrors {@code Git4McGuiPaletteTest}; the
     * tests only assert item identity, names, and lore, so empty prototypes
     * are sufficient.
     */
    private static void bindHeadMarkerItemComponents() {
        Set<Item> menuItems = Set.of(Items.PAPER, Items.BARRIER, Items.ARROW);
        BuiltInRegistries.ITEM.listElements()
                .filter(reference -> menuItems.contains(reference.value()))
                .forEach(reference -> reference.bindComponents(DataComponentMap.EMPTY));
    }

    @BeforeEach
    void setUp() {
        server = mock(MinecraftServer.class);
        when(server.getWorldPath(LevelResource.DATA)).thenReturn(tempDir);
        service = Git4McCommands.service(server);
        // Filesystem-only repository state: "demo" starts commit-less (no
        // HEAD) and individual tests commit into it as needed.
        service.repositories().createRepository("demo");
        service.repositories().createRepository("empty");

        player = mock(ServerPlayer.class);
        when(player.permissions()).thenReturn(PermissionSet.ALL_PERMISSIONS);
        when(player.getUUID()).thenReturn(PLAYER_UUID);
    }

    @AfterEach
    void tearDown() {
        PlayerSelectionSync.selection().clear(PLAYER_UUID);
        Git4McCommands.close(server);
    }

    @Test
    void logCommandMarksTheHeadCommitInBothRootsAndFollowsCheckout() throws Exception {
        CommitInfo first = service.repositories().commitSnapshot(
                "demo", "first message", bytes("one"));
        CommitInfo second = service.repositories().commitSnapshot(
                "demo", "second message", bytes("two"));
        PlayerSelectionSync.selection().select(PLAYER_UUID, "demo");
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();

        // /git4mc log marks the HEAD commit (the newest here) with the
        // HEAD -> prefix and green style; the older commit stays plain.
        List<Component> lines = runLog(dispatcher, "git4mc log");
        List<String> texts = strings(lines);
        assertTrue(texts.contains("Commits in 'demo' (newest first):"));
        assertTrue(texts.stream().anyMatch(line -> line.startsWith("HEAD -> " + shortId(second.id()))
                && line.contains("second message")), "expected a marked HEAD line, got: " + texts);
        assertTrue(texts.stream().anyMatch(line -> line.startsWith(shortId(first.id()))
                && !line.contains("HEAD")), "expected an unmarked older line, got: " + texts);
        assertEquals(TextColor.GREEN, lineColor(lines, "HEAD -> " + shortId(second.id())));
        assertEquals(TextColor.GRAY, lineColor(lines, shortId(first.id())));

        // /g4m is a complete alias sharing one command tree: the marker
        // behavior is identical under the alias root.
        assertEquals(texts, strings(runLog(dispatcher, "g4m log")));

        // Moving HEAD to the older commit moves the marker with it: the
        // command compares commit ids explicitly instead of trusting the
        // list position.
        try (Git git = Git.open(tempDir.resolve("git4mc/repositories/demo/.git").toFile())) {
            git.checkout().setName(first.id()).call();
        }
        List<String> moved = strings(runLog(dispatcher, "git4mc log"));
        assertEquals(1, moved.stream().filter(line -> line.startsWith("HEAD -> ")).count(),
                "exactly one line may carry the HEAD marker, got: " + moved);
        assertTrue(moved.stream().anyMatch(line -> line.startsWith("HEAD -> " + shortId(first.id()))
                && line.contains("first message")), "expected the marker on the checked-out commit, got: " + moved);
    }

    @Test
    void logCommandWithoutCommitsReportsNoCommitsWithoutError() throws Exception {
        // A commit-less repository has no HEAD: the command reports the
        // empty log instead of failing, and emits no HEAD marker.
        PlayerSelectionSync.selection().select(PLAYER_UUID, "empty");
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();

        List<String> texts = strings(runLog(dispatcher, "git4mc log"));
        assertTrue(texts.contains("Repository 'empty' has no commits."), "got: " + texts);
        assertTrue(texts.stream().noneMatch(line -> line.contains("HEAD")), "got: " + texts);
    }

    @Test
    void guiLogMarksTheHeadEntryWithCurrentHeadLore() {
        CommitInfo first = new CommitInfo(FIRST_ID, "first message", "git4mc", Instant.EPOCH);
        CommitInfo second = new CommitInfo(SECOND_ID, "second message", "git4mc", Instant.EPOCH);
        Git4McService mocked = logMockService(List.of(second, first), Optional.of(second));

        GitChestMenu menu = openLogMenu(mocked);

        // The HEAD entry (slot 0) keeps its paper identity and short id but
        // gains the green name and the (current HEAD) lore line.
        ItemStack head = menu.getItem(0);
        assertEquals(Items.PAPER, head.getItem());
        assertEquals(shortId(SECOND_ID), head.getHoverName().getString());
        assertEquals(TextColor.GREEN, head.getHoverName().getStyle().getColor());
        assertTrue(lore(head).contains("(current HEAD)"), "got: " + lore(head));

        // The older entry stays visually plain: no marker line, yellow name.
        ItemStack other = menu.getItem(1);
        assertEquals(Items.PAPER, other.getItem());
        assertEquals(shortId(FIRST_ID), other.getHoverName().getString());
        assertEquals(TextColor.YELLOW, other.getHoverName().getStyle().getColor());
        assertFalse(lore(other).contains("(current HEAD)"), "got: " + lore(other));
    }

    @Test
    void guiLogWithoutCommitsShowsTheBarrierEntryWithoutError() {
        // No commits and no HEAD: the barrier entry renders and no error is
        // sent to the player.
        GitChestMenu menu = openLogMenu(logMockService(List.of(), Optional.empty()));

        assertEquals(Items.BARRIER, menu.getItem(0).getItem());
        assertEquals("No commits", menu.getItem(0).getHoverName().getString());
        verify(player, never()).sendSystemMessage(any());
    }

    /** A mocked service listing the given commits with the given HEAD id. */
    private Git4McService logMockService(List<CommitInfo> commits, Optional<CommitInfo> head) {
        Git4McService mocked = mock(Git4McService.class);
        when(mocked.log("demo")).thenReturn(commits);
        when(mocked.headCommit("demo")).thenReturn(head);
        return mocked;
    }

    /** Opens the real log list for the mocked player/service and materializes its menu. */
    private GitChestMenu openLogMenu(Git4McService mocked) {
        Git4McGui.openLog(player, mocked, mock(CommandBuildContext.class), "demo");

        ArgumentCaptor<MenuProvider> provider = ArgumentCaptor.forClass(MenuProvider.class);
        verify(player, atLeastOnce()).openMenu(provider.capture());
        Inventory inventory = new Inventory(player, new EntityEquipment());
        return (GitChestMenu) provider.getAllValues().get(provider.getAllValues().size() - 1)
                .createMenu(1, inventory, player);
    }

    /** Runs {@code log} through the real dispatcher with a fresh player source. */
    private List<Component> runLog(
            CommandDispatcher<CommandSourceStack> dispatcher, String command
    ) throws CommandSyntaxException {
        CommandSourceStack source = mock(CommandSourceStack.class);
        when(source.permissions()).thenReturn(PermissionSet.ALL_PERMISSIONS);
        when(source.isPlayer()).thenReturn(true);
        when(source.getEntity()).thenReturn(player);
        when(source.getPlayerOrException()).thenReturn(player);
        when(source.getServer()).thenReturn(server);
        // The mocked player stands in no dimension (level() is null), so the
        // task 29 resolution falls through to the runtime selection.
        assertEquals(1, dispatcher.execute(command, source));
        ArgumentCaptor<Component> captor = ArgumentCaptor.forClass(Component.class);
        verify(source, atLeastOnce()).sendSystemMessage(captor.capture());
        return captor.getAllValues();
    }

    /** The color of the line whose text starts with the given prefix. */
    private static TextColor lineColor(List<Component> lines, String linePrefix) {
        return lines.stream()
                .filter(line -> line.getString().startsWith(linePrefix))
                .findFirst()
                .map(line -> line.getStyle().getColor())
                .orElseThrow(() -> new AssertionError("no line starts with '" + linePrefix + "'"));
    }

    /** Registers the real git4mc tree with a block-registry stand-in context. */
    private CommandDispatcher<CommandSourceStack> registerCommands() {
        CommandBuildContext buildContext = mock(CommandBuildContext.class);
        when(buildContext.lookupOrThrow(Registries.BLOCK))
                .thenReturn(mock(HolderLookup.RegistryLookup.class));
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        Git4McCommands.register(dispatcher, buildContext);
        return dispatcher;
    }

    private static List<String> strings(List<Component> components) {
        return components.stream().map(Component::getString).toList();
    }

    private static List<String> lore(ItemStack stack) {
        ItemLore itemLore = stack.get(DataComponents.LORE);
        return itemLore == null ? List.of()
                : itemLore.lines().stream().map(Component::getString).toList();
    }

    private static String shortId(String id) {
        return id.length() <= 12 ? id : id.substring(0, 12);
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
