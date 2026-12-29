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
        root.then(Commands.literal("gui")
                .executes(context -> openGui(context, buildContext)));
        root.then(Commands.literal("menu")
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

        root.then(statusCommand("active"));
        root.then(statusCommand("status"));
        root.then(historyCommand("log"));
        root.then(historyCommand("history"));

        LiteralArgumentBuilder<CommandSourceStack> commit = Commands.literal("commit")
                .executes(context -> run(context, Git4McCommands::promptForCommit));
        commit.then(Commands.argument("message", StringArgumentType.greedyString())
                .executes(context -> run(context, c -> {
                    Git4McService service = service(c);
                    // Task 29: players act on their own repository (dimension
                    // or selection); console and other non-player sources keep
                    // the server-global active repository.
                    String repository = resolveRepository(c, service);
                    CommitInfo result = commitRepository(
                            service, repository, stringArgument(c, "message"));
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

        return root;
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
                "/git4mc commit [message...] | log | history",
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
        // Task 29: the bare root, gui, and menu subcommands share one entry
        // point, so both command names route identically for players.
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

    private static LiteralArgumentBuilder<CommandSourceStack> historyCommand(String name) {
        return Commands.literal(name).executes(context -> run(context, c -> {
            Git4McService service = service(c);
            String repository = resolveRepository(c, service);
            List<CommitInfo> commits = service.log(repository);
            if (commits.isEmpty()) {
                success(c.getSource(), "Repository '" + repository + "' has no commits.");
                return;
            }
            success(c.getSource(), "Commits in '" + repository + "' (newest first):");
            for (CommitInfo commit : commits) {
                c.getSource().sendSystemMessage(Component.literal(
                        shortId(commit.id()) + "  " + commit.message().lines().findFirst().orElse("")
                                + "  (" + commit.author() + ")").withStyle(ChatFormatting.GRAY));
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

    private static void promptForCommit(CommandContext<CommandSourceStack> context)
            throws CommandSyntaxException {
        ServerPlayer player = context.getSource().getPlayerOrException();
        Git4McService service = service(context);
        // Task 29: the prompt form is player-only, so it always resolves the
        // player's own repository (dimension or selection).
        String repository = resolvePlayerRepository(player, service);
        requestInput(player, service, "Commit message for '" + repository + "'", message -> {
            CommitInfo result = commitRepository(service, repository, message);
            success(player, "Committed " + shortId(result.id()) + " in '" + repository + "'.");
        });
    }

    private static CommitInfo commitRepository(Git4McService service, String repository, String message) {
        byte[] snapshot = service.workspaceManager().captureWorkspace(repository);
        return service.repositories().commitSnapshot(repository, message, snapshot);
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
            return "working tree clean";
        }
        return "uncommitted changes: " + String.join(", ", status.getUncommittedChanges());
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
