package com.sassobullo.git4mc;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.sassobullo.git4mc.gui.GitChestMenu;
import com.sassobullo.git4mc.repo.RepoManager;
import com.sassobullo.git4mc.workspace.DimensionMetadata;
import com.sassobullo.git4mc.workspace.PlayerRepositorySelection;
import com.sassobullo.git4mc.workspace.WorkspaceLayout;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.EntityEquipment;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.blockscan.BoxBlockMatcher;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyFloat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

/**
 * Task 29: the player/console command and GUI routing.  These tests lock the
 * acceptance criteria of the per-player resolution and the console policy:
 *
 * <ul>
 *   <li>Player resolution order: explicit argument (supplied by the command
 *       itself) &rarr; the player's current pool repository dimension &rarr;
 *       the runtime per-player selection &rarr; the explicit "no repository
 *       selected" error.</li>
 *   <li>Console commands never consume any player's selection: they keep the
 *       explicit-argument or server-global active repository behavior.</li>
 *   <li>Player {@code select}/{@code use} and the console {@code select}
 *       route through the task 28 APIs: only the requesting player is
 *       selected and teleported; the console remains the server-default
 *       writer.</li>
 *   <li>Bare {@code /git4mc} and {@code /g4m} open the same menu: the
 *       repository's workspace menu inside an assigned pool dimension, the
 *       main menu for a player with a selection, and the empty create/select
 *       menu otherwise.</li>
 * </ul>
 *
 * <p>Mock strategy: the {@code Git4McCommandsRootTest} mocked-server pattern
 * with the real service below a {@code @TempDir} save path.  The pool level
 * for the select/teleport case is a {@code stubOnly} mock whose block reads
 * hit an in-memory map (the {@code PlayerSelectTeleportTest} pattern); the
 * small pre-assigned bounds keep the region scans cheap.  Rendered menus and
 * actual client teleports remain real-client verification.</p>
 */
class Git4McPlayerRoutingTest {
    /** A free pool index for the pre-assigned test rows. */
    private static final int POOL_INDEX = 20;
    /** Small pre-assigned bounds for alpha: (0, 0, 0) with a 16 × 32 × 16 region. */
    private static final String ALPHA_ROW =
            POOL_INDEX + "\talpha\t0\t0\t0\t16\t32\t16\t";

    @TempDir
    Path tempDir;

    private MinecraftServer server;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        bindMenuItems();
    }

    /**
     * Binds empty data-component prototypes for every item the driven menus
     * render (the {@code Git4McGuiRepositoryIconTest} pattern): the menu
     * initializer builds real {@code ItemStack}s during {@code createMenu},
     * and the tests assert item identity per slot.
     */
    private static void bindMenuItems() {
        Set<Item> menuItems = Set.of(
                Items.CHEST, Items.WRITABLE_BOOK, Items.COMPASS, Items.EMERALD,
                Items.BOOK, Items.FIREWORK_ROCKET, Items.ANVIL, Items.REDSTONE,
                Items.KNOWLEDGE_BOOK, Items.STRUCTURE_BLOCK, Items.GRASS_BLOCK,
                Items.PAPER, Items.BARRIER, Items.LANTERN, Items.ENDER_PEARL,
                Items.STRUCTURE_VOID, Items.ARROW,
                // Task 38: the workspace menu now renders the delete action.
                Items.TNT);
        BuiltInRegistries.ITEM.listElements()
                .filter(reference -> menuItems.contains(reference.value()))
                .forEach(reference -> reference.bindComponents(DataComponentMap.EMPTY));
    }

    @BeforeEach
    void setUp() {
        // The selection store is static (task 27): reset around every test so
        // cases never observe leaked selections.
        clearSelections();
        server = mock(MinecraftServer.class);
        when(server.getWorldPath(LevelResource.DATA)).thenReturn(tempDir);
        when(server.isSameThread()).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        clearSelections();
        Git4McCommands.close(server);
    }

    // --- acceptance: player resolution order --------------------------------

    @Test
    void playerCommandsResolveDimensionBeforeSelection()
            throws CommandSyntaxException, IOException {
        createRepositories("alpha", "beta");
        writeMetadataRow(ALPHA_ROW);
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();

        // (a) Inside alpha's pool dimension the dimension wins even though
        // the runtime selection says beta.
        ServerPlayer inDimension = mockPlayer("routing-dimension");
        stubPlayerDimension(inDimension, DimensionMetadata.dimensionId(POOL_INDEX));
        PlayerSelectionSync.selection().select(inDimension.getUUID(), "beta");
        CommandSourceStack inDimensionSource = playerSource(inDimension, server);
        assertEquals(1, dispatcher.execute("git4mc log", inDimensionSource));
        assertTrue(sentText(inDimensionSource).contains("Repository 'alpha' has no commits."));

        // (b) Outside a pool dimension the selection decides.
        ServerPlayer selected = mockPlayer("routing-selection");
        stubPlayerDimension(selected, Level.OVERWORLD);
        PlayerSelectionSync.selection().select(selected.getUUID(), "beta");
        CommandSourceStack selectedSource = playerSource(selected, server);
        assertEquals(1, dispatcher.execute("git4mc log", selectedSource));
        assertTrue(sentText(selectedSource).contains("Repository 'beta' has no commits."));

        // (c) Neither location nor selection: the explicit "no repository
        // selected" error, not a silent fallback to the server default.
        ServerPlayer lost = mockPlayer("routing-lost");
        stubPlayerDimension(lost, Level.OVERWORLD);
        CommandSourceStack lostSource = playerSource(lost, server);
        assertEquals(0, dispatcher.execute("git4mc log", lostSource));
        assertTrue(failureText(lostSource).stream().anyMatch(line -> line.contains(
                "No repository selected: stand inside a repository workspace"
                        + " or select one with /git4mc select <repo>")),
                "expected the explicit no-selection error");
    }

    // --- acceptance: console never consumes a player's selection ------------

    @Test
    void consoleNeverConsumesPlayerSelection() throws CommandSyntaxException, IOException {
        createRepositories("alpha", "beta");
        // A persisted server-global default (beta) exactly like the durable
        // state WorkspaceManager.initializeWorkspace would have produced.
        Path repositoryRoot = tempDir.resolve("git4mc/repositories");
        WorkspaceLayout.forRepositoryRoot(repositoryRoot).regionFor("beta");
        Files.createDirectories(repositoryRoot.resolve(".git4mc"));
        Files.writeString(repositoryRoot.resolve(".git4mc/active-repository"), "beta\n");

        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();
        CommandSourceStack console = consoleSource();

        // The console acts on the server default, never on alice's selection.
        ServerPlayer alice = mockPlayer("console-alice");
        stubPlayerDimension(alice, Level.OVERWORLD);
        PlayerSelectionSync.selection().select(alice.getUUID(), "alpha");
        assertEquals(1, dispatcher.execute("git4mc log", console));
        assertTrue(sentText(console).contains("Repository 'beta' has no commits."));
        // The player command resolves alice's own repository instead.
        CommandSourceStack aliceSource = playerSource(alice, server);
        assertEquals(1, dispatcher.execute("git4mc log", aliceSource));
        assertTrue(sentText(aliceSource).contains("Repository 'alpha' has no commits."));

        // The repository-list marker follows the same split: the console
        // marks the server default, the player marks their own repository.
        assertEquals(1, dispatcher.execute("g4m repositories", console));
        assertTrue(sentText(console).stream().anyMatch(line -> line.contains("* beta")));
        assertEquals(1, dispatcher.execute("g4m repositories", aliceSource));
        assertTrue(sentText(aliceSource).stream().anyMatch(line -> line.contains("* alpha")));

        // With no server default the console fails explicitly instead of
        // borrowing any player's selection.
        Git4McCommands.service(server).workspaceManager().clearActiveRepository();
        assertEquals(0, dispatcher.execute("git4mc log", console));
        assertTrue(failureText(console).stream().anyMatch(line ->
                line.contains("No git4mc workspace repository is selected")));
    }

    // --- acceptance: select routing (player vs console, task 52) --------------

    @Test
    void playerSelectTeleportsOnlyRequestingPlayerAndConsoleWritesTheServerDefault()
            throws CommandSyntaxException, IOException {
        createRepositories("alpha", "beta");
        writeMetadataRow(ALPHA_ROW);
        // Legacy pre-assignment for beta so the console select path stays a
        // pure default-writer check without a full region scan.
        WorkspaceLayout.forRepositoryRoot(tempDir.resolve("git4mc/repositories"))
                .regionFor("beta");
        Map<BlockPos, BlockState> alphaBlocks = new HashMap<>();
        ServerLevel alphaLevel = stubPoolLevel(DimensionMetadata.dimensionId(POOL_INDEX),
                alphaBlocks, new AtomicInteger());
        stubLegacyWorkspaceLevel();

        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();

        ServerPlayer alice = mockPlayer("select-alice");
        stubPlayerDimension(alice, Level.OVERWORLD);
        when(alice.getName()).thenReturn(Component.literal("alice"));
        when(alice.teleportTo(any(ServerLevel.class), anyDouble(), anyDouble(), anyDouble(),
                any(), anyFloat(), anyFloat(), anyBoolean())).thenReturn(true);
        ServerPlayer bob = mockPlayer("select-bob");
        // Alice carries an old selection; the command must replace it for her
        // alone through the task 28 API.
        PlayerSelectionSync.selection().select(alice.getUUID(), "beta");

        // Player select: only alice is selected and teleported; the
        // server-global default is untouched.
        CommandSourceStack aliceSource = playerSource(alice, server);
        assertEquals(1, dispatcher.execute("git4mc select alpha", aliceSource));
        assertEquals(Optional.of("alpha"),
                PlayerSelectionSync.selection().repositoryFor(alice.getUUID()));
        // Bounds origin (0, 0, 0) + size (16, 32, 16): centre spawn (8, 1, 8).
        verify(alice).teleportTo(eq(alphaLevel), eq(8.5), eq(1.0), eq(8.5),
                any(), eq(0f), eq(0f), eq(true));
        assertTrue(sentText(aliceSource).stream().anyMatch(line ->
                line.contains("Selected repository 'alpha' and teleported to its workspace.")));
        assertNull(Git4McCommands.service(server).workspaceManager().activeRepository(),
                "player select must not write the server-global default");
        // Bob was never touched by alice's command.
        verify(bob, never()).teleportTo(any(ServerLevel.class), anyDouble(), anyDouble(),
                anyDouble(), any(), anyFloat(), anyFloat(), anyBoolean());
        assertEquals(Optional.empty(), PlayerSelectionSync.selection().repositoryFor(bob.getUUID()));

        // Task 52: select repeats the per-player routing (idempotent
        // re-select: the foundation is complete, so no further world writes
        // happen and the teleport repeats). The duplicate use alias is gone.
        assertEquals(1, dispatcher.execute("git4mc select alpha", aliceSource));
        verify(alice, times(2)).teleportTo(eq(alphaLevel), eq(8.5), eq(1.0), eq(8.5),
                any(), eq(0f), eq(0f), eq(true));
        assertEquals(Optional.of("alpha"),
                PlayerSelectionSync.selection().repositoryFor(alice.getUUID()));

        // Console select (re-run, task 52): the explicit repository remains
        // the new server default; no player's selection changes, nobody
        // teleports.
        CommandSourceStack console = consoleSource();
        assertEquals(1, dispatcher.execute("g4m select beta", console));
        assertEquals("beta",
                Git4McCommands.service(server).workspaceManager().requireActiveRepository());
        assertTrue(sentText(console).stream().anyMatch(line ->
                line.contains("Selected repository 'beta'.")));
        assertEquals(1, dispatcher.execute("git4mc select beta", console));
        assertEquals("beta",
                Git4McCommands.service(server).workspaceManager().requireActiveRepository());
        assertEquals(Optional.of("alpha"),
                PlayerSelectionSync.selection().repositoryFor(alice.getUUID()),
                "console select must not consume or replace a player's selection");
        assertEquals(Optional.empty(), PlayerSelectionSync.selection().repositoryFor(bob.getUUID()));
    }

    // --- acceptance: bare-root GUI routing parity ----------------------------

    @Test
    void bareRootOpensTheSameMenuForBothCommandNames()
            throws CommandSyntaxException, IOException {
        createRepositories("alpha");
        writeMetadataRow(ALPHA_ROW);
        // Task 40: the workspace menu's status entry refreshes the working
        // file, and the refresh now captures the repository's resolved
        // destination — alpha's pool region. A real server has the pool
        // dimension loaded eagerly at startup (task 26), so stub it here:
        // without the level the status refresh fails explicitly instead of
        // rendering the menu.
        stubPoolLevel(DimensionMetadata.dimensionId(POOL_INDEX),
                new HashMap<>(), new AtomicInteger());
        CommandDispatcher<CommandSourceStack> dispatcher = registerCommands();

        // (a) Inside alpha's pool dimension both names open alpha's
        // workspace menu (slot 10 is the emerald status entry).
        ServerPlayer inPool = mockPlayer("root-pool");
        stubPlayerDimension(inPool, DimensionMetadata.dimensionId(POOL_INDEX));
        assertEquals(1, dispatcher.execute("git4mc", playerSource(inPool, server)));
        assertEquals(1, dispatcher.execute("g4m", playerSource(inPool, server)));
        assertEquals(Items.EMERALD, materializedMenu(inPool, 0, 100).getItem(10).getItem());
        assertEquals(Items.EMERALD, materializedMenu(inPool, 1, 101).getItem(10).getItem());

        // (b) Outside a pool dimension without a selection both names open
        // the empty create/select menu (slot 10 is the barrier entry).
        ServerPlayer empty = mockPlayer("root-empty");
        stubPlayerDimension(empty, Level.OVERWORLD);
        assertEquals(1, dispatcher.execute("git4mc", playerSource(empty, server)));
        assertEquals(1, dispatcher.execute("g4m", playerSource(empty, server)));
        assertEquals(Items.BARRIER, materializedMenu(empty, 0, 100).getItem(10).getItem());
        assertEquals(Items.BARRIER, materializedMenu(empty, 1, 101).getItem(10).getItem());

        // (c) Outside a pool dimension with a selection both names open the
        // main menu (slot 10 is the chest repositories entry).
        ServerPlayer selected = mockPlayer("root-selected");
        stubPlayerDimension(selected, Level.OVERWORLD);
        PlayerSelectionSync.selection().select(selected.getUUID(), "alpha");
        assertEquals(1, dispatcher.execute("git4mc", playerSource(selected, server)));
        assertEquals(1, dispatcher.execute("g4m", playerSource(selected, server)));
        assertEquals(Items.CHEST, materializedMenu(selected, 0, 100).getItem(10).getItem());
        assertEquals(Items.CHEST, materializedMenu(selected, 1, 101).getItem(10).getItem());
    }

    // --- helpers --------------------------------------------------------------

    /** Emulates the task 27 server-stop reset through the public store API. */
    private static void clearSelections() {
        PlayerRepositorySelection store = PlayerSelectionSync.selection();
        for (UUID player : store.snapshot().keySet()) {
            store.clear(player);
        }
    }

    private void createRepositories(String... names) {
        RepoManager repositories = new RepoManager(tempDir.resolve("git4mc/repositories"));
        for (String name : names) {
            repositories.createRepository(name);
        }
    }

    private void writeMetadataRow(String row) throws IOException {
        Path stateFile = tempDir.resolve("git4mc/dimension-metadata.tsv");
        Files.createDirectories(stateFile.getParent());
        Files.writeString(stateFile,
                "# git4mc dimension metadata v2\n" + row + "\n", StandardCharsets.UTF_8);
    }

    private CommandDispatcher<CommandSourceStack> registerCommands() {
        CommandBuildContext buildContext = mock(CommandBuildContext.class);
        when(buildContext.lookupOrThrow(Registries.BLOCK))
                .thenReturn(mock(HolderLookup.RegistryLookup.class));
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        Git4McCommands.register(dispatcher, buildContext);
        return dispatcher;
    }

    private ServerPlayer mockPlayer(String seed) {
        ServerPlayer player = mock(ServerPlayer.class);
        when(player.permissions()).thenReturn(PermissionSet.ALL_PERMISSIONS);
        when(player.getUUID()).thenReturn(UUID.nameUUIDFromBytes(
                seed.getBytes(StandardCharsets.UTF_8)));
        return player;
    }

    /** Stubs the player's current dimension for the task 29 resolution. */
    private void stubPlayerDimension(ServerPlayer player, ResourceKey<Level> dimension) {
        ServerLevel level = mock(ServerLevel.class, withSettings().stubOnly());
        when(level.dimension()).thenReturn(dimension);
        when(player.level()).thenReturn(level);
    }

    private void stubPlayerDimension(ServerPlayer player, Identifier dimensionId) {
        stubPlayerDimension(player, ResourceKey.create(Registries.DIMENSION, dimensionId));
    }

    /**
     * An in-memory pool level for the select/teleport path (the
     * {@code PlayerSelectTeleportTest} pattern): stub-only, block reads hit
     * the map, chunk loading and the border satisfy the validation checks.
     */
    private ServerLevel stubPoolLevel(Identifier dimensionId, Map<BlockPos, BlockState> blocks,
            AtomicInteger writes) {
        ServerLevel level = mock(ServerLevel.class, withSettings().stubOnly());
        when(level.dimension()).thenReturn(ResourceKey.create(Registries.DIMENSION, dimensionId));
        when(level.getServer()).thenReturn(server);
        when(level.isClientSide()).thenReturn(false);
        DimensionType dimensionType = mock(DimensionType.class, withSettings().stubOnly());
        when(dimensionType.minY()).thenReturn(0);
        when(dimensionType.height()).thenReturn(256);
        when(level.dimensionType()).thenReturn(dimensionType);
        WorldBorder border = mock(WorldBorder.class, withSettings().stubOnly());
        when(border.isWithinBounds(any(AABB.class))).thenReturn(true);
        when(level.getWorldBorder()).thenReturn(border);
        LevelChunk chunk = mock(LevelChunk.class, withSettings().stubOnly());
        ServerChunkCache chunkSource = mock(ServerChunkCache.class, withSettings().stubOnly());
        when(chunkSource.getChunk(anyInt(), anyInt(), anyBoolean())).thenReturn(chunk);
        when(level.getChunkSource()).thenReturn(chunkSource);
        // Task 40: the workspace-menu status refresh captures the pool region,
        // and capture scans it through vanilla's block scanner
        // (StructureTemplate.fillFromWorld -> findBlocksIn). Feed the
        // in-memory block map through chunk sections exactly like the
        // BuildSnapshotTest RestoreTestWorld pattern, or the scan resolves to
        // null instead of the stubbed blocks.
        when(level.registryAccess()).thenReturn(
                RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
        when(level.getMinSectionY()).thenReturn(0);
        when(level.getMaxSectionY()).thenReturn(15);
        when(level.getChunk(anyInt(), anyInt())).thenReturn(chunk);
        when(chunk.getMinY()).thenReturn(0);
        when(chunk.getSectionIndexFromSectionY(anyInt()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(chunk.getSection(anyInt())).thenAnswer(invocation -> {
            int sectionY = invocation.getArgument(0);
            LevelChunkSection section = mock(LevelChunkSection.class, withSettings().stubOnly());
            when(section.maybeHas(any())).thenReturn(true);
            when(section.getBlockState(anyInt(), anyInt(), anyInt())).thenAnswer(state ->
                    blocks.getOrDefault(new BlockPos(
                            state.<Integer>getArgument(0),
                            sectionY * 16 + state.<Integer>getArgument(1),
                            state.<Integer>getArgument(2)), Blocks.AIR.defaultBlockState()));
            return section;
        });
        when(level.findBlocksIn(any(BlockPos.class), any(BlockPos.class)))
                .thenAnswer(invocation -> new BoxBlockMatcher(
                        level, invocation.getArgument(0), invocation.getArgument(1)));
        when(level.getBlockState(any(BlockPos.class))).thenAnswer(invocation -> {
            BlockState state = blocks.get(invocation.<BlockPos>getArgument(0).immutable());
            return state != null ? state : Blocks.AIR.defaultBlockState();
        });
        when(level.setBlock(any(BlockPos.class), any(BlockState.class), anyInt()))
                .thenAnswer(invocation -> {
                    writes.incrementAndGet();
                    blocks.put(invocation.<BlockPos>getArgument(0).immutable(),
                            invocation.getArgument(1));
                    return true;
                });
        when(level.setBlock(any(BlockPos.class), any(BlockState.class), anyInt(), anyInt()))
                .thenAnswer(invocation -> {
                    writes.incrementAndGet();
                    blocks.put(invocation.<BlockPos>getArgument(0).immutable(),
                            invocation.getArgument(1));
                    return true;
                });
        when(level.getEntities(nullable(net.minecraft.world.entity.Entity.class),
                any(AABB.class), any()))
                .thenReturn(List.of());
        when(server.getLevel(ResourceKey.create(Registries.DIMENSION, dimensionId)))
                .thenReturn(level);
        return level;
    }

    /** Stubs the legacy shared workspace dimension for the console select path. */
    private void stubLegacyWorkspaceLevel() {
        ServerLevel legacy = mock(ServerLevel.class, withSettings().stubOnly());
        when(legacy.dimension()).thenReturn(WorkspaceLayout.WORKSPACE_DIMENSION);
        DimensionType dimensionType = mock(DimensionType.class, withSettings().stubOnly());
        when(dimensionType.minY()).thenReturn(0);
        when(dimensionType.height()).thenReturn(256);
        when(legacy.dimensionType()).thenReturn(dimensionType);
        WorldBorder border = mock(WorldBorder.class, withSettings().stubOnly());
        when(border.isWithinBounds(any(AABB.class))).thenReturn(true);
        when(legacy.getWorldBorder()).thenReturn(border);
        when(server.getLevel(WorkspaceLayout.WORKSPACE_DIMENSION)).thenReturn(legacy);
    }

    private CommandSourceStack playerSource(
            ServerPlayer player, MinecraftServer server
    ) throws CommandSyntaxException {
        CommandSourceStack source = mock(CommandSourceStack.class);
        when(source.permissions()).thenReturn(PermissionSet.ALL_PERMISSIONS);
        when(source.isPlayer()).thenReturn(true);
        when(source.getEntity()).thenReturn(player);
        when(source.getPlayerOrException()).thenReturn(player);
        when(source.getServer()).thenReturn(server);
        return source;
    }

    private CommandSourceStack consoleSource() {
        CommandSourceStack source = mock(CommandSourceStack.class);
        when(source.permissions()).thenReturn(PermissionSet.ALL_PERMISSIONS);
        // isPlayer() stays false and getEntity() stays null, like the console.
        when(source.getServer()).thenReturn(server);
        return source;
    }

    /**
     * Materializes the menu shown to the player at the given 0-based
     * {@code openMenu} index and returns its real {@link GitChestMenu}
     * (the {@code Git4McGuiRepositoryIconTest} pattern).
     */
    private GitChestMenu materializedMenu(ServerPlayer player, int menuIndex, int containerId) {
        ArgumentCaptor<MenuProvider> provider = ArgumentCaptor.forClass(MenuProvider.class);
        verify(player, atLeastOnce()).openMenu(provider.capture());
        Inventory inventory = new Inventory(player, new EntityEquipment());
        return (GitChestMenu) provider.getAllValues().get(menuIndex)
                .createMenu(containerId, inventory, player);
    }

    /** Both chat channels of a command source: system messages and failures. */
    private static List<String> sentText(CommandSourceStack source) {
        List<String> lines = new ArrayList<>();
        ArgumentCaptor<Component> system = ArgumentCaptor.forClass(Component.class);
        verify(source, atLeast(0)).sendSystemMessage(system.capture());
        system.getAllValues().forEach(component -> lines.add(component.getString()));
        ArgumentCaptor<Component> failure = ArgumentCaptor.forClass(Component.class);
        verify(source, atLeast(0)).sendFailure(failure.capture());
        failure.getAllValues().forEach(component -> lines.add(component.getString()));
        return lines;
    }

    private static List<String> failureText(CommandSourceStack source) {
        ArgumentCaptor<Component> failure = ArgumentCaptor.forClass(Component.class);
        verify(source, atLeast(0)).sendFailure(failure.capture());
        return failure.getAllValues().stream().map(Component::getString).toList();
    }
}