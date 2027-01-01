package com.sassobullo.git4mc;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.sassobullo.git4mc.download.SchematicHttpConfig;
import com.sassobullo.git4mc.gui.GitChestMenu;
import com.sassobullo.git4mc.gui.GitIgnoreMenu;
import com.sassobullo.git4mc.gui.GuiItems;
import com.sassobullo.git4mc.repo.CommitInfo;
import com.sassobullo.git4mc.repo.RepoInfo;
import com.sassobullo.git4mc.repo.RepoManager;
import com.sassobullo.git4mc.repo.ReleaseInfo;
import com.sassobullo.git4mc.repo.StatusInfo;
import com.sassobullo.git4mc.workspace.DimensionMetadata;
import com.sassobullo.git4mc.workspace.EntityPreset;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.blocks.BlockInput;
import net.minecraft.commands.arguments.blocks.BlockStateArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Server-side chest menus mirroring the {@code /git4mc} command family.
 *
 * <p>All actions are validated again when clicked. In particular, a menu left
 * open after an operator loses permission cannot perform a Git or world
 * operation. Text input is used only for values which are awkward to represent
 * as chest items, such as commit messages, release notes, refs, and block states.</p>
 */
public final class Git4McGui {
    private static final int LIST_ROWS = 6;
    private static final int PAGE_SIZE = 45;
    private static final int BACK_SLOT = 49;

    // Task 47: the .gitignore menu is a four-row container: rows 0-2 hold the
    // virtual ignore entries (the container capacity), the bottom row holds
    // the actions.  Entries that do not fit are listed in chat instead.
    // Task 48: slot 30 — previously reserved to keep the bottom row
    // extensible — carries the entity capture preset control.
    private static final int IGNORE_ROWS = 4;
    private static final int IGNORE_ENTRY_SLOTS = 27;
    private static final int IGNORE_ADD_SLOT = 27;
    private static final int IGNORE_REMOVE_SLOT = 28;
    private static final int IGNORE_CLEAR_SLOT = 29;
    private static final int IGNORE_PRESET_SLOT = 30;
    private static final int IGNORE_OVERFLOW_SLOT = 31;
    private static final int IGNORE_WORKSPACE_BACK_SLOT = 33;
    private static final int IGNORE_MAIN_MENU_BACK_SLOT = 34;

    private Git4McGui() {
    }

    /**
     * Task 29: the bare-root and {@code gui} entry point; task 39 removed
     * the duplicate {@code menu} subcommand, so {@code gui} is the single
     * GUI command. A player inside an assigned pool repository dimension
     * opens that repository's workspace menu directly; every other player
     * sees the main menu. Both command roots and the {@code gui}
     * subcommand route through this one method, so their player behavior
     * is identical.
     */
    public static void openRootMenu(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext
    ) {
        Optional<String> repository = Git4McCommands.repositoryInPoolDimension(player, service);
        if (repository.isPresent()) {
            openWorkspace(player, service, buildContext, repository.get());
        } else {
            openMainMenu(player, service, buildContext);
        }
    }

    /** Opens the main menu using the player's server and registry context. */
    public static void openMainMenu(ServerPlayer player) {
        openMainMenu(player, Git4McCommands.service(player), validationContext(player));
    }

    /**
     * Opens the main menu using an existing service and command context.
     *
     * <p>Task 29: the main menu acts on the player's own repository — the
     * current pool repository dimension first, then the runtime selection —
     * never on the server-global active repository. A player without either
     * sees the empty create/select menu. Repository actions re-resolve when
     * clicked, so a menu left open across a dimension change follows the
     * player's new location.</p>
     */
    public static void openMainMenu(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext
    ) {
        Objects.requireNonNull(service, "service");
        Objects.requireNonNull(buildContext, "buildContext");
        Optional<String> repository = playerRepository(player, service);
        if (repository.isEmpty()) {
            openEmptyMainMenu(player, service, buildContext);
            return;
        }
        String activeName = repository.get();
        openMenu(player, service, "Git4MC", 3, menu -> {
            action(menu, 10, item(Items.CHEST, "Repositories",
                    "List, create, and select repositories"), service,
                    p -> openRepositories(p, service, buildContext));
            // Task 35 design change (2027-01-01): creation asks for the
            // foundation configuration — material ('none' for no platform)
            // and base dimensions — before the workspace is created.
            action(menu, 11, item(Items.WRITABLE_BOOK, "Initialize repository",
                    "Create a repository and its workspace",
                    "Asks for the foundation material ('none' for no platform)",
                    "and the base dimensions; empty answers keep the defaults"), service,
                    p -> promptRepository(p, service, buildContext));
            // Task 50: the duplicate "Select repository" compass was removed;
            // slot 10 "Repositories" is the single list/select/teleport entry.
            action(menu, 13, item(Items.EMERALD, "Active: " + activeName,
                    "Click to view workspace status"), service,
                    p -> {
                        String resolved = Git4McCommands.resolvePlayerRepository(p, service);
                        sendStatus(p, service, resolved);
                        openWorkspace(p, service, buildContext, resolved);
                    });
            action(menu, 14, item(Items.BOOK, "Commit log",
                    "Browse and checkout commits"), service,
                    p -> openLog(p, service, buildContext,
                            Git4McCommands.resolvePlayerRepository(p, service)));
            // Task 43: tooltip-safe firework — no vanilla "Flight duration" line.
            action(menu, 15, releaseItem("Releases",
                    "List and load local releases"), service,
                    p -> openReleases(p, service, buildContext,
                            Git4McCommands.resolvePlayerRepository(p, service)));
            // Task 31: the commit action prompts for a subject and an
            // optional description, mirroring the release action's lore.
            action(menu, 16, item(Items.ANVIL, "Commit workspace",
                    "Enter a commit subject and optional description in chat"), service,
                    p -> promptCommit(p, service, buildContext,
                            Git4McCommands.resolvePlayerRepository(p, service)));
            action(menu, 19, item(Items.REDSTONE, "Checkout ref",
                    "Enter a commit, branch, tag, or revision"), service,
                    p -> promptCheckout(p, service, buildContext,
                            Git4McCommands.resolvePlayerRepository(p, service)));
            action(menu, 20, item(Items.KNOWLEDGE_BOOK, "Create release",
                    "Enter a release name and notes in chat"), service,
                    p -> promptRelease(p, service, buildContext,
                            Git4McCommands.resolvePlayerRepository(p, service)));
            action(menu, 21, item(Items.STRUCTURE_BLOCK, "Schematic export",
                    "Export the workspace, a commit, or a release"), service,
                    p -> openSchematics(p, service, buildContext,
                            Git4McCommands.resolvePlayerRepository(p, service)));
            action(menu, 22, item(Items.GRASS_BLOCK, "Place block beneath player",
                    "Choose a block or enter a block state"), service,
                    p -> openBlocks(p, service, buildContext,
                            Git4McCommands.resolvePlayerRepository(p, service)));
            action(menu, 23, item(Items.COMPASS, "Schematic HTTP",
                    "Enable, disable, or inspect the listener"), service,
                    p -> openHttp(p, service, buildContext));
            action(menu, 24, item(Items.PAPER, "Command help",
                    "Show /git4mc command help in chat"), service,
                    p -> Git4McCommands.sendHelp(p.createCommandSourceStack()));
        });
    }

    /**
     * Task 29: the player's repository for menu display and click-time
     * actions — the current pool repository dimension first, then the
     * runtime selection; empty when the player has neither (the menu then
     * offers the empty create/select state).
     */
    private static Optional<String> playerRepository(ServerPlayer player, Git4McService service) {
        Optional<String> inDimension = Git4McCommands.repositoryInPoolDimension(player, service);
        if (inDimension.isPresent()) {
            return inDimension;
        }
        return PlayerSelectionSync.selection().repositoryFor(player.getUUID());
    }

    private static void openEmptyMainMenu(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext
    ) {
        openMenu(player, service, "Git4MC", 3, menu -> {
            action(menu, 10, item(Items.BARRIER, "No repository selected",
                    "Create or select a repository to continue"), service,
                    p -> openRepositories(p, service, buildContext));
            action(menu, 11, item(Items.CHEST, "Repositories",
                    "List and select repositories"), service,
                    p -> openRepositories(p, service, buildContext));
            action(menu, 12, item(Items.WRITABLE_BOOK, "Initialize repository",
                    "Create a repository and its workspace",
                    "Asks for the foundation material ('none' for no platform)",
                    "and the base dimensions; empty answers keep the defaults"), service,
                    p -> promptRepository(p, service, buildContext));
            // Task 50: the duplicate "Select repository" compass was removed;
            // slot 11 "Repositories" is the single list/select entry and the
            // create action above remains the first-repository path.
            action(menu, 23, item(Items.COMPASS, "Schematic HTTP",
                    "Enable, disable, or inspect the listener"), service,
                    p -> openHttp(p, service, buildContext));
            action(menu, 24, item(Items.PAPER, "Command help",
                    "Show /git4mc command help in chat"), service,
                    p -> Git4McCommands.sendHelp(p.createCommandSourceStack()));
        });
    }

    /** Opens the repository list, including the create-repository action. */
    public static void openRepositories(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext
    ) {
        try {
            List<Entry> entries = new ArrayList<>();
            // Task 35 design change (2027-01-01): creation asks for the
            // foundation configuration after the name — material ('none' for
            // no platform) and base dimensions; empty answers keep the
            // defaults.
            entries.add(new Entry(item(Items.WRITABLE_BOOK, "Create repository",
                    "Type the name, foundation material ('none' for no platform)",
                    "and base dimensions in the anvil; empty answers keep the defaults"),
                    p -> promptRepository(p, service, buildContext)));
            for (RepoInfo repository : service.listRepositories()) {
                entries.add(new Entry(item(repositoryIconItem(service, buildContext, repository.name()),
                        repository.name(),
                        "Click to select this workspace",
                        "Directory: " + repository.directory().getFileName()), p -> {
                    // Task 29: per-player select — only the clicking player
                    // is selected and teleported (task 28 API); the
                    // server-global default is left untouched.
                    service.selectAndTeleport(p, repository.name());
                    success(p, "Selected repository '" + repository.name()
                            + "' and teleported to its workspace.");
                    openWorkspace(p, service, buildContext, repository.name());
                }));
            }
            openPagedList(player, service, "Git4MC repositories", entries,
                    p -> openMainMenu(p, service, buildContext));
        } catch (RuntimeException e) {
            error(player, e);
        }
    }

    /** Opens the workspace actions for a repository. */
    public static void openWorkspace(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext, String repository
    ) {
        openMenu(player, service, "Workspace: " + repository, 3, menu -> {
            service.repositories().openRepository(repository);
            StatusInfo status = service.status(repository);
            // Task 35 (GitHub issue #7): the per-repository base
            // configuration entry — foundation material, platform Y level,
            // and base size — mirroring the /git4mc foundation command
            // branch.  The lore shows the persisted values; a repository
            // without a pool assignment operates with the defaults.  Task 35
            // design change (2027-01-01): the rendering is shared with the
            // command output, so the no-platform sentinel shows as 'none
            // (no platform)'.
            String baseMaterial = service.foundationMaterial(repository).orElse(null);
            DimensionMetadata.Bounds baseBounds = service.workspaceBounds(repository)
                    .orElse(DimensionMetadata.Bounds.defaultBounds());
            action(menu, 8, item(Items.BRICKS, "Base configuration",
                    "Foundation material: " + Git4McCommands.foundationMaterialDisplay(baseMaterial),
                    "Foundation Y level: " + baseBounds.origin().getY(),
                    "Base size: " + Git4McCommands.formatSize(baseBounds.size()),
                    "Click to view and change"), service,
                    p -> openBaseConfig(p, service, buildContext, repository));
            action(menu, 10, item(Items.EMERALD, "Status: " + repository,
                    statusText(status), "Click to refresh status"), service,
                    p -> sendStatus(p, service, repository));
            action(menu, 11, item(Items.ANVIL, "Commit workspace",
                    "Capture and commit this repository"), service,
                    p -> promptCommit(p, service, buildContext, repository));
            action(menu, 12, item(Items.BOOK, "Commit log",
                    "Checkout a commit"), service,
                    p -> openLog(p, service, buildContext, repository));
            action(menu, 13, item(Items.REDSTONE, "Checkout ref",
                    "Restore a commit, branch, or tag"), service,
                    p -> promptCheckout(p, service, buildContext, repository));
            // Task 43: tooltip-safe firework — no vanilla "Flight duration" line.
            action(menu, 14, releaseItem("Releases",
                    "Load a release into this workspace"), service,
                    p -> openReleases(p, service, buildContext, repository));
            action(menu, 15, item(Items.KNOWLEDGE_BOOK, "Create release",
                    "Create a tag at the current HEAD"), service,
                    p -> promptRelease(p, service, buildContext, repository));
            action(menu, 16, item(Items.STRUCTURE_BLOCK, "Export schematic",
                    "Export workspace, commit, or release snapshots"), service,
                    p -> openSchematics(p, service, buildContext, repository));
            action(menu, 17, item(Items.LANTERN, "Set repository icon",
                    "Enter e.g. minecraft:stone to display in the repository list"), service,
                    p -> promptIcon(p, service, buildContext, repository));
            // Task 44: the "Reset repository icon" button and its clear API
            // were removed entirely; setting an icon (slot 17) and the default
            // chest fallback remain.
            action(menu, 19, item(Items.GRASS_BLOCK, "Place block beneath player",
                    "Restricted to this workspace region"), service,
                    p -> openBlocks(p, service, buildContext, repository));
            action(menu, 20, item(Items.ENDER_PEARL, "Teleport to workspace",
                    "Teleport to a safe position in this region"), service,
                    p -> {
                        // Task 29: the per-player API — selecting and
                        // teleporting only the clicking player into the
                        // repository's pool dimension (task 28). A failed
                        // call throws explicitly and leaves the player and
                        // their selection untouched.
                        service.selectAndTeleport(p, repository);
                        success(p, "Teleported to repository '" + repository + "'.");
                    });
            action(menu, 21, item(Items.STRUCTURE_VOID, "Export current workspace",
                    "Write a schematic without changing HEAD"), service,
                    p -> exportSchematic(p, service, repository, "",
                            () -> openWorkspace(p, service, buildContext, repository)));
            action(menu, 22, item(Items.CHEST, "Repositories", "Back to repository list"), service,
                    p -> openRepositories(p, service, buildContext));
            action(menu, 23, item(Items.ARROW, "Main menu", "Back to Git4MC"), service,
                    p -> openMainMenu(p, service, buildContext));
            // Task 30 (GitHub issue #1): the per-repository ignore filter,
            // mirroring the /git4mc gitignore command subtree.  Task 46:
            // ".gitignore" is the user-facing display name (the typed
            // command is "gitignore"); task 47 made the list container-first.
            action(menu, 24, item(Items.PAPER, ".gitignore",
                    "Blocks new captures omit in '" + repository + "'",
                    "Click to view and manage the list"), service,
                    p -> openBlockIgnores(p, service, buildContext, repository));
            // Task 38 (GitHub issue #10): the user-facing overworld exit and
            // the confirmed repository delete, mirroring the /git4mc
            // overworld and /git4mc delete commands.
            action(menu, 25, item(Items.GRASS_BLOCK, "Return to overworld",
                    "Teleport to the overworld and clear the repository selection"), service,
                    p -> {
                        p.closeContainer();
                        service.teleportToDefaultDestination(p);
                        success(p, "Returned to the overworld; repository selection cleared.");
                    });
            // Task 53: the delete button's display name is exactly
            // "DELETE REPOSITORY" in bold red; the confirmation flow and all
            // deletion safeguards are unchanged.
            action(menu, 26, GuiItems.lore(Items.TNT,
                    GuiItems.text("DELETE REPOSITORY", ChatFormatting.RED, ChatFormatting.BOLD),
                    List.of(
                            GuiItems.text("Permanently delete '" + repository + "': Git history,"
                                    + " workspace, and metadata", ChatFormatting.GRAY),
                            GuiItems.text("Type the repository name in chat to confirm",
                                    ChatFormatting.GRAY))), service,
                    p -> promptDelete(p, service, buildContext, repository));
        });
    }

    /**
     * Task 30 (GitHub issue #1) + task 47: the per-repository {@code .gitignore}
     * menu.  Task 46 renamed the user-facing wording to the {@code .gitignore}
     * display name; task 47 made the list container-first: ignored blocks are
     * displayed as virtual item entries in a {@link GitIgnoreMenu} container
     * (slots 0..{@value #IGNORE_ENTRY_SLOTS} - 1), chat is used only for the
     * entries that do not fit, and moving an entry into the player inventory
     * removes exactly its ignore rule.  The add prompt validates the entered
     * block at this GUI boundary and persists only the normalized registry ID
     * (like the display-icon flow), remove deliberately skips the registry
     * check so a stale entry stays removable, and clear resets the whole
     * list.  Ignored blocks stay in the live world; only new captures omit
     * them, and no entry is ever a real block drop or an item-entity spawn.
     * Task 48 added the entity capture preset control (slot {@value
     * #IGNORE_PRESET_SLOT}): a primary left-click cycles the repository's
     * mutually exclusive none/items/all preset, shown with its name and
     * capture policy.
     */
    public static void openBlockIgnores(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext, String repository
    ) {
        openIgnoreMenu(player, service, ".gitignore: " + repository, menu -> {
            renderIgnoreMenu(menu, service, buildContext, repository);
            // Chat fallback: only the entries that do not fit the container.
            sendIgnoreOverflow(player, service, repository);
        });
    }

    /** Opens the ignore menu with the operator gate and the error wrapper. */
    private static void openIgnoreMenu(
            ServerPlayer player, Git4McService service, String title, Consumer<GitIgnoreMenu> initializer
    ) {
        if (!Git4McCommands.canUse(player)) {
            player.sendSystemMessage(Component.literal(
                    "git4mc: You do not have permission to use git4mc.").withStyle(ChatFormatting.RED));
            return;
        }
        try {
            GitIgnoreMenu.openMoveOut(player, title, IGNORE_ROWS, initializer);
        } catch (RuntimeException e) {
            error(player, e);
        }
    }

    /**
     * Renders the ignore menu in place from the current stored list: the
     * virtual entries, the action buttons, the entity preset control, the
     * overflow indicator, and the pick-up hint listener.  Called on open,
     * after a clear, after a preset change, and after a move-out removed one
     * rule — the re-render keeps the container free of duplicate entries.
     */
    private static void renderIgnoreMenu(
            GitIgnoreMenu menu, Git4McService service, CommandBuildContext buildContext, String repository
    ) {
        List<String> ignored = service.ignoredBlocks(repository);
        menu.clearEntries();
        menu.clearActions();
        menu.clearItems();

        action(menu, IGNORE_ADD_SLOT, item(Items.WRITABLE_BOOK, "Add to .gitignore",
                "Enter e.g. minecraft:stone; new captures omit it"), service,
                p -> promptIgnoreAdd(p, service, buildContext, repository));
        action(menu, IGNORE_REMOVE_SLOT, item(Items.REDSTONE, "Remove from .gitignore",
                "Enter a stored block id; stale entries can be removed"), service,
                p -> promptIgnoreRemove(p, service, buildContext, repository));
        action(menu, IGNORE_CLEAR_SLOT, item(Items.CHEST, "Clear .gitignore",
                "New captures include every block again"), service, p -> {
                    service.clearIgnoredBlocks(repository);
                    success(p, "Cleared the .gitignore of '" + repository
                            + "'; new captures include every block again.");
                    renderIgnoreMenu(menu, service, buildContext, repository);
                });
        // Task 48: the entity capture preset control.  The guarded action
        // wrapper re-checks the operator permission at click time; only a
        // primary left-click runs it.
        action(menu, IGNORE_PRESET_SLOT, entityPresetStack(service.entityPreset(repository)), service,
                p -> cycleEntityPreset(p, menu, service, buildContext, repository));

        int shown = Math.min(ignored.size(), IGNORE_ENTRY_SLOTS);
        for (int index = 0; index < shown; index++) {
            registerIgnoreEntry(menu, service, buildContext, repository, ignored, index);
        }
        if (ignored.isEmpty()) {
            menu.setItem(0, item(Items.BARRIER, ".gitignore is empty",
                    "New captures in '" + repository + "' include every block"));
        } else if (ignored.size() > IGNORE_ENTRY_SLOTS) {
            // Chat-only overflow: the indicator re-lists the entries that do
            // not fit in the container capacity.
            int overflow = ignored.size() - IGNORE_ENTRY_SLOTS;
            menu.setItem(IGNORE_OVERFLOW_SLOT, item(Items.PAPER, overflow + " more in chat",
                    "Only " + IGNORE_ENTRY_SLOTS + " entries fit in the container",
                    "Click to list the rest in chat"));
            menu.setAction(IGNORE_OVERFLOW_SLOT, click -> guarded(click.player(), service,
                    () -> sendIgnoreOverflow(click.player(), service, repository)));
        }

        action(menu, IGNORE_WORKSPACE_BACK_SLOT, item(Items.ARROW, "Workspace",
                "Back to workspace actions"), service,
                p -> openWorkspace(p, service, buildContext, repository));
        action(menu, IGNORE_MAIN_MENU_BACK_SLOT, item(Items.CHEST, "Main menu",
                "Back to Git4MC"), service,
                p -> openMainMenu(p, service, buildContext));

        // Entries sit at slots 0..shown-1, so the clicked slot indexes the
        // rendered list directly; the hint teaches the move-out gesture.
        menu.setPickUpListener(click -> {
            int index = click.slot();
            if (index < 0 || index >= shown) {
                return; // defensive: no entry at the clicked slot
            }
            success(click.player(), "Picked up '" + ignored.get(index) + "' from the .gitignore of '"
                    + repository + "'. Click any slot in your inventory to move it there and remove"
                    + " this rule, or click the entry again to put it back.");
        });
    }

    /**
     * Registers one virtual ignore entry.  The move-out handler is the only
     * removal path that materializes anything: it re-checks the operator
     * permission at click time, refuses a full inventory without touching
     * the rule, removes exactly the one rule through the existing service
     * method (which persists immediately), and re-renders in place.  Stale
     * identifiers go through the same removeIgnoredBlock path, which
     * deliberately skips the registry check.
     */
    private static void registerIgnoreEntry(
            GitIgnoreMenu menu, Git4McService service, CommandBuildContext buildContext,
            String repository, List<String> ignored, int index
    ) {
        String blockId = ignored.get(index);
        ItemStack display = ignoreEntryStack(buildContext, repository, blockId, false);
        ItemStack held = ignoreEntryStack(buildContext, repository, blockId, true);
        menu.setEntry(index, display, held, click -> {
            ServerPlayer player = click.player();
            // Removal-type action: re-check the operator permission at click
            // time; a menu left open after a permission loss refuses it.
            if (!Git4McCommands.canUse(player)) {
                player.sendSystemMessage(Component.literal(
                        "git4mc: You do not have permission to use git4mc.")
                        .withStyle(ChatFormatting.RED));
                return false; // the entry returns to its slot; the rule stays
            }
            // A single-item stack is all-or-nothing: check for space before
            // touching the rule, so a full inventory keeps the rule and the
            // entry with clear feedback instead of losing either.
            ItemStack moved = display.copy();
            if (!hasInventorySpaceFor(player, moved)) {
                error(player, new IllegalArgumentException("Your inventory is full; the .gitignore"
                        + " rule for " + blockId + " was kept."));
                return false;
            }
            try {
                // The existing service method persists the removal immediately
                // (atomic-only store write); it skips the registry check, so
                // stale entries are removable through this path too.
                service.removeIgnoredBlock(repository, blockId);
            } catch (RuntimeException e) {
                // The store rolls its in-memory entry back on a failed
                // persist; no item was given yet, so nothing is duplicated.
                error(player, e);
                return false;
            }
            if (!player.getInventory().add(moved)) {
                // Defensive: the pre-check passed but the add still failed.
                // Restore the rule (best effort) and keep the entry.
                try {
                    service.addIgnoredBlock(repository, blockId);
                } catch (RuntimeException ignoredRestore) {
                    // The inventory-full report below stays the primary error.
                }
                error(player, new IllegalArgumentException("Your inventory is full; the .gitignore"
                        + " rule for " + blockId + " was kept."));
                return false;
            }
            success(player, "Removed " + blockId + " from the .gitignore of '" + repository
                    + "'; new captures include it again.");
            // Re-render in place: the moved entry is gone and no other entry
            // or rule is duplicated.  No item entity is ever spawned and no
            // live block is altered.
            renderIgnoreMenu(menu, service, buildContext, repository);
            return true;
        });
    }

    /**
     * Builds the display (or held) stack of one stored {@code .gitignore}
     * identifier.  A resolvable block renders as its item form; an identifier
     * that no longer resolves — or a block without an item form — renders as
     * the barrier placeholder so the entry stays listable and removable
     * instead of failing the whole menu.
     */
    private static ItemStack ignoreEntryStack(
            CommandBuildContext buildContext, String repository, String blockId, boolean held
    ) {
        ItemLike icon = Items.BARRIER;
        String status;
        try {
            Block block = parseBlock(buildContext, blockId).getState().getBlock();
            Item item = block.asItem();
            if (item == Items.AIR) {
                status = "This block has no item form; captures still omit it";
            } else {
                icon = item;
                status = "New captures of '" + repository + "' omit this block";
            }
        } catch (RuntimeException e) {
            // Stale or unresolvable identifier: placeholder representation.
            // The entry stays listable; removal skips the registry check.
            status = "Unresolvable block id; captures skip it";
        }
        Component name = GuiItems.text(blockId, held ? ChatFormatting.GREEN : ChatFormatting.YELLOW);
        if (held) {
            return GuiItems.lore(icon, name, List.of(
                    GuiItems.text("Held — click any inventory slot to move it there and remove"
                            + " this rule", ChatFormatting.GRAY),
                    GuiItems.text("Click the entry again to put it back", ChatFormatting.GRAY)));
        }
        return GuiItems.lore(icon, name, List.of(
                GuiItems.text(status, ChatFormatting.GRAY),
                GuiItems.text("Click to pick up, then drop it in your inventory to remove"
                        + " this rule", ChatFormatting.GRAY)));
    }

    /** Whether the player's inventory can hold the given single stack. */
    private static boolean hasInventorySpaceFor(ServerPlayer player, ItemStack stack) {
        Inventory inventory = player.getInventory();
        return inventory.getFreeSlot() >= 0 || inventory.getSlotWithRemainingSpace(stack) >= 0;
    }

    private static void promptIgnoreAdd(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext, String repository
    ) {
        // Task 49: single-line values moved from chat to the anvil GUI;
        // only the value itself changes transport, the validation and
        // persistence below are untouched.
        anvilPrompt(player, "Block to add to the .gitignore of '" + repository
                + "' (e.g. minecraft:stone)", null, true, text -> {
            // Validate against the block registry at this GUI boundary and
            // persist only the normalized block registry ID, like the
            // display-icon flow: block-state properties are irrelevant to
            // capture exclusion, so e.g. oak_stairs[facing=north] stores
            // minecraft:oak_stairs.
            String blockId = normalizeBlockId(buildContext, text);
            service.addIgnoredBlock(repository, blockId);
            success(player, "Added " + blockId + " to the .gitignore of '" + repository
                    + "': new captures omit it; existing snapshots keep it.");
            openBlockIgnores(player, service, buildContext, repository);
        });
    }

    private static void promptIgnoreRemove(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext, String repository
    ) {
        // Task 49: an anvil prompt; the suggestion is one of the currently
        // ignored ids, which is exactly the set of valid removal targets.
        List<String> ignored = service.ignoredBlocks(repository);
        anvilPrompt(player, "Block to remove from the .gitignore of '" + repository + "'",
                ignored.isEmpty() ? null : ignored.get(0), true, text -> {
            // Deliberately no registry check: an entry whose block no longer
            // resolves must still be removable so a stale ignore can be
            // cleaned up without clearing the whole list.
            String blockId = text.trim();
            if (!service.ignoredBlocks(repository).contains(blockId)) {
                success(player, "The .gitignore of '" + repository + "' does not contain "
                        + blockId + "; nothing to remove.");
                return;
            }
            service.removeIgnoredBlock(repository, blockId);
            success(player, "Removed " + blockId + " from the .gitignore of '" + repository
                    + "'; new captures include it again.");
            openBlockIgnores(player, service, buildContext, repository);
        });
    }

    /**
     * Task 47: the chat fallback for entries that do not fit in the container
     * capacity.  The container shows the first {@value #IGNORE_ENTRY_SLOTS}
     * identifiers; when the stored list is longer, the remainder is listed in
     * chat here (on open) and through the overflow indicator (on click).
     */
    private static void sendIgnoreOverflow(
            ServerPlayer player, Git4McService service, String repository
    ) {
        List<String> ignored = service.ignoredBlocks(repository);
        int overflow = ignored.size() - IGNORE_ENTRY_SLOTS;
        if (overflow <= 0) {
            return; // everything fits in the container; no chat fallback
        }
        success(player, "The .gitignore of '" + repository + "' has " + ignored.size()
                + " entries; only " + IGNORE_ENTRY_SLOTS + " fit in the container — the remaining"
                + " " + overflow + " are listed here:");
        for (String blockId : ignored.subList(IGNORE_ENTRY_SLOTS, ignored.size())) {
            player.sendSystemMessage(Component.literal(blockId).withStyle(ChatFormatting.GRAY));
        }
    }

    // ------------------------------------------------------------------
    // Task 48: the entity capture preset control
    // ------------------------------------------------------------------

    /**
     * Task 48: the next preset in the none → items → all cycle.  The three
     * presets are mutually exclusive; the control's click always advances to
     * the following one, so a selection replaces the previous one.
     */
    private static EntityPreset nextEntityPreset(EntityPreset preset) {
        EntityPreset[] values = EntityPreset.values();
        return values[(preset.ordinal() + 1) % values.length];
    }

    /**
     * Task 48: the preset control stack.  It shows the repository's current
     * preset clearly — the name plus the capture-policy wording shared with
     * the command side — the capture-only semantics (players are never
     * captured under any preset; existing snapshots keep entities), and the
     * preset the click would switch to.
     */
    private static ItemStack entityPresetStack(EntityPreset preset) {
        EntityPreset next = nextEntityPreset(preset);
        // The monster spawner stands for entities: this version has no
        // generic spawn-egg item.
        return GuiItems.lore(Items.SPAWNER,
                GuiItems.text("Entity preset: " + preset.settingName(), ChatFormatting.YELLOW),
                List.of(
                        GuiItems.text(preset.capturePolicy() + ".", ChatFormatting.GRAY),
                        GuiItems.text("Players are never captured under any preset;"
                                + " existing snapshots keep entities", ChatFormatting.DARK_GRAY),
                        GuiItems.text("Click to switch to " + next.settingName() + ": "
                                + next.capturePolicy(), ChatFormatting.YELLOW)));
    }

    /**
     * Task 48: the preset control's click handler.  The current preset is
     * re-read at click time — a change made elsewhere (for example through
     * {@code /git4mc gitignore entities}) between render and click is
     * respected — and the cycle advances to the next preset, replacing the
     * previous selection.  The selection persists immediately through the
     * service; the chat message mirrors the command-side wording.  Because
     * the control always advances, it can never land on the current preset,
     * so the command side's idempotent "already" message has no GUI
     * counterpart.  The menu re-renders in place so the control shows the
     * new preset.  Only a primary left-click reaches this handler and the
     * guarded action wrapper re-checks the operator permission first.
     */
    private static void cycleEntityPreset(
            ServerPlayer player, GitIgnoreMenu menu, Git4McService service,
            CommandBuildContext buildContext, String repository
    ) {
        EntityPreset next = nextEntityPreset(service.entityPreset(repository));
        service.setEntityPreset(repository, next);
        success(player, "Set the entity preset of '" + repository + "' to "
                + next.settingName() + ": " + next.capturePolicy()
                + "; existing snapshots keep them.");
        renderIgnoreMenu(menu, service, buildContext, repository);
    }

    /**
     * Opens a paginated commit log; clicking a commit checks it out.
     * Task 37 renamed this from the former {@code openHistory} to match
     * the canonical {@code log} command terminology. Task 34 marks the
     * current HEAD entry with a green name and a {@code (current HEAD)}
     * lore line.
     */
    public static void openLog(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext, String repository
    ) {
        try {
            // Task 34: resolve the HEAD id once. The log lists commits
            // reachable from HEAD newest-first, but the id is compared
            // explicitly so the marker never depends on the listing order.
            // A commit-less repository has no HEAD and simply gets no
            // marker (its empty list is reported below).
            Optional<String> headId = service.headCommit(repository).map(CommitInfo::id);
            List<Entry> entries = new ArrayList<>();
            for (CommitInfo commit : service.log(repository)) {
                boolean head = headId.isPresent() && headId.get().equals(commit.id());
                List<Component> lore = new ArrayList<>();
                lore.add(GuiItems.text(firstLine(commit.message()), ChatFormatting.GRAY));
                lore.add(GuiItems.text("Author: " + commit.author(), ChatFormatting.GRAY));
                if (head) {
                    lore.add(GuiItems.text("(current HEAD)", ChatFormatting.GREEN));
                }
                lore.add(GuiItems.text("Click to checkout and restore this commit", ChatFormatting.GRAY));
                entries.add(new Entry(GuiItems.lore(Items.PAPER,
                        GuiItems.text(shortId(commit.id()),
                                head ? ChatFormatting.GREEN : ChatFormatting.YELLOW),
                        lore), p -> {
                    checkoutRepository(service, repository, commit.id());
                    success(p, "Checked out " + shortId(commit.id()) + " in '" + repository + "'.");
                    openLog(p, service, buildContext, repository);
                }));
            }
            if (entries.isEmpty()) {
                entries.add(new Entry(item(Items.BARRIER, "No commits",
                        "Commit the workspace before checking out log entries"), p -> {
                }));
            }
            openPagedList(player, service, "Log: " + repository, entries,
                    p -> openWorkspace(p, service, buildContext, repository));
        } catch (RuntimeException e) {
            error(player, e);
        }
    }

    /** Opens the release list and the create-release action. */
    public static void openReleases(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext, String repository
    ) {
        try {
            List<Entry> entries = new ArrayList<>();
            entries.add(new Entry(item(Items.KNOWLEDGE_BOOK, "Create release",
                    "Enter a release name and notes in chat"),
                    p -> promptRelease(p, service, buildContext, repository)));
            for (ReleaseInfo release : service.listReleases(repository)) {
                // Task 43: tooltip-safe firework — the custom name, notes,
                // commit id, and click-to-load lore are unchanged.
                entries.add(new Entry(GuiItems.fireworkRocket(
                                GuiItems.text(release.name(), ChatFormatting.YELLOW),
                                List.of(
                                        GuiItems.text(release.notes().isBlank()
                                                ? "No release notes" : release.notes(),
                                                ChatFormatting.GRAY),
                                        GuiItems.text("Commit: " + shortId(release.commitId()),
                                                ChatFormatting.GRAY),
                                        GuiItems.text(
                                                "Click to load this release into the workspace",
                                                ChatFormatting.GRAY))),
                        p -> {
                            service.loadRelease(repository, release.name());
                            success(p, "Loaded release '" + release.name() + "' into '"
                                    + repository + "'.");
                            openWorkspace(p, service, buildContext, repository);
                        }));
            }
            openPagedList(player, service, "Releases: " + repository, entries,
                    p -> openWorkspace(p, service, buildContext, repository));
        } catch (RuntimeException e) {
            error(player, e);
        }
    }

    /** Opens schematic export choices for a repository. */
    public static void openSchematics(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext, String repository
    ) {
        openMenu(player, service, "Schematics: " + repository, 3, menu -> {
            action(menu, 10, item(Items.STRUCTURE_BLOCK, "Export current workspace",
                    "Capture the current blocks without committing"), service,
                    p -> exportSchematic(p, service, repository, "",
                            () -> openSchematics(p, service, buildContext, repository)));
            action(menu, 12, item(Items.BOOK, "Export a commit",
                    "Choose a commit from the log"), service,
                    p -> openCommitExports(p, service, buildContext, repository));
            // Task 43: tooltip-safe firework — no vanilla "Flight duration" line.
            action(menu, 14, releaseItem("Export a release",
                    "Choose a release tag"), service,
                    p -> openReleaseExports(p, service, buildContext, repository));
            action(menu, 16, item(Items.COMPASS, "HTTP downloads",
                    "Enable or inspect the schematic listener"), service,
                    p -> openHttp(p, service, buildContext));
            action(menu, 22, item(Items.ARROW, "Workspace", "Back to workspace actions"), service,
                    p -> openWorkspace(p, service, buildContext, repository));
            action(menu, 23, item(Items.CHEST, "Main menu", "Back to Git4MC"), service,
                    p -> openMainMenu(p, service, buildContext));
        });
    }

    /** Opens a paginated list of commit schematic exports. */
    public static void openCommitExports(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext, String repository
    ) {
        try {
            List<Entry> entries = new ArrayList<>();
            for (CommitInfo commit : service.log(repository)) {
                entries.add(new Entry(item(Items.STRUCTURE_BLOCK, "Export " + shortId(commit.id()),
                        firstLine(commit.message()), "Click to write this commit as a schematic"), p ->
                        exportSchematic(p, service, repository, commit.id(),
                                () -> openCommitExports(p, service, buildContext, repository))));
            }
            if (entries.isEmpty()) {
                entries.add(new Entry(item(Items.BARRIER, "No commits to export",
                        "Create a commit first"), p -> {
                }));
            }
            openPagedList(player, service, "Export commits: " + repository, entries,
                    p -> openSchematics(p, service, buildContext, repository));
        } catch (RuntimeException e) {
            error(player, e);
        }
    }

    /** Opens a paginated list of release schematic exports. */
    public static void openReleaseExports(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext, String repository
    ) {
        try {
            List<Entry> entries = new ArrayList<>();
            for (ReleaseInfo release : service.listReleases(repository)) {
                entries.add(new Entry(item(Items.STRUCTURE_BLOCK, "Export " + release.name(),
                        release.notes().isBlank() ? "No release notes" : release.notes(),
                        "Click to write this release as a schematic"), p ->
                        exportReleaseSchematic(p, service, repository, release.name(),
                                () -> openReleaseExports(p, service, buildContext, repository))));
            }
            if (entries.isEmpty()) {
                entries.add(new Entry(item(Items.BARRIER, "No releases to export",
                        "Create a release first"), p -> {
                }));
            }
            openPagedList(player, service, "Export releases: " + repository, entries,
                    p -> openSchematics(p, service, buildContext, repository));
        } catch (RuntimeException e) {
            error(player, e);
        }
    }

    /** Opens common block choices and a chat prompt for arbitrary block states. */
    public static void openBlocks(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext, String repository
    ) {
        openMenu(player, service, "Blocks: " + repository, 3, menu -> {
            BlockState[] states = {
                    Blocks.BEDROCK.defaultBlockState(), Blocks.GRASS_BLOCK.defaultBlockState(),
                    Blocks.DIRT.defaultBlockState(), Blocks.STONE.defaultBlockState(),
                    Blocks.SMOOTH_STONE.defaultBlockState(), Blocks.GLASS.defaultBlockState()
            };
            for (int i = 0; i < states.length; i++) {
                BlockState state = states[i];
                action(menu, 10 + i, item(state.getBlock(), state.getBlock().getName().getString(),
                        "Place beneath the player"), service,
                        p -> placeBlock(p, service, repository, state));
            }
            action(menu, 19, item(Items.WRITABLE_BOOK, "Custom block state",
                    "Enter e.g. minecraft:stone or minecraft:oak_log[axis=y]"), service,
                    p -> anvilPrompt(p, "Block state for '" + repository + "'", null, true, text -> {
                        BlockInput input = parseBlock(buildContext, text);
                        placeBlock(p, service, repository, input.getState());
                    }));
            action(menu, 22, item(Items.ARROW, "Workspace", "Back to workspace actions"), service,
                    p -> openWorkspace(p, service, buildContext, repository));
            action(menu, 23, item(Items.CHEST, "Main menu", "Back to Git4MC"), service,
                    p -> openMainMenu(p, service, buildContext));
        });
    }

    /** Opens HTTP listener controls. */
    public static void openHttp(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext
    ) {
        SchematicHttpConfig config = service.httpConfig();
        openMenu(player, service, "Schematic HTTP", 3, menu -> {
            action(menu, 10, item(Items.WOOL.lime(), "Enable HTTP",
                    "Use configured port " + config.port()), service,
                    p -> {
                        service.enableHttp(config.port());
                        success(p, "Enabled the schematic HTTP listener on port " + config.port() + ".");
                        openHttp(p, service, buildContext);
                    });
            action(menu, 11, item(Items.WRITABLE_BOOK, "Enable on a port",
                    "Enter a port from 0 to 65535"), service,
                    // Task 49: anvil prompt; the currently configured port is
                    // the natural suggestion.
                    p -> anvilPrompt(p, "Schematic HTTP port (0-65535)",
                            String.valueOf(config.port()), true, text -> {
                        int port = Integer.parseInt(text.trim());
                        if (port < 0 || port > 65535) {
                            throw new IllegalArgumentException("HTTP port must be between 0 and 65535");
                        }
                        service.enableHttp(port);
                        success(p, "Enabled the schematic HTTP listener on port " + port + ".");
                        openHttp(p, service, buildContext);
                    }));
            action(menu, 12, item(Items.WOOL.red(), "Disable HTTP",
                    "Stop the listener and persist disabled configuration"), service,
                    p -> {
                        service.disableHttp();
                        success(p, "Disabled the schematic HTTP listener.");
                        openHttp(p, service, buildContext);
                    });
            action(menu, 13, item(Items.COMPASS, "HTTP status",
                    "Configured=" + (config.enabled() ? "enabled" : "disabled"),
                    "Running=" + service.httpRunning(), "Host=" + config.host(),
                    "Port=" + config.port()), service,
                    p -> {
                        sendHttpStatus(p, service);
                        openHttp(p, service, buildContext);
                    });
            action(menu, 22, item(Items.ARROW, "Main menu", "Back to Git4MC"), service,
                    p -> openMainMenu(p, service, buildContext));
        });
    }

    /**
     * Task 35 (GitHub issue #7): the per-repository Base configuration menu —
     * the GUI counterpart of the {@code /git4mc foundation} command branch.
     * Shows the persisted foundation material, the platform Y level (the
     * bounds origin Y), and the base size (the bounds size), and configures
     * each through anvil prompts mirroring the repository-icon flow.  The
     * material input is validated at this GUI boundary — the reserved 'none'
     * token selects the no-platform sentinel, any other answer is checked
     * against the block registry and persists only the normalized registry
     * ID — and the level and size answers are shape-parsed here while every
     * ceiling is validated by the metadata store, reported through the
     * shared error path.  Task 35 design change (2027-01-01): the menu also
     * carries the direct "No platform" selection (the counterpart of the
     * {@code foundation material none} command form).  A material change
     * never rewrites an existing foundation (a reset is required); a bounds
     * change never moves, resizes, or erases an existing foundation or build
     * (it takes effect on the next workspace operation).
     */
    public static void openBaseConfig(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext, String repository
    ) {
        DimensionMetadata.Bounds bounds = service.workspaceBounds(repository)
                .orElse(DimensionMetadata.Bounds.defaultBounds());
        String material = service.foundationMaterial(repository).orElse(null);
        openMenu(player, service, "Base configuration: " + repository, 3, menu -> {
            action(menu, 10, item(Items.BRICKS, "Base configuration: " + repository,
                    "Foundation material: " + Git4McCommands.foundationMaterialDisplay(material),
                    "Foundation Y level: " + bounds.origin().getY(),
                    "Base size: " + Git4McCommands.formatSize(bounds.size()),
                    "Click to repeat this summary in chat"), service,
                    p -> sendBaseConfig(p, service, repository));
            action(menu, 11, item(Items.STONE, "Set foundation material",
                    "Enter e.g. minecraft:stone; 'none' for no platform",
                    "The default is minecraft:bedrock",
                    "An existing foundation is never rewritten:",
                    "reset the workspace for the change to take effect",
                    "Click to type the block in the anvil"), service,
                    p -> promptFoundationMaterial(p, service, buildContext, repository));
            action(menu, 12, item(Items.LADDER, "Set foundation Y level",
                    "Enter the platform Y level the foundation sits at",
                    "Takes effect on the next workspace operation;",
                    "an existing foundation or build never moves",
                    "Click to type the level in the anvil"), service,
                    p -> anvilPrompt(p, "Foundation Y level for '" + repository + "'",
                            String.valueOf(bounds.origin().getY()), true, text -> {
                        int level = Git4McCommands.parseWholeNumber(text, "foundation Y level");
                        service.setFoundationYLevel(repository, level);
                        success(p, "Set the foundation Y level of '" + repository + "' to "
                                + level + "; it takes effect on the next workspace operation."
                                + " An existing foundation or build never moves.");
                        openBaseConfig(p, service, buildContext, repository);
                    }));
            action(menu, 13, item(Items.MAP, "Set base size",
                    "Enter the base size as three numbers: X Y Z",
                    "Takes effect on the next workspace operation;",
                    "an existing foundation or build never resizes",
                    "Click to type the size in the anvil"), service,
                    p -> anvilPrompt(p, "Base size for '" + repository + "' (X Y Z)",
                            Git4McCommands.formatSize(bounds.size()), true, text -> {
                        Vec3i size = Git4McCommands.parseBaseSize(text);
                        service.setBaseSize(repository, size);
                        success(p, "Set the base size of '" + repository + "' to "
                                + Git4McCommands.formatSize(size)
                                + "; it takes effect on the next workspace operation."
                                + " An existing foundation or build never resizes.");
                        openBaseConfig(p, service, buildContext, repository);
                    }));
            // Task 35 design change (2027-01-01): the no-platform selection —
            // the GUI counterpart of the 'foundation material none' command
            // form.  It persists the reserved sentinel; no foundation layer
            // is laid and an existing foundation is never rewritten by the
            // change alone (a reset is required), exactly like any material
            // change.
            action(menu, 14, item(Items.BARRIER, "No platform",
                    "Lay no foundation layer at all",
                    "The workspace bottom stays air;",
                    "takes effect on the next reset or foundation laying;",
                    "an existing foundation is never rewritten by the change alone",
                    "Click to select no platform"), service,
                    p -> {
                        service.setFoundationMaterial(repository,
                                DimensionMetadata.NO_PLATFORM_MATERIAL);
                        success(p, Git4McCommands.foundationMaterialMessage(
                                repository, DimensionMetadata.NO_PLATFORM_MATERIAL));
                        openBaseConfig(p, service, buildContext, repository);
                    });
            action(menu, 22, item(Items.ARROW, "Workspace", "Back to workspace actions"), service,
                    p -> openWorkspace(p, service, buildContext, repository));
            action(menu, 23, item(Items.CHEST, "Main menu", "Back to Git4MC"), service,
                    p -> openMainMenu(p, service, buildContext));
        });
    }

    /**
     * Task 35: the GUI foundation-material prompt, mirroring
     * {@link #promptIcon}: an already configured material is the natural
     * suggestion (the no-platform sentinel suggests the 'none' token), and
     * the answer is validated at this GUI boundary — the reserved 'none'
     * token selects the no-platform sentinel, any other text is checked
     * against the block registry and persists only the normalized registry
     * ID.
     */
    private static void promptFoundationMaterial(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext, String repository
    ) {
        String current = service.foundationMaterial(repository).orElse(null);
        anvilPrompt(player, "Foundation material for '" + repository + "'"
                + " (e.g. minecraft:stone; 'none' for no platform;"
                + " the default is minecraft:bedrock)",
                DimensionMetadata.isNoPlatform(current) ? "none" : current, true, text -> {
            String material = Git4McCommands.parseFoundationMaterialAnswer(buildContext, text);
            service.setFoundationMaterial(repository, material);
            success(player, Git4McCommands.foundationMaterialMessage(repository, material));
            openBaseConfig(player, service, buildContext, repository);
        });
    }

    /** Task 35: repeats the base-configuration summary in chat. */
    private static void sendBaseConfig(ServerPlayer player, Git4McService service, String repository) {
        String material = service.foundationMaterial(repository).orElse(null);
        DimensionMetadata.Bounds bounds = service.workspaceBounds(repository)
                .orElse(DimensionMetadata.Bounds.defaultBounds());
        success(player, "Base configuration of '" + repository + "':");
        player.sendSystemMessage(Component.literal("Foundation material: "
                + Git4McCommands.foundationMaterialDisplay(material))
                .withStyle(ChatFormatting.GRAY));
        player.sendSystemMessage(Component.literal("Foundation Y level: " + bounds.origin().getY())
                .withStyle(ChatFormatting.GRAY));
        player.sendSystemMessage(Component.literal(
                "Base size: " + Git4McCommands.formatSize(bounds.size()))
                .withStyle(ChatFormatting.GRAY));
    }

    /**
     * Task 35 design change (2027-01-01): the "Initialize repository" flow —
     * the GUI counterpart of the player {@code init} creation prompts.  The
     * name prompt is followed by the foundation configuration: the material
     * ('none' for no platform, empty keeps the default bedrock) and the base
     * dimensions (empty keeps the default).  Every answer is collected
     * before anything is persisted — closing the anvil at any prompt cancels
     * the whole creation — and the shared apply step persists the
     * configuration before the workspace is initialized, so the first
     * foundation lay already uses it (or lays nothing).
     */
    private static void promptRepository(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext
    ) {
        anvilPrompt(player, "New repository name", null, true, text -> {
            String repository = RepoManager.validateRepositoryName(text.trim());
            anvilPrompt(player, "Foundation material for '" + repository + "'"
                    + " (e.g. minecraft:stone; 'none' for no platform;"
                    + " empty keeps the default minecraft:bedrock)", null, false,
                    materialText -> {
                String material = Git4McCommands.parseFoundationMaterialAnswer(
                        buildContext, materialText);
                anvilPrompt(player, "Base size for '" + repository + "'"
                        + " (X Y Z, e.g. 64 256 64; empty keeps the default"
                        + " 64 x 256 x 64)", null, false, sizeText -> {
                    Vec3i size = Git4McCommands.parseBaseSizeAnswer(sizeText);
                    Git4McCommands.createRepositoryWithFoundation(
                            service, repository, material, size);
                    success(player, "Initialized repository '" + repository
                            + "' and its workspace.");
                    openWorkspace(player, service, buildContext, repository);
                });
            });
        });
    }

    /**
     * Task 31: mirrors {@link #promptRelease} (name &rarr; notes): ask for the
     * commit subject first, then an optional description. {@code none}
     * (case-insensitive) means no description; {@code -} / {@code cancel} at
     * the description prompt aborts the whole commit (the subject is
     * discarded, nothing is committed), exactly like the release-notes prompt.
     *
     * <p>Task 49: the subject moved to the anvil GUI (taking the result
     * submits it, closing cancels); the description stays a chat prompt.</p>
     */
    private static void promptCommit(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext, String repository
    ) {
        // Task 49: the subject moved to the anvil GUI; the description below
        // stays a chat prompt (multiline). The first commit of a repository
        // gets the 'initial commit' suggestion advertised when the anvil
        // opens (the anvil text field cannot be pre-filled server-side).
        anvilPrompt(player, "Commit message for '" + repository + "'",
                service.headCommit(repository).isEmpty() ? "initial commit" : null, true, subject -> {
            prompt(player, service, "Commit description ('none' for no description)", description -> {
                byte[] snapshot = service.workspaceManager().captureWorkspace(repository);
                // Task 32: the GUI commit flow is player-only, so it records
                // the acting player as author/committer like the command flow.
                CommitInfo result = service.repositories().commitSnapshot(repository,
                        Git4McCommands.composeCommitMessage(subject, description), snapshot,
                        Git4McCommands.playerIdentity(player));
                success(player, "Committed " + shortId(result.id()) + " in '" + repository + "'.");
                openWorkspace(player, service, buildContext, repository);
            });
        });
    }

    private static void promptCheckout(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext, String repository
    ) {
        // Task 49: anvil prompt; the current HEAD commit is the most
        // relevant existing revision to suggest.
        anvilPrompt(player, "Commit, branch, tag, or revision for '" + repository + "'",
                service.headCommit(repository).map(CommitInfo::id).orElse(null), true, ref -> {
            checkoutRepository(service, repository, ref.trim());
            success(player, "Checked out '" + ref.trim() + "' and restored '" + repository + "'.");
            openLog(player, service, buildContext, repository);
        });
    }

    private static void promptRelease(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext, String repository
    ) {
        // Task 49: the release name moved to the anvil GUI; the notes below
        // stay a chat prompt (multiline).
        anvilPrompt(player, "Release name for '" + repository + "'", null, true, name -> {
            String releaseName = name.trim();
            prompt(player, service, "Release notes ('none' for no notes)", notes -> {
                String releaseNotes = notes.equalsIgnoreCase("none") ? "" : notes;
                ReleaseInfo result = service.createRelease(repository, releaseName, releaseNotes);
                success(player, "Created release '" + result.name() + "' in '" + repository + "'.");
                openReleases(player, service, buildContext, repository);
            });
        });
    }

    /**
     * Task 38 (GitHub issue #10): the GUI delete confirmation.  The player
     * must type the repository's exact name in chat; a wrong name deletes
     * nothing and says so, a blank answer is re-prompted, and {@code -} /
     * {@code cancel} aborts through {@link Git4McTextInput} — the same
     * contract as the {@code /git4mc delete} command flow.  On success the
     * repository list reopens: the deleted repository is gone from it, and
     * reopening the workspace menu for the deleted repository would fail.
     */
    private static void promptDelete(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext, String repository
    ) {
        prompt(player, service, "Type '" + repository + "' to permanently delete repository '"
                + repository + "' (Git history, workspace, and metadata); this cannot be undone",
                answer -> {
                    if (!answer.trim().equals(repository)) {
                        error(player, new IllegalArgumentException("The typed name did not match '"
                                + repository + "'; nothing was deleted."));
                        return;
                    }
                    service.deleteRepository(repository);
                    success(player, "Deleted repository '" + repository
                            + "' and everything git4mc persisted for it.");
                    openRepositories(player, service, buildContext);
                });
    }

    private static void promptIcon(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext, String repository
    ) {
        // Task 49: anvil prompt; an already configured icon is the natural
        // suggestion.
        anvilPrompt(player, "Icon block for '" + repository + "' (e.g. minecraft:stone)",
                service.repositoryIcon(repository).orElse(null), true, text -> {
            // Validate against the block registry at this GUI boundary and
            // persist only the normalized block registry ID: the repository
            // list renders the block's item form, which does not depend on
            // block-state properties, so e.g. oak_stairs[facing=north]
            // stores minecraft:oak_stairs.
            Block block = parseBlock(buildContext, text).getState().getBlock();
            String iconId = BuiltInRegistries.BLOCK.getKey(block).toString();
            service.setRepositoryIcon(repository, iconId);
            success(player, "Repository icon for '" + repository + "' set to " + iconId + ".");
            openWorkspace(player, service, buildContext, repository);
        });
    }

    /**
     * Resolves the display icon for a repository-list entry.  A missing
     * setting uses the default chest representation; a corrupt or
     * unresolvable stored identifier also falls back to the chest instead of
     * crashing the list.
     */
    private static ItemLike repositoryIconItem(
            Git4McService service, CommandBuildContext buildContext, String repository
    ) {
        Optional<String> storedIcon = service.repositoryIcon(repository);
        if (storedIcon.isEmpty()) {
            return Items.CHEST;
        }
        try {
            Item icon = parseBlock(buildContext, storedIcon.get()).getState().getBlock().asItem();
            // A block without a real item form would render as an empty
            // stack; keep the default representation instead.
            return icon == Items.AIR ? Items.CHEST : icon;
        } catch (RuntimeException e) {
            Git4Mc.LOGGER.warn("Repository '{}' has an unresolvable display icon '{}'; "
                    + "falling back to the default chest icon.", repository, storedIcon.get(), e);
            return Items.CHEST;
        }
    }

    private static void placeBlock(
            ServerPlayer player, Git4McService service, String repository, BlockState state
    ) {
        BlockPos position = service.workspaceManager().placeBlockBeneath(player, repository, state);
        success(player, "Placed block beneath you at " + format(position) + ".");
        openBlocks(player, service, validationContext(player), repository);
    }

    private static BlockInput parseBlock(CommandBuildContext context, String text) {
        try {
            StringReader reader = new StringReader(text.trim());
            BlockInput input = BlockStateArgument.block(context).parse(reader);
            if (reader.canRead()) {
                throw new IllegalArgumentException("Unexpected text after block state: " + reader.getRemaining());
            }
            return input;
        } catch (CommandSyntaxException e) {
            throw new IllegalArgumentException("Invalid block state: " + e.getMessage(), e);
        }
    }

    /**
     * Task 30 (GitHub issue #1): the block-id boundary validator shared by
     * the command and GUI ignore flows.  Parses block-state text against the
     * registry and returns the normalized block registry ID (e.g.
     * "minecraft:stone") — the value the ignore store persists.  Like the
     * display-icon flow, block-state properties are dropped, so e.g.
     * "oak_stairs[facing=north]" stores "minecraft:oak_stairs".  Text which
     * does not resolve to a real block fails with {@link
     * IllegalArgumentException}; the remove boundary deliberately does not
     * use this helper so stale entries stay removable.
     */
    public static String normalizeBlockId(CommandBuildContext context, String text) {
        Block block = parseBlock(context, text).getState().getBlock();
        return BuiltInRegistries.BLOCK.getKey(block).toString();
    }

    private static void checkoutRepository(Git4McService service, String repository, String ref) {
        service.checkoutRepository(repository, ref);
    }

    private static void exportSchematic(
            ServerPlayer player, Git4McService service, String repository, String ref, Runnable reopen
    ) {
        Path output = service.exportSchematic(repository, ref);
        String revision = ref == null || ref.isBlank() ? "workspace" : ref;
        String message = "Exported '" + repository + "' " + revision + " to " + output.getFileName();
        Optional<URI> uri = service.downloadUri(output);
        message += uri.isPresent() ? " | Download: " + uri.get()
                : " | Enable HTTP downloads to share it.";
        success(player, message);
        if (reopen != null) {
            reopen.run();
        }
    }

    private static void exportReleaseSchematic(
            ServerPlayer player, Git4McService service, String repository, String releaseName,
            Runnable reopen
    ) {
        Path output = service.exportReleaseSchematic(repository, releaseName);
        String message = "Exported '" + repository + "' release " + releaseName
                + " to " + output.getFileName();
        Optional<URI> uri = service.downloadUri(output);
        message += uri.isPresent() ? " | Download: " + uri.get()
                : " | Enable HTTP downloads to share it.";
        success(player, message);
        if (reopen != null) {
            reopen.run();
        }
    }

    private static void sendStatus(ServerPlayer player, Git4McService service, String repository) {
        success(player, "Repository '" + repository + "' | " + statusText(service.status(repository)));
    }

    private static void sendHttpStatus(ServerPlayer player, Git4McService service) {
        SchematicHttpConfig config = service.httpConfig();
        success(player, "Schematic HTTP: configured=" + (config.enabled() ? "enabled" : "disabled")
                + ", running=" + service.httpRunning() + ", host=" + config.host()
                + ", port=" + config.port());
    }

    private static String statusText(StatusInfo status) {
        if (status.isClean()) {
            // Task 36 (issue #8): the GUI mirrors the command wording.
            return "Nothing to commit";
        }
        // Task 36: list the changed paths and point at the commit command.
        return "Uncommitted changes: " + String.join(", ", status.getUncommittedChanges())
                + " — use /git4mc commit to save them";
    }

    private static String firstLine(String message) {
        return message.lines().findFirst().orElse("");
    }

    private static String shortId(String id) {
        return id.length() <= 12 ? id : id.substring(0, 12);
    }

    private static String format(BlockPos position) {
        return position.getX() + ", " + position.getY() + ", " + position.getZ();
    }

    private static CommandBuildContext validationContext(ServerPlayer player) {
        return Commands.createValidationContext(player.level().registryAccess());
    }

    private static ItemStack item(ItemLike item, String name, String... lore) {
        List<Component> lines = new ArrayList<>();
        for (String line : lore) {
            lines.add(GuiItems.text(line, ChatFormatting.GRAY));
        }
        return GuiItems.lore(item, GuiItems.text(name, ChatFormatting.YELLOW), lines);
    }

    /**
     * Task 43: the release-related firework button builder.  Mirrors
     * {@link #item} but uses the tooltip-safe firework stack, so the vanilla
     * "Flight duration: 1" line never appears before the custom lore.
     */
    private static ItemStack releaseItem(String name, String... lore) {
        List<Component> lines = new ArrayList<>();
        for (String line : lore) {
            lines.add(GuiItems.text(line, ChatFormatting.GRAY));
        }
        return GuiItems.fireworkRocket(GuiItems.text(name, ChatFormatting.YELLOW), lines);
    }

    private static void action(
            GitChestMenu menu, int slot, ItemStack stack, Git4McService service,
            Consumer<ServerPlayer> action
    ) {
        menu.setItem(slot, stack);
        menu.setAction(slot, click -> guarded(click.player(), service,
                () -> action.accept(click.player())));
    }

    private static void openPagedList(
            ServerPlayer player, Git4McService service, String title, List<Entry> entries,
            Consumer<ServerPlayer> back
    ) {
        int pageCount = Math.max(1, (entries.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        openMenu(player, service, title, LIST_ROWS, menu -> {
            menu.setNavigationButtons(true);
            menu.setPageCount(pageCount);
            menu.setPageChangeListener(page -> renderPage(menu, service, entries, page, back));
            renderPage(menu, service, entries, 0, back);
        });
    }

    private static void renderPage(
            GitChestMenu menu, Git4McService service, List<Entry> entries, int page,
            Consumer<ServerPlayer> back
    ) {
        menu.clearActions();
        Map<Integer, ItemStack> items = new HashMap<>();
        int start = page * PAGE_SIZE;
        int end = Math.min(entries.size(), start + PAGE_SIZE);
        for (int i = start; i < end; i++) {
            items.put(i - start, entries.get(i).item());
        }
        items.put(BACK_SLOT, item(Items.ARROW, "Back", "Return to the previous menu"));
        menu.setItems(items);
        for (int i = start; i < end; i++) {
            int slot = i - start;
            Entry entry = entries.get(i);
            menu.setAction(slot, click -> guarded(click.player(), service,
                    () -> entry.action().accept(click.player())));
        }
        menu.setAction(BACK_SLOT, click -> guarded(click.player(), service,
                () -> back.accept(click.player())));
    }

    private static void openMenu(
            ServerPlayer player, Git4McService service, String title, int rows,
            Consumer<GitChestMenu> initializer
    ) {
        if (!Git4McCommands.canUse(player)) {
            player.sendSystemMessage(Component.literal(
                    "git4mc: You do not have permission to use git4mc.").withStyle(ChatFormatting.RED));
            return;
        }
        try {
            GitChestMenu.open(player, title, rows, initializer);
        } catch (RuntimeException e) {
            error(player, e);
        }
    }

    private static void guarded(ServerPlayer player, Git4McService service, Runnable action) {
        if (!Git4McCommands.canUse(player)) {
            player.sendSystemMessage(Component.literal(
                    "git4mc: You do not have permission to use git4mc.").withStyle(ChatFormatting.RED));
            return;
        }
        try {
            action.run();
        } catch (RuntimeException e) {
            error(player, e);
        }
    }

    private static void prompt(
            ServerPlayer player, Git4McService service, String prompt, Consumer<String> callback
    ) {
        if (!Git4McCommands.canUse(player)) {
            player.sendSystemMessage(Component.literal(
                    "git4mc: You do not have permission to use git4mc.").withStyle(ChatFormatting.RED));
            return;
        }
        Git4McTextInput.request(player, prompt, text -> {
            if (!Git4McCommands.canUse(player)) {
                player.sendSystemMessage(Component.literal(
                        "git4mc: You do not have permission to use git4mc.")
                        .withStyle(ChatFormatting.RED));
                return;
            }
            try {
                callback.accept(text);
            } catch (RuntimeException e) {
                error(player, e);
            }
        });
    }

    /**
     * Task 49: the anvil-backed counterpart of {@link #prompt} for every
     * eligible single-line value. The vanilla anvil screen renders on
     * dedicated-server clients without a client mod; taking the result
     * submits the typed text, closing the anvil cancels. Permission is
     * checked when the prompt opens and again when the value is submitted,
     * exactly like the chat prompt.
     */
    private static void anvilPrompt(
            ServerPlayer player, String prompt, String suggestion, boolean required,
            Consumer<String> callback
    ) {
        if (!Git4McCommands.canUse(player)) {
            player.sendSystemMessage(Component.literal(
                    "git4mc: You do not have permission to use git4mc.").withStyle(ChatFormatting.RED));
            return;
        }
        Git4McAnvilPrompt.open(player, new Git4McAnvilPrompt.Request(
                prompt, suggestion, required, text -> {
            if (!Git4McCommands.canUse(player)) {
                player.sendSystemMessage(Component.literal(
                        "git4mc: You do not have permission to use git4mc.")
                        .withStyle(ChatFormatting.RED));
                return;
            }
            try {
                callback.accept(text);
            } catch (RuntimeException e) {
                error(player, e);
            }
        }));
    }

    private static void success(ServerPlayer player, String message) {
        player.sendSystemMessage(Component.literal(message).withStyle(ChatFormatting.GREEN));
    }

    private static void error(ServerPlayer player, RuntimeException error) {
        String message = error.getMessage() == null ? error.toString() : error.getMessage();
        player.sendSystemMessage(Component.literal("git4mc: " + message).withStyle(ChatFormatting.RED));
    }

    private record Entry(ItemStack item, Consumer<ServerPlayer> action) {
    }
}
