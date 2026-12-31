package com.sassobullo.git4mc;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.sassobullo.git4mc.download.SchematicHttpConfig;
import com.sassobullo.git4mc.repo.CommitInfo;
import com.sassobullo.git4mc.repo.RepoInfo;
import com.sassobullo.git4mc.repo.ReleaseInfo;
import com.sassobullo.git4mc.repo.StatusInfo;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.blocks.BlockInput;
import net.minecraft.commands.arguments.blocks.BlockStateArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.eclipse.jgit.lib.PersonIdent;

import java.net.URI;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Server-side Brigadier commands for git4mc.
 *
 * <p>The command registration callback does not contain a {@link MinecraftServer},
 * so services are created lazily from the command source. {@link #close(MinecraftServer)}
 * should be called from Fabric's SERVER_STOPPED event. This keeps all world access
 * on the server thread and gives commands and chest menus the same service instance.</p>
 */
public final class Git4McCommands {
    /** The canonical command root name. */
    static final String COMMAND_NAME = "git4mc";
    /** The complete alias root name (task 21). {@code /g} is deliberately not registered. */
    static final String ALIAS_NAME = "g4m";

    private static final Map<MinecraftServer, Git4McService> SERVICES = new HashMap<>();

    private Git4McCommands() {
    }

    /**
     * Registers the {@code /git4mc} command tree and its complete alias
     * {@code /g4m} (task 21). Both roots are built by the same
     * {@link #commandTree(String, CommandBuildContext)} factory, so every
     * subcommand, suggestion supplier, permission requirement, and the
     * bare-root GUI behavior is shared between the two names. Each root
     * receives a freshly built tree: Brigadier builders track their parent
     * node, so a single builder instance must never be attached twice.
     *
     * @param dispatcher dispatcher supplied by CommandRegistrationCallback
     * @param buildContext context supplied by CommandRegistrationCallback, used for block parsing
     */
    public static void register(
            CommandDispatcher<CommandSourceStack> dispatcher, CommandBuildContext buildContext
    ) {
        Objects.requireNonNull(dispatcher, "dispatcher");
        Objects.requireNonNull(buildContext, "buildContext");

        dispatcher.register(commandTree(COMMAND_NAME, buildContext));
        dispatcher.register(commandTree(ALIAS_NAME, buildContext));
    }

    /**
     * Builds the full git4mc command tree for one root name. All command
     * bodies are the same static methods for every root, so the alias and
     * the canonical name cannot drift apart.
     */
    private static LiteralArgumentBuilder<CommandSourceStack> commandTree(
            String rootName, CommandBuildContext buildContext
    ) {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal(rootName)
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .executes(context -> rootCommand(context, buildContext));

        root.then(Commands.literal("help").executes(Git4McCommands::help));
        root.then(Commands.literal("repositories")
                .executes(context -> run(context, Git4McCommands::listRepositories)));
        root.then(Commands.literal("repos")
                .executes(context -> run(context, Git4McCommands::listRepositories)));
        // Task 39: gui is the single GUI command; the duplicate menu
        // subcommand was removed (bare /git4mc and /g4m still open it).
        root.then(Commands.literal("gui")
                .executes(context -> openGui(context, buildContext)));

        root.then(Commands.literal("init")
                .then(repositoryArgument().executes(context -> run(context, c -> {
                    String repository = stringArgument(c, "repo");
                    service(c).workspaceManager().initializeWorkspace(repository);
                    success(c.getSource(), "Initialized repository '" + repository + "' and its workspace.");
                }))));
        root.then(Commands.literal("create")
                .then(repositoryArgument().executes(context -> run(context, c -> {
                    String repository = stringArgument(c, "repo");
                    service(c).workspaceManager().initializeWorkspace(repository);
                    success(c.getSource(), "Created repository '" + repository + "' and its workspace.");
                }))));

        root.then(Commands.literal("select")
                .then(repositoryArgument().executes(context -> run(context, c -> selectRepository(c)))));
        root.then(Commands.literal("use")
                .then(repositoryArgument().executes(context -> run(context, c -> selectRepository(c)))));

        // Task 38 (GitHub issue #10): the confirmed repository delete.
        // Player sources confirm by typing the repository's exact name in
        // chat (Git4McTextInput); console and other non-player sources —
        // which have no chat prompt — confirm with the explicit confirm
        // form, the only form that deletes for them.  A literal named
        // "confirm" wins the parse over the repository argument, so a
        // repository literally named "confirm" is deleted with
        // "delete confirm confirm".
        LiteralArgumentBuilder<CommandSourceStack> delete = Commands.literal("delete")
                .executes(context -> run(context, c -> promptDeleteRepository(c, null)))
                .then(repositoryArgument()
                        .executes(context -> run(context, c -> promptDeleteRepository(
                                c, stringArgument(c, "repo")))))
                .then(Commands.literal("confirm")
                        .then(Commands.argument("repo", StringArgumentType.word())
                                .suggests(Git4McCommands::suggestRepositories)
                                .executes(context -> run(context, c -> {
                                    String repository = stringArgument(c, "repo");
                                    service(c).deleteRepository(repository);
                                    success(c.getSource(), "Deleted repository '" + repository
                                            + "' and everything git4mc persisted for it.");
                                }))));
        root.then(delete);

        // Task 38 (GitHub issue #10): the user-facing overworld exit — the
        // task 28 no-selection destination for the requesting player only
        // (per-player, like select/teleport).
        root.then(Commands.literal("overworld")
                .executes(context -> run(context, c -> {
                    ServerPlayer player = c.getSource().getPlayerOrException();
                    service(c).teleportToDefaultDestination(player);
                    success(c.getSource(), "Returned to the overworld; repository selection cleared.");
                })));

        root.then(statusCommand("active"));
        root.then(statusCommand("status"));
        // Task 37: log is the single commit-listing command; the duplicate
        // history subcommand was removed (pre-release breaking window).
        root.then(logCommand());

        LiteralArgumentBuilder<CommandSourceStack> commit = Commands.literal("commit")
                .executes(context -> run(context, Git4McCommands::promptForCommit));
        // Task 31: the inline form stays subject-only — the greedy-string
        // message is the commit subject with no description. The optional
        // description exists only in the bare prompt form (promptForCommit).
        commit.then(Commands.argument("message", StringArgumentType.greedyString())
                .executes(context -> run(context, c -> {
                    Git4McService service = service(c);
                    // Task 29: players act on their own repository (dimension
                    // or selection); console and other non-player sources keep
                    // the server-global active repository.
                    String repository = resolveRepository(c, service);
                    // Task 32: a player source records the player as the
                    // commit author/committer; console and other non-player
                    // sources pass null, which records the server identity.
                    CommitInfo result = commitRepository(
                            service, repository, stringArgument(c, "message"),
                            actingIdentity(c.getSource()));
                    success(c.getSource(), "Committed " + shortId(result.id()) + " in '"
                            + repository + "'.");
                })));
        root.then(commit);

        root.then(Commands.literal("checkout")
                .then(Commands.argument("ref", StringArgumentType.greedyString())
                        .suggests(Git4McCommands::suggestReferences)
                        .executes(context -> run(context, c -> {
                            Git4McService service = service(c);
                            String repository = resolveRepository(c, service);
                            String ref = stringArgument(c, "ref");
                            CommitInfo result = service.checkoutRepository(repository, ref);
                            success(c.getSource(), "Checked out " + shortId(result.id())
                                    + " and restored the '" + repository + "' workspace.");
                        }))));

        LiteralArgumentBuilder<CommandSourceStack> release = Commands.literal("release")
                .executes(context -> run(context, Git4McCommands::promptForRelease))
                .then(releaseNameArgument());
        root.then(release);

        root.then(Commands.literal("releases")
                .executes(context -> run(context, c -> listReleases(c, resolveRepository(c, service(c))))));
        LiteralArgumentBuilder<CommandSourceStack> loadRelease = Commands.literal("load-release")
                .then(Commands.argument("name", StringArgumentType.string())
                        .suggests(Git4McCommands::suggestActiveReleases)
                        .executes(context -> run(context, c -> {
                            Git4McService service = service(c);
                            String repository = resolveRepository(c, service);
                            String name = stringArgument(c, "name");
                            service.loadRelease(repository, name);
                            success(c.getSource(), "Loaded release '" + name + "' into '"
                                    + repository + "'.");
                        })))
                .then(repositoryArgument()
                        .then(Commands.argument("name", StringArgumentType.string())
                                .suggests(Git4McCommands::suggestReleases)
                                .executes(context -> run(context, c -> {
                                    String repository = stringArgument(c, "repo");
                                    String name = stringArgument(c, "name");
                                    service(c).loadRelease(repository, name);
                                    success(c.getSource(), "Loaded release '" + name + "' into '"
                                            + repository + "'.");
                                }))));
        root.then(loadRelease);

        RequiredArgumentBuilder<CommandSourceStack, String> exportRepository = repositoryArgument()
                .executes(context -> run(context, c -> {
                    Git4McService service = service(c);
                    exportSchematic(c.getSource(), service, stringArgument(c, "repo"), "");
                }))
                .then(Commands.argument("ref", StringArgumentType.greedyString())
                        .suggests(Git4McCommands::suggestReferences)
                        .executes(context -> run(context, c -> {
                            exportSchematic(c.getSource(), service(c), stringArgument(c, "repo"),
                                    stringArgument(c, "ref"));
                        })));
        LiteralArgumentBuilder<CommandSourceStack> export = Commands.literal("export-schematic")
                .executes(context -> run(context, c -> {
                    Git4McService service = service(c);
                    exportSchematic(c.getSource(), service, resolveRepository(c, service), "");
                }))
                .then(exportRepository);
        root.then(export);

        LiteralArgumentBuilder<CommandSourceStack> exportRelease = Commands.literal("export-release")
                .then(Commands.argument("name", StringArgumentType.string())
                        .suggests(Git4McCommands::suggestActiveReleases)
                        .executes(context -> run(context, c -> {
                            Git4McService service = service(c);
                            String repository = resolveRepository(c, service);
                            String name = stringArgument(c, "name");
                            exportRelease(c.getSource(), service, repository, name);
                        })))
                .then(repositoryArgument()
                        .then(Commands.argument("name", StringArgumentType.string())
                                .suggests(Git4McCommands::suggestReleases)
                                .executes(context -> run(context, c -> {
                                    String repository = stringArgument(c, "repo");
                                    String name = stringArgument(c, "name");
                                    exportRelease(c.getSource(), service(c), repository, name);
                                }))));
        root.then(exportRelease);

        LiteralArgumentBuilder<CommandSourceStack> http = Commands.literal("http")
                .then(Commands.literal("enable")
                        .executes(context -> run(context, c -> enableHttp(c, service(c).httpConfig().port())))
                        .then(Commands.argument("port", IntegerArgumentType.integer(0, 65535))
                                .executes(context -> run(context, c -> enableHttp(c,
                                        IntegerArgumentType.getInteger(c, "port"))))))
                .then(Commands.literal("disable")
                        .executes(context -> run(context, c -> {
                            service(c).disableHttp();
                            success(c.getSource(), "Disabled the schematic HTTP listener.");
                        })))
                .then(Commands.literal("status")
                        .executes(context -> run(context, c -> showHttpStatus(c.getSource(), service(c)))));
        root.then(http);

        root.then(Commands.literal("block")
                .then(Commands.argument("block", BlockStateArgument.block(buildContext))
                        .executes(context -> run(context, c -> {
                            ServerPlayer player = c.getSource().getPlayerOrException();
                            Git4McService service = service(c);
                            // Task 29: block placement is a player-only content
                            // operation on the player's own repository.
                            String repository = resolvePlayerRepository(player, service);
                            BlockInput block = BlockStateArgument.getBlock(c, "block");
                            BlockPos position = service.workspaceManager().placeBlockBeneath(
                                    player, repository, block.getState());
                            success(c.getSource(), "Placed block beneath you at " + format(position) + ".");
                        }))));

        // Task 30 (GitHub issue #1): the per-repository block ignore filter.
        // The greedy spec argument disambiguates at runtime instead of with a
        // Brigadier sibling layout: a single token is a block id for the
        // source's resolved repository, "<repo> <block>" names the repository
        // explicitly.  Brigadier 1.3.x cannot express both forms as siblings —
        // a single-token input ties between the repo argument and the block
        // sibling and the tie breaks by insertion order, so "ignore add
        // stone" would never reach the block-only form.
        LiteralArgumentBuilder<CommandSourceStack> ignore = Commands.literal("ignore")
                .executes(context -> run(context, c -> sendIgnoreHelp(c.getSource())))
                .then(Commands.literal("list")
                        .executes(context -> run(context, c -> listIgnoredBlocks(
                                c, resolveRepository(c, service(c)))))
                        .then(repositoryArgument()
                                .executes(context -> run(context, c -> listIgnoredBlocks(
                                        c, stringArgument(c, "repo"))))))
                .then(Commands.literal("add")
                        .then(Commands.argument("spec", StringArgumentType.greedyString())
                                .suggests(Git4McCommands::suggestRepositories)
                                .executes(context -> run(context, c -> {
                                    Git4McService service = service(c);
                                    addIgnoredBlock(c, buildContext, parseIgnoreSpec(
                                            stringArgument(c, "spec"),
                                            repository -> repositoryExists(service, repository)));
                                }))))
                .then(Commands.literal("remove")
                        .then(Commands.argument("spec", StringArgumentType.greedyString())
                                .suggests(Git4McCommands::suggestRepositories)
                                .executes(context -> run(context, c -> {
                                    Git4McService service = service(c);
                                    removeIgnoredBlock(c, parseIgnoreSpec(
                                            stringArgument(c, "spec"),
                                            repository -> repositoryExists(service, repository)));
                                }))))
                .then(Commands.literal("clear")
                        .executes(context -> run(context, c -> clearIgnoredBlocks(
                                c, resolveRepository(c, service(c)))))
                        .then(repositoryArgument()
                                .executes(context -> run(context, c -> clearIgnoredBlocks(
                                        c, stringArgument(c, "repo"))))));
        root.then(ignore);

        return root;
    }

    /**
     * Task 30 (GitHub issue #1): the parsed greedy {@code ignore add/remove}
     * spec.  A {@code null} repository is the block-only form: the block id
     * applies to the source's resolved repository (task 29 routing).
     */
    record IgnoreSpec(String repository, String blockId) {
    }

    /**
     * Task 30 (GitHub issue #1): parses the {@code ignore add/remove} spec.
     * One whitespace-separated token is a block id (block-only form); two or
     * more tokens must start with an existing repository name and carry
     * exactly one block id, because a block registry id never contains
     * whitespace.  The repository-existence check keeps the runtime
     * disambiguation predictable: "<repo> <block>" is only ever read as the
     * explicit form when the repository exists.
     */
    static IgnoreSpec parseIgnoreSpec(String spec, java.util.function.Predicate<String> repositoryExists) {
        String trimmed = spec == null ? "" : spec.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException(
                    "Specify a block id to ignore, e.g. /git4mc ignore add minecraft:stone");
        }
        String[] tokens = trimmed.split("\\s+");
        if (tokens.length == 1) {
            return new IgnoreSpec(null, tokens[0]);
        }
        String repository = tokens[0];
        if (!repositoryExists.test(repository)) {
            throw new IllegalArgumentException("Repository '" + repository
                    + "' does not exist; pass a single block id to ignore it in your"
                    + " repository, or create and select it first");
        }
        if (tokens.length > 2) {
            throw new IllegalArgumentException(
                    "A block id is a single token: /git4mc ignore add <repo> <block>");
        }
        return new IgnoreSpec(repository, tokens[1]);
    }

    private static boolean repositoryExists(Git4McService service, String repository) {
        for (RepoInfo info : service.listRepositories()) {
            if (info.name().equals(repository)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Task 30: the repository an ignore add/remove spec acts on — the named
     * repository of the {@code <repo> <block>} form, otherwise the source's
     * resolved repository for the block-only form.
     */
    private static String resolveIgnoreRepository(
            CommandContext<CommandSourceStack> context, Git4McService service, IgnoreSpec spec
    ) {
        return spec.repository() != null ? spec.repository() : resolveRepository(context, service);
    }

    private static void addIgnoredBlock(
            CommandContext<CommandSourceStack> context, CommandBuildContext buildContext, IgnoreSpec spec
    ) {
        Git4McService service = service(context);
        String repository = resolveIgnoreRepository(context, service, spec);
        // The add boundary validates against the block registry and persists
        // only the normalized registry ID, like the display-icon flows.
        String blockId = Git4McGui.normalizeBlockId(buildContext, spec.blockId());
        if (service.ignoredBlocks(repository).contains(blockId)) {
            success(context.getSource(), "Repository '" + repository
                    + "' already ignores " + blockId + ".");
            return;
        }
        service.addIgnoredBlock(repository, blockId);
        success(context.getSource(), "Ignoring " + blockId + " in '" + repository
                + "': new captures omit it; existing snapshots keep it.");
    }

    private static void removeIgnoredBlock(CommandContext<CommandSourceStack> context, IgnoreSpec spec) {
        Git4McService service = service(context);
        String repository = resolveIgnoreRepository(context, service, spec);
        // The remove boundary deliberately skips the registry check: an entry
        // whose block no longer resolves must still be removable so a stale
        // ignore can be cleaned up without clearing the whole list.  The
        // store still validates the identifier's basic shape.
        String blockId = spec.blockId();
        if (!service.ignoredBlocks(repository).contains(blockId)) {
            success(context.getSource(), "Repository '" + repository
                    + "' does not ignore " + blockId + "; nothing to remove.");
            return;
        }
        service.removeIgnoredBlock(repository, blockId);
        success(context.getSource(), "Stopped ignoring " + blockId + " in '" + repository
                + "'; new captures include it again.");
    }

    private static void listIgnoredBlocks(CommandContext<CommandSourceStack> context, String repository) {
        List<String> ignored = service(context).ignoredBlocks(repository);
        if (ignored.isEmpty()) {
            success(context.getSource(), "Repository '" + repository + "' ignores no blocks.");
            return;
        }
        success(context.getSource(), "Blocks ignored by captures in '" + repository + "':");
        for (String blockId : ignored) {
            context.getSource().sendSystemMessage(
                    Component.literal(blockId).withStyle(ChatFormatting.GRAY));
        }
    }

    private static void clearIgnoredBlocks(CommandContext<CommandSourceStack> context, String repository) {
        service(context).clearIgnoredBlocks(repository);
        success(context.getSource(), "Cleared the block ignore list of '" + repository
                + "'; new captures include every block again.");
    }

    private static void sendIgnoreHelp(CommandSourceStack source) {
        success(source, "Block ignore filter (per repository):");
        String[] lines = {
                "/git4mc ignore list [repo]",
                "/git4mc ignore add <block> | add <repo> <block>",
                "/git4mc ignore remove <block> | remove <repo> <block>",
                "/git4mc ignore clear [repo]"
        };
        for (String line : lines) {
            source.sendSystemMessage(Component.literal(line).withStyle(ChatFormatting.GRAY));
        }
        source.sendSystemMessage(Component.literal(
                "Ignored blocks stay in the live world; new captures (commits, releases,"
                + " exports) omit them. A single block id acts on your repository;"
                + " '<repo> <block>' names it.").withStyle(ChatFormatting.DARK_GRAY));
    }

    /** Returns the service associated with a server, creating it on first use. */
    public static Git4McService service(MinecraftServer server) {
        Objects.requireNonNull(server, "server");
        synchronized (SERVICES) {
            return SERVICES.computeIfAbsent(server, Git4McService::new);
        }
    }

    /** Returns the service associated with a player's current server. */
    public static Git4McService service(ServerPlayer player) {
        Objects.requireNonNull(player, "player");
        MinecraftServer server = player.level().getServer();
        if (server == null) {
            throw new IllegalStateException("The player is not attached to a server");
        }
        return service(server);
    }

    private static Git4McService service(CommandContext<CommandSourceStack> context) {
        return service(context.getSource().getServer());
    }

    /** Closes and forgets the service for a stopped server. */
    public static void close(MinecraftServer server) {
        if (server == null) {
            return;
        }
        Git4McService service;
        synchronized (SERVICES) {
            service = SERVICES.remove(server);
        }
        if (service != null) {
            service.close();
        }
    }

    /** The permission required by both commands and every sensitive chest action. */
    public static boolean canUse(ServerPlayer player) {
        return player != null && Commands.LEVEL_GAMEMASTERS.check(player.permissions());
    }

    /** Sends the command help to any command source. */
    public static void sendHelp(CommandSourceStack source) {
        source.sendSystemMessage(Component.literal(
                "git4mc commands (operator level 2+); /g4m is a complete alias:")
                .withStyle(ChatFormatting.GOLD));
        String[] lines = {
                "/git4mc help | gui",
                "/git4mc init <repo> | create <repo>",
                "/git4mc select <repo> | use <repo> | repositories | repos | active | status",
                "/git4mc overworld",
                "/git4mc delete [repo] | delete confirm <repo>",
                "/git4mc commit [message...] | log",
                "/git4mc checkout <ref>",
                "/git4mc release <name> [notes...] | releases",
                "/git4mc load-release <name> | load-release <repo> <name>",
                "/git4mc export-schematic [repo] [ref...]",
                "/git4mc export-release <name> | export-release <repo> <name>",
                "/git4mc http enable [port] | disable | status",
                "/git4mc block <block>"
        };
        for (String line : lines) {
            source.sendSystemMessage(Component.literal(line).withStyle(ChatFormatting.GRAY));
        }
        // Task 29: document the player/console resolution split so the
        // per-player routing and the console default are discoverable.
        source.sendSystemMessage(Component.literal(
                "Players: commands act on the repository you are in or selected;"
                + " select/use teleports only you.").withStyle(ChatFormatting.DARK_GRAY));
        source.sendSystemMessage(Component.literal(
                "Console: pass <repo> or rely on the server default set by select;"
                + " console never uses a player's selection.")
                .withStyle(ChatFormatting.DARK_GRAY));
        // Task 31: document the commit prompt split so the subject/description
        // flow and the subject-only inline form are discoverable.
        source.sendSystemMessage(Component.literal(
                "Commit: bare commit prompts for a subject and an optional description"
                + " ('none' for no description); an inline commit message is subject only.")
                .withStyle(ChatFormatting.DARK_GRAY));
    }

    private static int help(CommandContext<CommandSourceStack> context) {
        sendHelp(context.getSource());
        return 1;
    }

    /**
     * Bare {@code /git4mc} or {@code /g4m}: a player source opens the GUI
     * entry point — inside an assigned pool repository dimension that is the
     * repository's workspace menu, otherwise the main menu (task 29); every
     * other source (console, command blocks) receives the command help
     * instead of a player-only error.
     */
    private static int rootCommand(
            CommandContext<CommandSourceStack> context, CommandBuildContext buildContext
    ) throws CommandSyntaxException {
        if (context.getSource().isPlayer()) {
            return openGui(context, buildContext);
        }
        sendHelp(context.getSource());
        return 1;
    }

    private static int openGui(
            CommandContext<CommandSourceStack> context, CommandBuildContext buildContext
    ) throws CommandSyntaxException {
        ServerPlayer player = context.getSource().getPlayerOrException();
        // Task 29: the bare root and the gui subcommand share one entry
        // point, so both route identically for players. Task 39 removed the
        // duplicate menu subcommand; gui is the single GUI command.
        Git4McGui.openRootMenu(player, service(context), buildContext);
        return 1;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> statusCommand(String name) {
        return Commands.literal(name).executes(context -> run(context, c -> {
            Git4McService service = service(c);
            // Task 29: players see their own repository; other sources keep
            // the server-global active repository.
            String repository = resolveRepository(c, service);
            StatusInfo status = service.status(repository);
            success(c.getSource(), "Active repository: " + repository + " | " + statusText(status));
        }));
    }

    /**
     * Task 37: the canonical {@code log} command (renamed from the former
     * {@code historyCommand} helper, which served both {@code log} and the
     * removed duplicate {@code history}). Lists commits newest first via
     * {@link Git4McService#log(String)}. Task 34 marks the current HEAD
     * commit with a {@code HEAD ->} prefix.
     */
    private static LiteralArgumentBuilder<CommandSourceStack> logCommand() {
        return Commands.literal("log").executes(context -> run(context, c -> {
            Git4McService service = service(c);
            String repository = resolveRepository(c, service);
            List<CommitInfo> commits = service.log(repository);
            if (commits.isEmpty()) {
                success(c.getSource(), "Repository '" + repository + "' has no commits.");
                return;
            }
            // Task 34: mark the current HEAD commit. The log lists commits
            // reachable from HEAD newest-first, so HEAD is normally the
            // first entry, but the id is compared explicitly so the marker
            // never depends on the listing order. A commit-less repository
            // has no HEAD and simply gets no marker (it cannot reach here
            // with an empty log anyway).
            String headId = service.headCommit(repository).map(CommitInfo::id).orElse(null);
            success(c.getSource(), "Commits in '" + repository + "' (newest first):");
            for (CommitInfo commit : commits) {
                boolean head = commit.id().equals(headId);
                c.getSource().sendSystemMessage(Component.literal(
                        (head ? "HEAD -> " : "") + shortId(commit.id()) + "  "
                                + commit.message().lines().findFirst().orElse("")
                                + "  (" + commit.author() + ")")
                        .withStyle(head ? ChatFormatting.GREEN : ChatFormatting.GRAY));
            }
        }));
    }

    /**
     * Task 29: {@code select}/{@code use} routing.  A player source is
     * per-player: the repository is selected for the requesting player only
     * and only that player teleports (task 28 API); the server-global active
     * repository is left untouched.  Every other source — the console above
     * all — never consumes a player's selection and keeps the server-global
     * behavior: the explicit repository becomes the new server default.
     */
    private static void selectRepository(CommandContext<CommandSourceStack> context) {
        String repository = stringArgument(context, "repo");
        Git4McService service = service(context);
        ServerPlayer player = playerOf(context.getSource());
        if (player != null) {
            service.selectAndTeleport(player, repository);
            success(context.getSource(), "Selected repository '" + repository
                    + "' and teleported to its workspace.");
        } else {
            service.workspaceManager().selectWorkspace(repository);
            success(context.getSource(), "Selected repository '" + repository + "'.");
        }
    }

    /**
     * Task 38 (GitHub issue #10): the player delete flow.  Resolves the
     * repository — an explicit argument, otherwise the task 29 player
     * resolution (current pool repository dimension, then the runtime
     * selection) — verifies it exists, and asks the player to type its exact
     * name in chat to confirm.  A wrong name deletes nothing and says so; a
     * blank answer is re-prompted and {@code -} / {@code cancel} aborts, both
     * through {@link Git4McTextInput}.  Non-player sources have no chat
     * prompt: they are pointed at the explicit confirm form instead.
     */
    private static void promptDeleteRepository(
            CommandContext<CommandSourceStack> context, String explicitRepository
    ) {
        ServerPlayer player = playerOf(context.getSource());
        if (player == null) {
            failure(context.getSource(), "Specify a repository to delete: /git4mc delete <repo>;"
                    + " non-player sources confirm with /git4mc delete confirm <repo>");
            return;
        }
        Git4McService service = service(context);
        String repository = explicitRepository != null
                ? explicitRepository
                : resolvePlayerRepository(player, service);
        // Fail before the prompt when the repository does not exist, so the
        // confirmation is never requested for a name that cannot be deleted.
        service.repositories().openRepository(repository);
        requestInput(player, service, "Type '" + repository + "' to permanently delete repository '"
                + repository + "' (Git history, workspace, and metadata); this cannot be undone",
                answer -> {
                    if (!answer.trim().equals(repository)) {
                        failure(player, "The typed name did not match '" + repository
                                + "'; nothing was deleted.");
                        return;
                    }
                    service.deleteRepository(repository);
                    success(player, "Deleted repository '" + repository
                            + "' and everything git4mc persisted for it.");
                });
    }

    private static void createRelease(CommandContext<CommandSourceStack> context, String notes) {
        Git4McService service = service(context);
        String repository = resolveRepository(context, service);
        String name = stringArgument(context, "name");
        ReleaseInfo result = service.createRelease(repository, name, notes);
        success(context.getSource(), "Created release '" + result.name() + "' at "
                + shortId(result.commitId()) + " in '" + repository + "'.");
    }

    private static void promptForRelease(CommandContext<CommandSourceStack> context)
            throws CommandSyntaxException {
        ServerPlayer player = context.getSource().getPlayerOrException();
        Git4McService service = service(context);
        String repository = resolvePlayerRepository(player, service);
        requestInput(player, service, "Release name for '" + repository + "'", name -> {
            String releaseName = name.trim();
            requestInput(player, service, "Release notes ('none' for no notes)", notes -> {
                String releaseNotes = notes.equalsIgnoreCase("none") ? "" : notes;
                ReleaseInfo result = service.createRelease(repository, releaseName, releaseNotes);
                success(player, "Created release '" + result.name() + "' at "
                        + shortId(result.commitId()) + " in '" + repository + "'.");
            });
        });
    }

    private static void listRepositories(CommandContext<CommandSourceStack> context) {
        List<RepoInfo> repositories = service(context).listRepositories();
        if (repositories.isEmpty()) {
            success(context.getSource(), "No git4mc repositories exist yet. Use /git4mc init <repo>.");
            return;
        }
        success(context.getSource(), "Repositories:");
        // Task 29: the marker follows the same resolution as the commands —
        // the player's own repository for player sources (no marker when the
        // player has none), the server-global active repository otherwise.
        String marked = markedRepository(context);
        for (RepoInfo repository : repositories) {
            context.getSource().sendSystemMessage(Component.literal(
                    (repository.name().equals(marked) ? "* " : "  ") + repository.name())
                    .withStyle(repository.name().equals(marked) ? ChatFormatting.GREEN : ChatFormatting.GRAY));
        }
    }

    /**
     * The repository-list marker for a source: the resolved repository, or
     * {@code null} when the source has no resolvable repository (a player
     * without a selection simply gets no marker; the list itself never
     * fails because of a missing resolution).
     */
    private static String markedRepository(CommandContext<CommandSourceStack> context) {
        try {
            return resolveRepository(context, service(context));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static void listReleases(CommandContext<CommandSourceStack> context, String repository) {
        List<ReleaseInfo> releases = service(context).listReleases(repository);
        if (releases.isEmpty()) {
            success(context.getSource(), "Repository '" + repository + "' has no releases.");
            return;
        }
        success(context.getSource(), "Releases in '" + repository + "':");
        for (ReleaseInfo release : releases) {
            context.getSource().sendSystemMessage(Component.literal(
                    release.name() + "  " + shortId(release.commitId())
                            + (release.notes().isBlank() ? "" : "  — " + release.notes()))
                    .withStyle(ChatFormatting.GRAY));
        }
    }

    private static int enableHttp(CommandContext<CommandSourceStack> context, int port)
            throws CommandSyntaxException {
        return run(context, c -> {
            service(c).enableHttp(port);
            success(c.getSource(), "Enabled the schematic HTTP listener on port " + port + ".");
        });
    }

    private static void showHttpStatus(CommandSourceStack source, Git4McService service) {
        SchematicHttpConfig config = service.httpConfig();
        success(source, "Schematic HTTP: configured=" + (config.enabled() ? "enabled" : "disabled")
                + ", running=" + service.httpRunning() + ", host=" + config.host()
                + ", port=" + config.port());
    }

    private static void exportSchematic(
            CommandSourceStack source, Git4McService service, String repository, String ref
    ) {
        Path output = service.exportSchematic(repository, ref);
        String revision = ref == null || ref.isBlank() ? "workspace" : ref;
        String message = "Exported '" + repository + "' " + revision + " to " + output.getFileName();
        Optional<URI> uri = service.downloadUri(output);
        if (uri.isPresent()) {
            message += " | Download: " + uri.get();
        } else {
            message += " | Enable /git4mc http enable to download it.";
        }
        success(source, message);
    }

    private static void exportRelease(
            CommandSourceStack source, Git4McService service, String repository, String name
    ) {
        Path output = service.exportReleaseSchematic(repository, name);
        String message = "Exported release '" + name + "' from '" + repository + "' to "
                + output.getFileName();
        Optional<URI> uri = service.downloadUri(output);
        if (uri.isPresent()) {
            message += " | Download: " + uri.get();
        } else {
            message += " | Enable /git4mc http enable to download it.";
        }
        success(source, message);
    }

    /**
     * Task 31: the bare {@code commit} prompt mirrors the release flow
     * (name &rarr; notes): ask for the subject first, then an optional
     * description. {@code none} (case-insensitive) means no description.
     * {@code -} / {@code cancel} at the description prompt aborts the whole
     * commit — the subject is discarded and nothing is committed, exactly
     * like the release-notes prompt — because {@link Git4McTextInput} has no
     * way to return to a previous prompt.
     */
    private static void promptForCommit(CommandContext<CommandSourceStack> context)
            throws CommandSyntaxException {
        ServerPlayer player = context.getSource().getPlayerOrException();
        Git4McService service = service(context);
        // Task 29: the prompt form is player-only, so it always resolves the
        // player's own repository (dimension or selection).
        String repository = resolvePlayerRepository(player, service);
        requestInput(player, service, "Commit message for '" + repository + "'", subject -> {
            requestInput(player, service, "Commit description ('none' for no description)",
                    description -> {
                        CommitInfo result = commitRepository(service, repository,
                                composeCommitMessage(subject, description),
                                playerIdentity(player));
                        success(player, "Committed " + shortId(result.id()) + " in '"
                                + repository + "'.");
                    });
        });
    }

    /**
     * Task 31: composes the full commit message from the subject line and the
     * optional description supplied by the prompt flows. The description
     * follows the release-notes sentinel convention: {@code none}
     * (case-insensitive) means no description. With a description the stored
     * message is {@code subject + "\n\n" + description}, so the subject stays
     * the first line shown by {@code log}. The cancellation tokens
     * ({@code -} / {@code cancel}) never reach this method:
     * {@link Git4McTextInput} consumes them and aborts the whole commit
     * before it runs. The inline {@code commit <message>} form bypasses the
     * helper and remains subject-only.
     */
    static String composeCommitMessage(String subject, String description) {
        if (description == null || description.equalsIgnoreCase("none")) {
            return subject;
        }
        return subject + "\n\n" + description;
    }

    /**
     * Task 32: the commit author identity for an acting player — the player
     * name as displayed, with a stable {@code <uuid>@git4mc.local} email.
     * The UUID (not the name) is the email basis so a rename never splits a
     * player's history into two identities; the name is what {@code log} and
     * the GUI history print. Shared by the command and GUI commit flows.
     */
    static PersonIdent playerIdentity(ServerPlayer player) {
        return new PersonIdent(player.getName().getString(),
                player.getUUID() + "@git4mc.local");
    }

    /**
     * Task 32: the acting identity for a command source — the player
     * identity when the source is a player, otherwise {@code null}, which
     * {@code SnapshotStore} records as the server identity (git config with
     * the {@code git4mc} fallback). Console commits therefore keep the
     * documented server identity.
     */
    private static PersonIdent actingIdentity(CommandSourceStack source) {
        ServerPlayer player = playerOf(source);
        return player == null ? null : playerIdentity(player);
    }

    private static CommitInfo commitRepository(
            Git4McService service, String repository, String message, PersonIdent author
    ) {
        // Task 31: message is either the inline subject-only argument or the
        // composed subject + description from the prompt flow.
        // Task 32: author is the acting player's identity or null for the
        // server identity (console/non-player commits).
        byte[] snapshot = service.workspaceManager().captureWorkspace(repository);
        return service.repositories().commitSnapshot(repository, message, snapshot, author);
    }

    private static void requestInput(
            ServerPlayer player, Git4McService service, String prompt, Consumer<String> callback
    ) {
        if (!canUse(player)) {
            failure(player, "You do not have permission to use git4mc.");
            return;
        }
        Git4McTextInput.request(player, prompt, text -> {
            if (!canUse(player)) {
                failure(player, "You do not have permission to use git4mc.");
                return;
            }
            try {
                callback.accept(text);
            } catch (RuntimeException e) {
                failure(player, e);
            }
        });
    }

    private static RequiredArgumentBuilder<CommandSourceStack, String> releaseNameArgument() {
        return Commands.argument("name", StringArgumentType.string())
                .executes(context -> run(context, c -> createRelease(c, "")))
                .then(Commands.argument("notes", StringArgumentType.greedyString())
                        .executes(context -> run(context,
                                c -> createRelease(c, stringArgument(c, "notes")))));
    }

    private static RequiredArgumentBuilder<CommandSourceStack, String> repositoryArgument() {
        return Commands.argument("repo", StringArgumentType.word())
                .suggests(Git4McCommands::suggestRepositories);
    }

    private static CompletableFuture<Suggestions> suggestRepositories(
            CommandContext<CommandSourceStack> context, SuggestionsBuilder builder
    ) {
        for (RepoInfo repository : service(context).listRepositories()) {
            builder.suggest(repository.name());
        }
        return builder.buildFuture();
    }

    private static CompletableFuture<Suggestions> suggestReleases(
            CommandContext<CommandSourceStack> context, SuggestionsBuilder builder
    ) {
        String repository = stringArgumentOrActive(context, "repo");
        if (repository == null) {
            return builder.buildFuture();
        }
        for (ReleaseInfo release : service(context).listReleases(repository)) {
            builder.suggest(release.name());
        }
        return builder.buildFuture();
    }

    private static CompletableFuture<Suggestions> suggestActiveReleases(
            CommandContext<CommandSourceStack> context, SuggestionsBuilder builder
    ) {
        Git4McService service = service(context);
        // Task 29: completion follows the same per-player resolution as the
        // command itself; a source without a resolvable repository simply
        // gets no suggestions instead of a failing completion.
        String repository;
        try {
            repository = resolveRepository(context, service);
        } catch (RuntimeException e) {
            return builder.buildFuture();
        }
        for (ReleaseInfo release : service.listReleases(repository)) {
            builder.suggest(release.name());
        }
        return builder.buildFuture();
    }

    private static CompletableFuture<Suggestions> suggestReferences(
            CommandContext<CommandSourceStack> context, SuggestionsBuilder builder
    ) {
        String repository = stringArgumentOrActive(context, "repo");
        if (repository == null) {
            return builder.buildFuture();
        }
        Git4McService service = service(context);
        Set<String> suggestions = new LinkedHashSet<>();
        for (CommitInfo commit : service.log(repository)) {
            suggestions.add(commit.id());
        }
        for (ReleaseInfo release : service.listReleases(repository)) {
            suggestions.add(release.name());
        }
        suggestions.forEach(builder::suggest);
        return builder.buildFuture();
    }

    /**
     * The explicit {@code name} argument when present, otherwise the task
     * 29 resolution for this source (the player's own repository or the
     * server-global active repository), or {@code null} when neither
     * resolves — completion then simply offers nothing.
     */
    private static String stringArgumentOrActive(
            CommandContext<CommandSourceStack> context, String name
    ) {
        try {
            return context.getArgument(name, String.class);
        } catch (IllegalArgumentException ignored) {
            try {
                return resolveRepository(context, service(context));
            } catch (RuntimeException e) {
                return null;
            }
        }
    }

    private static String stringArgument(CommandContext<CommandSourceStack> context, String name) {
        return StringArgumentType.getString(context, name);
    }

    /**
     * Task 29: the repository a repository-scoped command acts on for this
     * source.
     *
     * <p>A player source resolves in the required order: an explicit
     * repository argument (supplied by the command itself; commands with one
     * never reach this helper) &rarr; the player's current pool repository
     * dimension &rarr; the player's runtime selection
     * ({@link PlayerSelectionSync#selection()}) &rarr; an explicit
     * &ldquo;no repository selected&rdquo; error.  A non-player source — the
     * console, command blocks, and the server — never consumes any player's
     * selection: it keeps the explicit-argument or server-global active
     * repository behavior documented for console compatibility.</p>
     */
    static String resolveRepository(CommandContext<CommandSourceStack> context, Git4McService service) {
        ServerPlayer player = playerOf(context.getSource());
        if (player != null) {
            return resolvePlayerRepository(player, service);
        }
        return activeRepository(service);
    }

    /**
     * Task 29: the player repository resolution without an explicit argument:
     * the current pool repository dimension first (the up-to-the-moment
     * location, reusing task 27's exact-match rule so routing and the
     * selection sync never disagree), then the runtime per-player selection,
     * then the explicit &ldquo;no repository selected&rdquo; error.
     */
    static String resolvePlayerRepository(ServerPlayer player, Git4McService service) {
        Optional<String> inDimension = repositoryInPoolDimension(player, service);
        if (inDimension.isPresent()) {
            return inDimension.get();
        }
        return PlayerSelectionSync.selection().repositoryFor(player.getUUID())
                .orElseThrow(() -> new IllegalStateException(
                        "No repository selected: stand inside a repository workspace"
                        + " or select one with /git4mc select <repo>"));
    }

    /**
     * Task 29: the repository assigned to the player's current dimension, or
     * empty when the player is not inside an assigned pool dimension (the
     * overworld, the legacy shared workspace, an unassigned pool dimension,
     * or an unknown dimension match nothing).
     */
    static Optional<String> repositoryInPoolDimension(ServerPlayer player, Git4McService service) {
        ServerLevel level = player.level();
        if (level == null) {
            return Optional.empty();
        }
        return PlayerSelectionSync.resolveRepository(
                level.dimension().identifier(), service.dimensionMetadata().entries());
    }

    /** The player entity behind a player source, or {@code null} for every other source. */
    private static ServerPlayer playerOf(CommandSourceStack source) {
        if (source == null || !source.isPlayer()) {
            return null;
        }
        return source.getEntity() instanceof ServerPlayer player ? player : null;
    }

    private static String activeRepository(Git4McService service) {
        return service.workspaceManager().requireActiveRepository();
    }

    private static String statusText(StatusInfo status) {
        if (status.isClean()) {
            // Task 36 (issue #8): use the wording the user asked for when the
            // workspace matches the last commit.
            return "nothing to commit";
        }
        // Task 36: list the changed paths and point at the commit command.
        return "uncommitted changes: " + String.join(", ", status.getUncommittedChanges())
                + " — use /git4mc commit to save them";
    }

    private static String shortId(String id) {
        return id.length() <= 12 ? id : id.substring(0, 12);
    }

    private static String format(BlockPos position) {
        return position.getX() + ", " + position.getY() + ", " + position.getZ();
    }

    private static int run(
            CommandContext<CommandSourceStack> context, CommandBody body
    ) throws CommandSyntaxException {
        try {
            body.run(context);
            return 1;
        } catch (CommandSyntaxException e) {
            throw e;
        } catch (RuntimeException e) {
            failure(context.getSource(), e);
            return 0;
        }
    }

    private static void success(CommandSourceStack source, String message) {
        source.sendSystemMessage(Component.literal(message).withStyle(ChatFormatting.GREEN));
    }

    private static void success(ServerPlayer player, String message) {
        player.sendSystemMessage(Component.literal(message).withStyle(ChatFormatting.GREEN));
    }

    private static void failure(CommandSourceStack source, RuntimeException error) {
        failure(source, error.getMessage() == null ? error.toString() : error.getMessage());
    }

    private static void failure(CommandSourceStack source, String message) {
        source.sendFailure(Component.literal("git4mc: " + message).withStyle(ChatFormatting.RED));
    }

    private static void failure(ServerPlayer player, RuntimeException error) {
        failure(player, error.getMessage() == null ? error.toString() : error.getMessage());
    }

    private static void failure(ServerPlayer player, String message) {
        player.sendSystemMessage(Component.literal("git4mc: " + message).withStyle(ChatFormatting.RED));
    }

    @FunctionalInterface
    private interface CommandBody {
        void run(CommandContext<CommandSourceStack> context) throws CommandSyntaxException;
    }
}
