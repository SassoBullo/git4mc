package com.sassobullo.git4mc;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.sassobullo.git4mc.download.SchematicHttpConfig;
import com.sassobullo.git4mc.gui.GitChestMenu;
import com.sassobullo.git4mc.gui.GuiItems;
import com.sassobullo.git4mc.repo.CommitInfo;
import com.sassobullo.git4mc.repo.RepoInfo;
import com.sassobullo.git4mc.repo.ReleaseInfo;
import com.sassobullo.git4mc.repo.StatusInfo;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.blocks.BlockInput;
import net.minecraft.commands.arguments.blocks.BlockStateArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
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

    private Git4McGui() {
    }

    /**
     * Task 29: the bare-root and {@code gui}/{@code menu} entry point. A
     * player inside an assigned pool repository dimension opens that
     * repository's workspace menu directly; every other player sees the main
     * menu. Both command names route through this one method, so their
     * player behavior is identical.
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
            action(menu, 11, item(Items.WRITABLE_BOOK, "Initialize repository",
                    "Create a repository and its workspace"), service,
                    p -> promptRepository(p, service, buildContext));
            action(menu, 12, item(Items.COMPASS, "Select repository",
                    "Choose the active workspace"), service,
                    p -> openRepositories(p, service, buildContext));
            action(menu, 13, item(Items.EMERALD, "Active: " + activeName,
                    "Click to view workspace status"), service,
                    p -> {
                        String resolved = Git4McCommands.resolvePlayerRepository(p, service);
                        sendStatus(p, service, resolved);
                        openWorkspace(p, service, buildContext, resolved);
                    });
            action(menu, 14, item(Items.BOOK, "Commit history",
                    "Browse and checkout commits"), service,
                    p -> openHistory(p, service, buildContext,
                            Git4McCommands.resolvePlayerRepository(p, service)));
            action(menu, 15, item(Items.FIREWORK_ROCKET, "Releases",
                    "List and load local releases"), service,
                    p -> openReleases(p, service, buildContext,
                            Git4McCommands.resolvePlayerRepository(p, service)));
            action(menu, 16, item(Items.ANVIL, "Commit workspace",
                    "Enter a commit message in chat"), service,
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
                    "Create a repository and its workspace"), service,
                    p -> promptRepository(p, service, buildContext));
            action(menu, 13, item(Items.COMPASS, "Select repository",
                    "Choose the active workspace"), service,
                    p -> openRepositories(p, service, buildContext));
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
            entries.add(new Entry(item(Items.WRITABLE_BOOK, "Create repository",
                    "Enter a repository name in chat"), p -> promptRepository(p, service, buildContext)));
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
            action(menu, 10, item(Items.EMERALD, "Status: " + repository,
                    statusText(status), "Click to refresh status"), service,
                    p -> sendStatus(p, service, repository));
            action(menu, 11, item(Items.ANVIL, "Commit workspace",
                    "Capture and commit this repository"), service,
                    p -> promptCommit(p, service, buildContext, repository));
            action(menu, 12, item(Items.BOOK, "Commit history",
                    "Checkout a commit"), service,
                    p -> openHistory(p, service, buildContext, repository));
            action(menu, 13, item(Items.REDSTONE, "Checkout ref",
                    "Restore a commit, branch, or tag"), service,
                    p -> promptCheckout(p, service, buildContext, repository));
            action(menu, 14, item(Items.FIREWORK_ROCKET, "Releases",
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
            action(menu, 18, item(Items.CHEST, "Reset repository icon",
                    "Restore the default chest icon in the repository list"), service,
                    p -> {
                        service.clearRepositoryIcon(repository);
                        success(p, "Reset the repository icon for '" + repository
                                + "' to the default chest.");
                        openWorkspace(p, service, buildContext, repository);
                    });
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
        });
    }

    /** Opens a paginated commit history; clicking a commit checks it out. */
    public static void openHistory(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext, String repository
    ) {
        try {
            List<Entry> entries = new ArrayList<>();
            for (CommitInfo commit : service.log(repository)) {
                entries.add(new Entry(item(Items.PAPER, shortId(commit.id()),
                        firstLine(commit.message()),
                        "Author: " + commit.author(),
                        "Click to checkout and restore this commit"), p -> {
                    checkoutRepository(service, repository, commit.id());
                    success(p, "Checked out " + shortId(commit.id()) + " in '" + repository + "'.");
                    openHistory(p, service, buildContext, repository);
                }));
            }
            if (entries.isEmpty()) {
                entries.add(new Entry(item(Items.BARRIER, "No commits",
                        "Commit the workspace before checking out history"), p -> {
                }));
            }
            openPagedList(player, service, "History: " + repository, entries,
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
                entries.add(new Entry(item(Items.FIREWORK_ROCKET, release.name(),
                        release.notes().isBlank() ? "No release notes" : release.notes(),
                        "Commit: " + shortId(release.commitId()),
                        "Click to load this release into the workspace"), p -> {
                    service.loadRelease(repository, release.name());
                    success(p, "Loaded release '" + release.name() + "' into '" + repository + "'.");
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
                    "Choose a commit from history"), service,
                    p -> openCommitExports(p, service, buildContext, repository));
            action(menu, 14, item(Items.FIREWORK_ROCKET, "Export a release",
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
                    p -> prompt(p, service, "Block state for '" + repository + "'", text -> {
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
                    p -> prompt(p, service, "Schematic HTTP port (0-65535)", text -> {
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

    private static void promptRepository(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext
    ) {
        prompt(player, service, "New repository name", text -> {
            String repository = text.trim();
            service.workspaceManager().initializeWorkspace(repository);
            success(player, "Initialized repository '" + repository + "' and its workspace.");
            openWorkspace(player, service, buildContext, repository);
        });
    }

    private static void promptCommit(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext, String repository
    ) {
        prompt(player, service, "Commit message for '" + repository + "'", message -> {
            byte[] snapshot = service.workspaceManager().captureWorkspace(repository);
            CommitInfo result = service.repositories().commitSnapshot(repository, message, snapshot);
            success(player, "Committed " + shortId(result.id()) + " in '" + repository + "'.");
            openWorkspace(player, service, buildContext, repository);
        });
    }

    private static void promptCheckout(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext, String repository
    ) {
        prompt(player, service, "Commit, branch, tag, or revision for '" + repository + "'", ref -> {
            checkoutRepository(service, repository, ref.trim());
            success(player, "Checked out '" + ref.trim() + "' and restored '" + repository + "'.");
            openHistory(player, service, buildContext, repository);
        });
    }

    private static void promptRelease(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext, String repository
    ) {
        prompt(player, service, "Release name for '" + repository + "'", name -> {
            String releaseName = name.trim();
            prompt(player, service, "Release notes ('none' for no notes)", notes -> {
                String releaseNotes = notes.equalsIgnoreCase("none") ? "" : notes;
                ReleaseInfo result = service.createRelease(repository, releaseName, releaseNotes);
                success(player, "Created release '" + result.name() + "' in '" + repository + "'.");
                openReleases(player, service, buildContext, repository);
            });
        });
    }

    private static void promptIcon(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext, String repository
    ) {
        prompt(player, service, "Icon block for '" + repository + "' (e.g. minecraft:stone)", text -> {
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
            return "Working tree clean";
        }
        return "Uncommitted: " + String.join(", ", status.getUncommittedChanges());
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
