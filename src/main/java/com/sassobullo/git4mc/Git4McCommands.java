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
import com.sassobullo.git4mc.repo.RepoManager;
import com.sassobullo.git4mc.repo.ReleaseInfo;
import com.sassobullo.git4mc.repo.StatusInfo;
import com.sassobullo.git4mc.workspace.DimensionMetadata;
import com.sassobullo.git4mc.workspace.EntityPreset;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.blocks.BlockInput;
import net.minecraft.commands.arguments.blocks.BlockStateArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.BuiltInRegistries;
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
    /**
     * Task 35 design change (2027-01-01): the reserved material token in the
     * command and anvil flows which selects the no-platform configuration —
     * {@link DimensionMetadata#NO_PLATFORM_MATERIAL} is persisted and no
     * foundation layer is laid.  No real block is named 'none', so the
     * literal can never shadow one.
     */
    static final String NO_PLATFORM_TOKEN = "none";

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
        // Task 52: canonical names only — the duplicate repos/use/create/
        // status literals were removed; repositories/init/select/active are
        // the single commands for those operations.
        root.then(Commands.literal("repositories")
                .executes(context -> run(context, Git4McCommands::listRepositories)));
        // Task 39: gui is the single GUI command; the duplicate menu
        // subcommand was removed (bare /git4mc and /g4m still open it).
        root.then(Commands.literal("gui")
                .executes(context -> openGui(context, buildContext)));

        // Task 35 design change (2027-01-01): repository creation asks for
        // the foundation configuration.  A player's init opens the creation
        // prompts — foundation material ('none' for no platform) and base
        // dimensions (an empty answer keeps the default) — before the
        // repository and its workspace are created, so the first foundation
        // lay uses the configured material (or lays nothing).  Console and
        // other non-player sources have no anvil: the explicit form keeps
        // the default behavior and the bare form points at it.
        LiteralArgumentBuilder<CommandSourceStack> init = Commands.literal("init")
                .executes(context -> run(context, c -> initRepository(c, null, buildContext)))
                .then(repositoryArgument()
                        .executes(context -> run(context, c ->
                                initRepository(c, stringArgument(c, "repo"), buildContext))));
        root.then(init);

        root.then(Commands.literal("select")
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

        // Task 52: active is the canonical status command; the duplicate
        // status literal was removed (http status is a different operation
        // and stays).
        root.then(statusCommand("active"));
        // Task 37: log is the single commit-listing command; the duplicate
        // history subcommand was removed (pre-release breaking window).
        root.then(logCommand());

        LiteralArgumentBuilder<CommandSourceStack> commit = Commands.literal("commit")
                .executes(context -> run(context, Git4McCommands::promptForCommit));
        // Task 45: the inline form accepts "subject | description" — the
        // first unescaped '|' splits the two fields and '\|' is a literal
        // pipe.  A message without an unescaped pipe stays subject-only.
        commit.then(Commands.argument("message", StringArgumentType.greedyString())
                .executes(context -> run(context, c -> {
                    Git4McService service = service(c);
                    // Task 29: players act on their own repository (dimension
                    // or selection); console and other non-player sources keep
                    // the server-global active repository.
                    String repository = resolveRepository(c, service);
                    // Task 45: split the inline value into subject and
                    // optional description before anything is committed, so
                    // malformed input cannot create a commit.
                    InlineCommitMessage inline = parseInlineCommitMessage(stringArgument(c, "message"));
                    // Task 32: a player source records the player as the
                    // commit author/committer; console and other non-player
                    // sources pass null, which records the server identity.
                    CommitInfo result = commitRepository(
                            service, repository,
                            composeCommitMessage(inline.subject(), inline.description()),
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

        // Task 35 (GitHub issue #7): the per-repository base configuration —
        // the foundation material, the platform Y level (the bounds origin
        // Y), and the base size (the bounds size).  Mirrors the GUI Base
        // configuration menu: the bare setter forms open the same anvil
        // prompts the GUI uses, and every explicit form parses at the command
        // boundary.  The metadata store owns every ceiling — the UX reports
        // its errors through run/failure instead of duplicating them.  A
        // material change never rewrites an existing foundation (a reset is
        // required); a bounds change never moves, resizes, or erases an
        // existing foundation or build (it takes effect on the next
        // workspace operation).  Task 35 design change (2027-01-01): the
        // reserved 'none' material token selects no platform — the
        // workspace gets no foundation layer at all.
        LiteralArgumentBuilder<CommandSourceStack> foundation = Commands.literal("foundation")
                .executes(context -> run(context, c -> showFoundation(
                        c, resolveRepository(c, service(c)))));
        foundation.then(Commands.literal("show")
                .executes(context -> run(context, c -> showFoundation(
                        c, resolveRepository(c, service(c)))))
                .then(repositoryArgument()
                        .executes(context -> run(context, c -> showFoundation(
                                c, stringArgument(c, "repo"))))));
        // The material argument is a BlockStateArgument (like the block
        // command) because the unquoted string argument type rejects ':'.
        // It consumes exactly one token, so "<block> [repo]" never ties.
        foundation.then(Commands.literal("material")
                .executes(context -> run(context, c -> promptFoundationMaterial(c, buildContext)))
                // Task 35 design change (2027-01-01): the reserved 'none'
                // literal selects the no-platform sentinel — the workspace
                // gets no foundation layer.  A literal always wins the parse
                // over the block argument, and no real block is named
                // 'none', so nothing is shadowed.
                .then(Commands.literal(NO_PLATFORM_TOKEN)
                        .executes(context -> run(context, c -> setNoPlatformFoundation(
                                c, resolveRepository(c, service(c)))))
                        .then(repositoryArgument()
                                .executes(context -> run(context, c -> setNoPlatformFoundation(
                                        c, stringArgument(c, "repo"))))))
                .then(Commands.argument("block", BlockStateArgument.block(buildContext))
                        .executes(context -> run(context, c -> setFoundationMaterial(
                                c, buildContext, BlockStateArgument.getBlock(c, "block"),
                                resolveRepository(c, service(c)))))
                        .then(repositoryArgument()
                                .executes(context -> run(context, c -> setFoundationMaterial(
                                        c, buildContext, BlockStateArgument.getBlock(c, "block"),
                                        stringArgument(c, "repo")))))));
        foundation.then(Commands.literal("level")
                .executes(context -> run(context, c -> promptFoundationLevel(c)))
                .then(Commands.argument("y", IntegerArgumentType.integer())
                        .executes(context -> run(context, c -> setFoundationYLevel(
                                c, IntegerArgumentType.getInteger(c, "y"),
                                resolveRepository(c, service(c)))))
                        .then(repositoryArgument()
                                .executes(context -> run(context, c -> setFoundationYLevel(
                                        c, IntegerArgumentType.getInteger(c, "y"),
                                        stringArgument(c, "repo")))))));
        foundation.then(Commands.literal("size")
                .executes(context -> run(context, c -> promptBaseSize(c)))
                .then(Commands.argument("x", IntegerArgumentType.integer())
                        .then(Commands.argument("y", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .executes(context -> run(context, c -> setBaseSize(
                                                c, baseSizeArgument(c),
                                                resolveRepository(c, service(c)))))
                                        .then(repositoryArgument()
                                                .executes(context -> run(context, c -> setBaseSize(
                                                        c, baseSizeArgument(c),
                                                        stringArgument(c, "repo")))))))));
        root.then(foundation);

        // Task 30 (GitHub issue #1): the per-repository .gitignore feature
        // (task 46 renamed the typed command from ignore to gitignore; the
        // display name is ".gitignore" and the old ignore command is gone
        // entirely, with no hidden alias).  The greedy spec argument
        // disambiguates at runtime instead of with a Brigadier sibling layout:
        // a single token is a block id for the source's resolved repository,
        // "<repo> <block>" names the repository explicitly.  Brigadier 1.3.x
        // cannot express both forms as siblings — a single-token input ties
        // between the repo argument and the block sibling and the tie breaks
        // by insertion order, so "gitignore add stone" would never reach the
        // block-only form.
        LiteralArgumentBuilder<CommandSourceStack> ignore = Commands.literal("gitignore")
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
                                        c, stringArgument(c, "repo"))))))
                // Task 48: the mutually exclusive entity capture presets
                // (none/items/all).  The greedy spec mirrors add/remove: one
                // token is a preset for the source's resolved repository,
                // "<repo> <preset>" names the repository explicitly.  The
                // bare command reports the current preset.
                .then(Commands.literal("entities")
                        .executes(context -> run(context, c -> showEntityPreset(
                                c, resolveRepository(c, service(c)))))
                        .then(Commands.argument("spec", StringArgumentType.greedyString())
                                .suggests(Git4McCommands::suggestRepositories)
                                .executes(context -> run(context, c -> {
                                    Git4McService service = service(c);
                                    setEntityPreset(c, parseEntityPresetSpec(
                                            stringArgument(c, "spec"),
                                            repository -> repositoryExists(service, repository)));
                                }))));
        root.then(ignore);

        return root;
    }

    /**
     * Task 30 (GitHub issue #1): the parsed greedy {@code gitignore add/remove}
     * spec.  A {@code null} repository is the block-only form: the block id
     * applies to the source's resolved repository (task 29 routing).
     */
    record IgnoreSpec(String repository, String blockId) {
    }

    /**
     * Task 30 (GitHub issue #1): parses the {@code gitignore add/remove} spec.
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
                    "Specify a block id to ignore, e.g. /git4mc gitignore add minecraft:stone");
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
                    "A block id is a single token: /git4mc gitignore add <repo> <block>");
        }
        return new IgnoreSpec(repository, tokens[1]);
    }

    /**
     * Task 48: the parsed greedy {@code gitignore entities} spec.  A
     * {@code null} repository is the preset-only form: the preset applies to
     * the source's resolved repository (task 29 routing).
     */
    record EntityPresetSpec(String repository, EntityPreset preset) {
    }

    /**
     * Task 48: parses the {@code gitignore entities} spec.  One
     * whitespace-separated token is a preset name (preset-only form); two
     * tokens must start with an existing repository name and carry exactly
     * one preset, mirroring {@link #parseIgnoreSpec}'s runtime
     * disambiguation.
     */
    static EntityPresetSpec parseEntityPresetSpec(
            String spec, java.util.function.Predicate<String> repositoryExists
    ) {
        String trimmed = spec == null ? "" : spec.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("Specify an entity preset"
                    + " (none, items, or all), e.g. /git4mc gitignore entities items");
        }
        String[] tokens = trimmed.split("\\s+");
        if (tokens.length == 1) {
            return new EntityPresetSpec(null, EntityPreset.parse(tokens[0]));
        }
        String repository = tokens[0];
        if (!repositoryExists.test(repository)) {
            throw new IllegalArgumentException("Repository '" + repository
                    + "' does not exist; pass a single entity preset to set it in"
                    + " your repository, or create and select it first");
        }
        if (tokens.length > 2) {
            throw new IllegalArgumentException(
                    "An entity preset is a single token:"
                    + " /git4mc gitignore entities <repo> <preset>");
        }
        return new EntityPresetSpec(repository, EntityPreset.parse(tokens[1]));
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
            success(context.getSource(), "The .gitignore of '" + repository
                    + "' already contains " + blockId + ".");
            return;
        }
        service.addIgnoredBlock(repository, blockId);
        success(context.getSource(), "Added " + blockId + " to the .gitignore of '"
                + repository + "': new captures omit it; existing snapshots keep it.");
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
            success(context.getSource(), "The .gitignore of '" + repository
                    + "' does not contain " + blockId + "; nothing to remove.");
            return;
        }
        service.removeIgnoredBlock(repository, blockId);
        success(context.getSource(), "Removed " + blockId + " from the .gitignore of '"
                + repository + "'; new captures include it again.");
    }

    private static void listIgnoredBlocks(CommandContext<CommandSourceStack> context, String repository) {
        List<String> ignored = service(context).ignoredBlocks(repository);
        if (ignored.isEmpty()) {
            success(context.getSource(), "The .gitignore of '" + repository
                    + "' is empty; new captures include every block.");
            return;
        }
        success(context.getSource(), "'.gitignore' of '" + repository
                + "' — blocks omitted from new captures:");
        for (String blockId : ignored) {
            context.getSource().sendSystemMessage(
                    Component.literal(blockId).withStyle(ChatFormatting.GRAY));
        }
    }

    private static void clearIgnoredBlocks(CommandContext<CommandSourceStack> context, String repository) {
        service(context).clearIgnoredBlocks(repository);
        success(context.getSource(), "Cleared the .gitignore of '" + repository
                + "'; new captures include every block again.");
    }

    private static void showEntityPreset(CommandContext<CommandSourceStack> context, String repository) {
        EntityPreset preset = service(context).entityPreset(repository);
        success(context.getSource(), "The entity preset of '" + repository + "' is "
                + preset.settingName() + ": " + preset.capturePolicy() + ".");
    }

    private static void setEntityPreset(
            CommandContext<CommandSourceStack> context, EntityPresetSpec spec
    ) {
        Git4McService service = service(context);
        String repository = spec.repository() != null
                ? spec.repository()
                : resolveRepository(context, service);
        EntityPreset preset = spec.preset();
        // The presets are mutually exclusive: this selection replaces the
        // previous one.  Re-selecting the current preset is an idempotent
        // no-op with its own message, mirroring the ignore-add boundary.
        if (service.entityPreset(repository) == preset) {
            success(context.getSource(), "The entity preset of '" + repository
                    + "' is already " + preset.settingName() + ".");
            return;
        }
        service.setEntityPreset(repository, preset);
        success(context.getSource(), "Set the entity preset of '" + repository + "' to "
                + preset.settingName() + ": " + preset.capturePolicy()
                + "; existing snapshots keep them.");
    }

    private static void sendIgnoreHelp(CommandSourceStack source) {
        success(source, ".gitignore (per repository):");
        String[] lines = {
                "/git4mc gitignore list [repo]",
                "/git4mc gitignore add <block> | add <repo> <block>",
                "/git4mc gitignore remove <block> | remove <repo> <block>",
                "/git4mc gitignore clear [repo]",
                // Task 48: the entity capture presets.
                "/git4mc gitignore entities [preset] | entities <repo> <preset>"
        };
        for (String line : lines) {
            source.sendSystemMessage(Component.literal(line).withStyle(ChatFormatting.GRAY));
        }
        source.sendSystemMessage(Component.literal(
                "Blocks listed in .gitignore stay in the live world; new captures"
                + " (commits, releases, exports) omit them. A single block id acts"
                + " on your repository; '<repo> <block>' names it. The entity"
                + " preset (none, items, or all) replaces the previous selection;"
                + " players are never captured under any preset.")
                .withStyle(ChatFormatting.DARK_GRAY));
    }

    /**
     * Task 35 (GitHub issue #7): the {@code foundation show} form — reports
     * the repository's persisted base configuration: the foundation material
     * (default {@code minecraft:bedrock}, or the reserved no-platform
     * sentinel), the platform Y level (the bounds origin Y), and the base
     * size (the bounds size).
     */
    private static void showFoundation(CommandContext<CommandSourceStack> context, String repository) {
        Git4McService service = service(context);
        Optional<String> material = service.foundationMaterial(repository);
        DimensionMetadata.Bounds bounds = service.workspaceBounds(repository)
                .orElse(DimensionMetadata.Bounds.defaultBounds());
        success(context.getSource(), "Base configuration of '" + repository + "':");
        context.getSource().sendSystemMessage(Component.literal(
                "Foundation material: " + foundationMaterialDisplay(material.orElse(null)))
                .withStyle(ChatFormatting.GRAY));
        context.getSource().sendSystemMessage(Component.literal(
                "Foundation Y level: " + bounds.origin().getY())
                .withStyle(ChatFormatting.GRAY));
        context.getSource().sendSystemMessage(Component.literal(
                "Base size: " + formatSize(bounds.size()))
                .withStyle(ChatFormatting.GRAY));
        context.getSource().sendSystemMessage(Component.literal(
                "A material change takes effect on the next reset or foundation"
                + " laying; bounds changes take effect on the next workspace"
                + " operation. An existing foundation or build is never rewritten,"
                + " moved, or resized by a change alone.")
                .withStyle(ChatFormatting.DARK_GRAY));
    }

    /**
     * Task 35: sets the repository's foundation material from an explicit
     * block argument.  The command boundary validates against the block
     * registry and persists only the normalized registry ID, exactly like the
     * display-icon and ignore boundaries.
     */
    private static void setFoundationMaterial(
            CommandContext<CommandSourceStack> context, CommandBuildContext buildContext,
            BlockInput block, String repository
    ) {
        String material = BuiltInRegistries.BLOCK.getKey(block.getState().getBlock()).toString();
        service(context).setFoundationMaterial(repository, material);
        success(context.getSource(), foundationMaterialMessage(repository, material));
    }

    /**
     * Task 35: the bare {@code foundation material} form — the anvil prompt
     * the GUI uses.  Non-player sources have no anvil: the guidance throw
     * reaches them through the shared run/failure error path (execute
     * returns 0).  The player's repository resolves lazily when the answer
     * is submitted — after the player check — so the guidance never trips
     * the repository resolution; the answer is validated against the block
     * registry at this boundary (or is the reserved 'none' token) and only
     * the normalized registry ID is persisted, exactly like the GUI prompt.
     */
    private static void promptFoundationMaterial(
            CommandContext<CommandSourceStack> context, CommandBuildContext buildContext
    ) {
        ServerPlayer player = playerOf(context.getSource());
        if (player == null) {
            throw new IllegalStateException("Specify a foundation material:"
                    + " /git4mc foundation material <block>|none [repo]");
        }
        Git4McService service = service(context);
        requestAnvilInput(player, "Foundation material (e.g. minecraft:stone;"
                + " 'none' for no platform; the default is minecraft:bedrock)",
                null, true, text -> {
            String material = parseFoundationMaterialAnswer(buildContext, text);
            String repository = resolvePlayerRepository(player, service);
            service.setFoundationMaterial(repository, material);
            success(player, foundationMaterialMessage(repository, material));
        });
    }

    /**
     * Task 35 design change (2027-01-01): the explicit {@code foundation
     * material none} form — persists the reserved no-platform sentinel.  The
     * change takes effect on the next reset or foundation laying; an
     * existing foundation is never rewritten by it alone.
     */
    private static void setNoPlatformFoundation(
            CommandContext<CommandSourceStack> context, String repository
    ) {
        service(context).setFoundationMaterial(repository, DimensionMetadata.NO_PLATFORM_MATERIAL);
        success(context.getSource(), foundationMaterialMessage(
                repository, DimensionMetadata.NO_PLATFORM_MATERIAL));
    }

    /**
     * Task 35 design change (2027-01-01): the {@code init} branch.  A player
     * source creating a repository opens the foundation-configuration
     * prompts — the material ('none' for no platform, empty keeps the
     * default bedrock) and then the base dimensions (empty keeps the
     * default) — before the repository and its workspace are created, so
     * the first foundation lay uses the configured material (or lays
     * nothing).  The name prompt only opens for the bare form.  Console and
     * other non-player sources have no anvil: the explicit form keeps the
     * default behavior and the bare form points at it.
     */
    private static void initRepository(
            CommandContext<CommandSourceStack> context, String repository,
            CommandBuildContext buildContext
    ) {
        Git4McService service = service(context);
        ServerPlayer player = playerOf(context.getSource());
        if (player == null) {
            if (repository == null) {
                throw new IllegalStateException("Initialize a repository by name:"
                        + " /git4mc init <repo>");
            }
            service.workspaceManager().initializeWorkspace(repository);
            success(context.getSource(), "Initialized repository '" + repository
                    + "' and its workspace.");
            return;
        }
        if (repository == null) {
            // The bare form: the name prompt opens first; an invalid name is
            // refused at the answer boundary before any further prompt.
            requestAnvilInput(player, "New repository name", null, true, text ->
                    initPlayerRepository(player, service, buildContext,
                            RepoManager.validateRepositoryName(text.trim())));
            return;
        }
        initPlayerRepository(player, service, buildContext, repository);
    }

    /**
     * Task 35 design change (2027-01-01): the player creation flow behind
     * both init forms.  A repository without a workspace assignment is a
     * creation: the foundation-configuration prompts follow.  A repository
     * which already has an assignment is a re-initialization, not a
     * creation, and keeps the plain idempotent behavior — a material or
     * bounds change is configured through the foundation commands or the
     * Base configuration menu instead, never through a re-init prompt.
     */
    private static void initPlayerRepository(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext,
            String repository
    ) {
        if (service.workspaceManager().isAssigned(repository)) {
            service.workspaceManager().initializeWorkspace(repository);
            success(player, "Initialized repository '" + repository + "' and its workspace.");
            return;
        }
        promptFoundationCreation(player, service, buildContext, repository);
    }

    /**
     * Task 35 design change (2027-01-01): the creation prompts — the
     * foundation material ('none' for no platform, empty keeps the default
     * bedrock), then the base dimensions (empty keeps the default).  Every
     * answer is collected before anything is persisted: closing the anvil at
     * any prompt cancels the whole creation and leaves nothing behind.  The
     * shared apply step then persists the configuration before the workspace
     * is initialized, so the first foundation lay already uses it.
     */
    private static void promptFoundationCreation(
            ServerPlayer player, Git4McService service, CommandBuildContext buildContext,
            String repository
    ) {
        requestAnvilInput(player, "Foundation material for '" + repository + "'"
                + " (e.g. minecraft:stone; '" + NO_PLATFORM_TOKEN + "' for no platform;"
                + " empty keeps the default minecraft:bedrock)", null, false, materialText -> {
            String material = parseFoundationMaterialAnswer(buildContext, materialText);
            requestAnvilInput(player, "Base size for '" + repository + "'"
                    + " (X Y Z, e.g. 64 256 64; empty keeps the default"
                    + " 64 x 256 x 64)", null, false, sizeText -> {
                Vec3i size = parseBaseSizeAnswer(sizeText);
                createRepositoryWithFoundation(service, repository, material, size);
                success(player, "Initialized repository '" + repository
                        + "' and its workspace.");
            });
        });
    }

    /**
     * Task 35 design change (2027-01-01): the shared creation apply step
     * behind the command and GUI creation flows.  The Git repository is
     * created first (idempotent), then the configured foundation material
     * (nullable — an empty answer keeps the default bedrock) and base size
     * (nullable — an empty answer keeps the default) are persisted through
     * the metadata store, which assigns the pool entry on the first write,
     * and only then is the workspace initialized — so the FIRST foundation
     * lay already uses the configured material, or lays nothing for the
     * no-platform sentinel.
     */
    static void createRepositoryWithFoundation(
            Git4McService service, String repository, String material, Vec3i size
    ) {
        service.repositories().createRepository(repository);
        if (material != null) {
            service.setFoundationMaterial(repository, material);
        }
        if (size != null) {
            service.setBaseSize(repository, size);
        }
        service.workspaceManager().initializeWorkspace(repository);
    }

    /**
     * Task 35: parses the anvil {@code foundation material} answer — the
     * reserved 'none' token (case-insensitive) selects the no-platform
     * sentinel, an empty answer keeps the default bedrock (the creation
     * flow), and any other text is validated against the block registry and
     * normalized to its registry ID, exactly like the GUI prompt boundary.
     * Shared by the command and GUI prompt flows.
     */
    static String parseFoundationMaterialAnswer(CommandBuildContext buildContext, String text) {
        String answer = text.trim();
        if (answer.isEmpty()) {
            // The creation flow: an empty answer keeps the default bedrock.
            return null;
        }
        if (NO_PLATFORM_TOKEN.equalsIgnoreCase(answer)) {
            return DimensionMetadata.NO_PLATFORM_MATERIAL;
        }
        return Git4McGui.normalizeBlockId(buildContext, answer);
    }

    /**
     * Task 35: parses the anvil base-size answer — an empty answer keeps the
     * default size (the creation flow); otherwise the shared three-number
     * shape parser applies.  Shared by the command and GUI prompt flows.
     */
    static Vec3i parseBaseSizeAnswer(String text) {
        String answer = text.trim();
        return answer.isEmpty() ? null : parseBaseSize(answer);
    }

    /**
     * Task 35: the human-readable foundation material rendering — the
     * default bedrock for an unset material, the reserved no-platform
     * sentinel for 'none', otherwise the persisted identifier.  Shared by
     * the command output and the GUI lore/chat.
     */
    static String foundationMaterialDisplay(String material) {
        if (material == null) {
            return "minecraft:bedrock (default)";
        }
        if (DimensionMetadata.isNoPlatform(material)) {
            return "none (no platform)";
        }
        return material;
    }

    private static void setFoundationYLevel(
            CommandContext<CommandSourceStack> context, int level, String repository
    ) {
        // The metadata store owns every ceiling; its errors reach the player
        // through run/failure instead of duplicated UX checks.
        service(context).setFoundationYLevel(repository, level);
        success(context.getSource(), foundationLevelMessage(repository, level));
    }

    /**
     * Task 35: the bare {@code foundation level} anvil prompt — the same
     * guidance-before-resolution order and lazy repository resolution as
     * {@link #promptFoundationMaterial}; the shape is parsed here and every
     * ceiling is validated by the metadata store.
     */
    private static void promptFoundationLevel(CommandContext<CommandSourceStack> context) {
        ServerPlayer player = playerOf(context.getSource());
        if (player == null) {
            throw new IllegalStateException("Specify a foundation Y level:"
                    + " /git4mc foundation level <y> [repo]");
        }
        Git4McService service = service(context);
        requestAnvilInput(player, "Foundation Y level (e.g. 0)", null, true, text -> {
            int level = parseWholeNumber(text, "foundation Y level");
            String repository = resolvePlayerRepository(player, service);
            service.setFoundationYLevel(repository, level);
            success(player, foundationLevelMessage(repository, level));
        });
    }

    private static void setBaseSize(
            CommandContext<CommandSourceStack> context, Vec3i size, String repository
    ) {
        // As with the Y level: the store validates positivity, footprint, and
        // volume ceilings, and run/failure reports them.
        service(context).setBaseSize(repository, size);
        success(context.getSource(), baseSizeMessage(repository, size));
    }

    /**
     * Task 35: the bare {@code foundation size} anvil prompt — the same
     * guidance-before-resolution order and lazy repository resolution as
     * {@link #promptFoundationMaterial}; the shape is parsed here and every
     * ceiling is validated by the metadata store.
     */
    private static void promptBaseSize(CommandContext<CommandSourceStack> context) {
        ServerPlayer player = playerOf(context.getSource());
        if (player == null) {
            throw new IllegalStateException("Specify a base size:"
                    + " /git4mc foundation size <x> <y> <z> [repo]");
        }
        Git4McService service = service(context);
        requestAnvilInput(player, "Base size (X Y Z, e.g. 64 256 64)", null, true, text -> {
            Vec3i size = parseBaseSize(text);
            String repository = resolvePlayerRepository(player, service);
            service.setBaseSize(repository, size);
            success(player, baseSizeMessage(repository, size));
        });
    }

    /**
     * Task 35: the foundation-material success message — the no-platform
     * sentinel gets its own wording (no foundation layer is laid); a real
     * material keeps the reset semantics.  Shared by the command and GUI
     * flows.
     */
    static String foundationMaterialMessage(String repository, String material) {
        if (DimensionMetadata.isNoPlatform(material)) {
            return "Set the foundation of '" + repository + "' to no platform:"
                    + " no foundation layer is laid. An existing foundation is never"
                    + " rewritten by the change alone: reset the workspace (or lay a"
                    + " new foundation) for it to take effect.";
        }
        return "Set the foundation material of '" + repository + "' to " + material
                + ". An existing foundation is never rewritten: reset the workspace"
                + " (or lay a new foundation) for the change to take effect.";
    }

    private static String foundationLevelMessage(String repository, int level) {
        return "Set the foundation Y level of '" + repository + "' to " + level
                + "; it takes effect on the next workspace operation."
                + " An existing foundation or build never moves.";
    }

    private static String baseSizeMessage(String repository, Vec3i size) {
        return "Set the base size of '" + repository + "' to " + formatSize(size)
                + "; it takes effect on the next workspace operation."
                + " An existing foundation or build never resizes.";
    }

    /**
     * Task 35: reads the explicit {@code size} X/Y/Z arguments into a size.
     * The command boundary only assembles the value — every ceiling lives in
     * the metadata store, whose errors {@link #run} reports.
     */
    private static Vec3i baseSizeArgument(CommandContext<CommandSourceStack> context) {
        return new Vec3i(
                IntegerArgumentType.getInteger(context, "x"),
                IntegerArgumentType.getInteger(context, "y"),
                IntegerArgumentType.getInteger(context, "z"));
    }

    /**
     * Task 35: parses the anvil {@code size} answer — three whitespace-
     * separated whole numbers (X Y Z).  Shared by the command prompt flow and
     * the GUI Base configuration menu.  Only the shape is parsed here; every
     * ceiling is validated by the metadata store.
     */
    static Vec3i parseBaseSize(String text) {
        String[] parts = text.trim().split("\\s+");
        if (parts.length != 3) {
            throw new IllegalArgumentException(
                    "Enter the base size as three whole numbers: X Y Z (e.g. 64 256 64)");
        }
        return new Vec3i(
                parseWholeNumber(parts[0], "base size X"),
                parseWholeNumber(parts[1], "base size Y"),
                parseWholeNumber(parts[2], "base size Z"));
    }

    /**
     * Task 35: parses a whole-number answer (the foundation Y level or one
     * base-size component) and refuses non-numeric text with a clear message
     * instead of the raw {@link NumberFormatException}.  Shared by the
     * command and GUI prompt flows.
     */
    static int parseWholeNumber(String text, String what) {
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("The " + what + " must be a whole number");
        }
    }

    /** Task 35: the shared base-size rendering, e.g. "64 x 256 x 64". */
    static String formatSize(Vec3i size) {
        return size.getX() + " x " + size.getY() + " x " + size.getZ();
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
                // Task 52: canonical names only — the duplicate create/use/
                // repos/status literals were removed from the tree.
                "/git4mc init <repo>",
                "/git4mc select <repo> | repositories | active",
                "/git4mc overworld",
                "/git4mc delete [repo] | delete confirm <repo>",
                "/git4mc commit [message...] | log",
                "/git4mc checkout <ref>",
                "/git4mc release <name> [notes...] | releases",
                "/git4mc load-release <name> | load-release <repo> <name>",
                "/git4mc export-schematic [repo] [ref...]",
                "/git4mc export-release <name> | export-release <repo> <name>",
                "/git4mc http enable [port] | disable | status",
                "/git4mc block <block>",
                // Task 46: the ignore feature is typed as gitignore and
                // displayed as .gitignore.
                "/git4mc gitignore list | add | remove | clear | entities",
                // Task 35 (GitHub issue #7): the per-repository base
                // configuration — foundation material, platform Y level, and
                // base size.  Task 35 design change (2027-01-01): the
                // material form accepts the reserved 'none' token (no
                // platform).
                "/git4mc foundation show | material <block>|none | level <y> | size <x> <y> <z>"
        };
        for (String line : lines) {
            source.sendSystemMessage(Component.literal(line).withStyle(ChatFormatting.GRAY));
        }
        // Task 29: document the player/console resolution split so the
        // per-player routing and the console default are discoverable.
        source.sendSystemMessage(Component.literal(
                "Players: commands act on the repository you are in or selected;"
                + " select teleports only you.").withStyle(ChatFormatting.DARK_GRAY));
        source.sendSystemMessage(Component.literal(
                "Console: pass <repo> or rely on the server default set by select;"
                + " console never uses a player's selection.")
                .withStyle(ChatFormatting.DARK_GRAY));
        // Task 31: document the commit prompt split so the subject/description
        // flow is discoverable.  Task 45: the inline form gained the
        // "subject | description" delimiter with \| escaping.
        source.sendSystemMessage(Component.literal(
                "Commit: bare commit prompts for a subject and an optional description"
                + " ('none' for no description); inline: commit <subject> | <description>"
                + " — '\\|' is a literal pipe and an empty description is subject-only.")
                .withStyle(ChatFormatting.DARK_GRAY));
        // Task 35: document the base-configuration semantics so operators
        // understand when a change takes effect.
        source.sendSystemMessage(Component.literal(
                "Base configuration: a material change takes effect on the next"
                + " reset or foundation laying; bounds changes take effect on the"
                + " next workspace operation. An existing foundation or build is"
                + " never rewritten, moved, or resized by a change alone.")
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
        // Task 49: the release name moved to the anvil GUI; the notes below
        // stay a chat prompt (multiline, with the 'none' sentinel).
        requestAnvilInput(player, "Release name for '" + repository + "'", null, true, name -> {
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
     *
     * <p>Task 49: the subject prompt moved to the anvil GUI (taking the
     * result submits it); the description stays a chat prompt. The first
     * commit of a repository gets the {@code initial commit} suggestion
     * advertised when the anvil opens.</p>
     */
    private static void promptForCommit(CommandContext<CommandSourceStack> context)
            throws CommandSyntaxException {
        ServerPlayer player = context.getSource().getPlayerOrException();
        Git4McService service = service(context);
        // Task 29: the prompt form is player-only, so it always resolves the
        // player's own repository (dimension or selection).
        String repository = resolvePlayerRepository(player, service);
        requestAnvilInput(player, "Commit message for '" + repository + "'",
                service.headCommit(repository).isEmpty() ? "initial commit" : null, true, subject -> {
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
     * optional description. Task 45 routes both producers through this
     * helper: the prompt flows and the inline {@code commit <subject> |
     * <description>} form, whose parser yields a {@code null} description
     * for subject-only values. The description follows the release-notes
     * sentinel convention: {@code none} (case-insensitive) means no
     * description. With a description the stored message is
     * {@code subject + "\n\n" + description}, so the subject stays the first
     * line shown by {@code log}. The cancellation tokens ({@code -} /
     * {@code cancel}) never reach this method: task 49 kept the description
     * a chat prompt, and {@link Git4McTextInput} consumes the tokens and
     * aborts the whole commit before it runs.
     */
    static String composeCommitMessage(String subject, String description) {
        if (description == null || description.equalsIgnoreCase("none")) {
            return subject;
        }
        return subject + "\n\n" + description;
    }

    /**
     * Task 45: the parsed inline {@code commit <message>} value.  The
     * subject is never blank; the description is {@code null} when the
     * inline message carries no unescaped {@code |} delimiter or when the
     * description field is blank, which composes a subject-only commit.
     */
    record InlineCommitMessage(String subject, String description) {
    }

    /**
     * Task 45: parses the inline {@code commit} value into subject and
     * optional description.  The approved form is
     * {@code commit <subject> | <description>} (for example
     * {@code commit "initial commit" | "first build"}):
     *
     * <ul>
     *   <li>Only the <em>first</em> unescaped {@code |} splits the fields;
     *       later unescaped pipes stay literal text inside the description.</li>
     *   <li>{@code \|} is a literal pipe in either field; a backslash before
     *       any other character is literal.</li>
     *   <li>Both fields are trimmed; a field fully wrapped in matching double
     *       quotes has exactly one quote layer stripped, so the documented
     *       quoted example produces unquoted text.</li>
     *   <li>A blank description field (or no delimiter at all) yields a
     *       {@code null} description — a subject-only commit.  A literal
     *       {@code none} description follows the prompt-flow convention and
     *       {@link #composeCommitMessage} composes a subject-only commit.</li>
     *   <li>A blank subject is malformed: the parser fails before anything is
     *       committed.</li>
     * </ul>
     */
    static InlineCommitMessage parseInlineCommitMessage(String raw) {
        String message = raw == null ? "" : raw;
        StringBuilder subject = new StringBuilder();
        StringBuilder description = new StringBuilder();
        boolean inDescription = false;
        for (int i = 0; i < message.length(); i++) {
            char character = message.charAt(i);
            if (character == '\\' && i + 1 < message.length()
                    && message.charAt(i + 1) == '|') {
                // '\|' is a literal pipe in whichever field is being built.
                (inDescription ? description : subject).append('|');
                i++;
            } else if (character == '|' && !inDescription) {
                // The first unescaped pipe opens the description field.
                inDescription = true;
            } else {
                (inDescription ? description : subject).append(character);
            }
        }
        String subjectText = unquoteSurrounding(subject.toString().trim());
        String descriptionText = unquoteSurrounding(description.toString().trim());
        if (subjectText.isEmpty()) {
            throw new IllegalArgumentException(
                    "A commit needs a non-blank subject: /git4mc commit <subject>"
                    + " or /git4mc commit <subject> | <description> ('\\|' for a literal pipe)");
        }
        // An empty (or whitespace-only) description field is a subject-only
        // commit, exactly like a message without any delimiter.
        return new InlineCommitMessage(subjectText, descriptionText.isEmpty() ? null : descriptionText);
    }

    /**
     * Task 45: strips exactly one layer of matching surrounding double quotes
     * from a trimmed field, so {@code "initial commit"} yields
     * {@code initial commit} while {@code "unbalanced} stays untouched.
     */
    private static String unquoteSurrounding(String text) {
        if (text.length() >= 2 && text.charAt(0) == '"' && text.charAt(text.length() - 1) == '"') {
            return text.substring(1, text.length() - 1);
        }
        return text;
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

    /**
     * Task 49: the anvil-backed counterpart of {@link #requestInput} for
     * every eligible single-line value. The vanilla anvil screen renders on
     * dedicated-server clients without a client mod; taking the result
     * submits the typed text and closing the anvil cancels the prompt.
     * Operator permission is checked when the prompt opens and again when
     * the value is submitted, exactly like the chat prompt.
     */
    private static void requestAnvilInput(
            ServerPlayer player, String prompt, String suggestion, boolean required,
            Consumer<String> callback
    ) {
        if (!canUse(player)) {
            failure(player, "You do not have permission to use git4mc.");
            return;
        }
        Git4McAnvilPrompt.open(player, new Git4McAnvilPrompt.Request(
                prompt, suggestion, required, text -> {
            if (!canUse(player)) {
                failure(player, "You do not have permission to use git4mc.");
                return;
            }
            try {
                callback.accept(text);
            } catch (RuntimeException e) {
                failure(player, e);
            }
        }));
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
