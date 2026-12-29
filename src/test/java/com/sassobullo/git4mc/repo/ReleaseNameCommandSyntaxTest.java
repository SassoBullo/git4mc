package com.sassobullo.git4mc.repo;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Locks the player-facing command syntax for release names containing
 * {@code /}.
 *
 * <p>This is a pure-Brigadier mirror of the argument builders in
 * {@code Git4McCommands}: {@code release <name> [notes...]},
 * {@code load-release <name> | load-release <repo> <name>}, and
 * {@code export-release <name> | export-release <repo> <name>} all use
 * {@link StringArgumentType#string()} for the release name and
 * {@link StringArgumentType#word()} for the repository name. Registering
 * the real commands needs the full Minecraft runtime and registries, so
 * the mirror keeps the same argument types and documents the syntax:
 * Brigadier's ordinary string is a quotable phrase, so an unquoted slash
 * ends the argument early and the command fails to run (Brigadier reports
 * it either as a parse-time "Expected whitespace to end one argument, but
 * found trailing data" error or as an execute-time "incorrect argument"
 * error, depending on the surrounding arguments). Slash-containing release
 * names must therefore be quoted, either {@code "release/1.0"} or
 * {@code 'release/1.0'}.</p>
 */
class ReleaseNameCommandSyntaxTest {
    private final CommandDispatcher<String> dispatcher = new CommandDispatcher<>();
    private String lastRepository;
    private String lastReleaseName;
    private String lastNotes;

    ReleaseNameCommandSyntaxTest() {
        dispatcher.register(LiteralArgumentBuilder.<String>literal("git4mc")
                .then(LiteralArgumentBuilder.<String>literal("release")
                        .then(releaseNameArgument()
                                .then(RequiredArgumentBuilder.<String, String>argument("notes",
                                                StringArgumentType.greedyString())
                                        .executes(context -> {
                                            lastReleaseName = releaseName(context);
                                            lastNotes = StringArgumentType.getString(context, "notes");
                                            return 1;
                                        }))))
                .then(LiteralArgumentBuilder.<String>literal("load-release")
                        .then(releaseNameArgument())
                        .then(repositoryArgument()
                                .then(releaseNameArgument())))
                .then(LiteralArgumentBuilder.<String>literal("export-release")
                        .then(releaseNameArgument())
                        .then(repositoryArgument()
                                .then(releaseNameArgument()))));
    }

    @Test
    void unquotedSlashReleaseNamesFailToExecute() {
        // The quotable-phrase reader stops at the '/', so an unquoted slash
        // release name never reaches the command body. Whether Brigadier
        // reports this as a parse exception or an execute-time "incorrect
        // argument" error depends on the surrounding arguments, so the
        // robust contract is simply that the command cannot run.
        assertCommandFails("git4mc load-release release/1.0");
        assertCommandFails("git4mc export-release release/1.0");
        assertCommandFails("git4mc release release/1.0 some notes");
        assertCommandFails("git4mc load-release demo release/1.0");
    }

    @Test
    void quotedSlashReleaseNamesParseToTheExactName() throws Exception {
        assertEquals("release/1.0", execute("git4mc load-release \"release/1.0\""));
        assertEquals("release/1.0", execute("git4mc load-release 'release/1.0'"));
        assertEquals("release/1.0", execute("git4mc export-release \"release/1.0\""));

        // Two-argument form: plain repository word + quoted release name.
        execute("git4mc load-release demo \"release/1.0\"");
        assertEquals("demo", lastRepository);
        assertEquals("release/1.0", lastReleaseName);

        // Release creation: quoted name followed by greedy notes.
        execute("git4mc release \"rel/1\" first notes here");
        assertEquals("rel/1", lastReleaseName);
        assertEquals("first notes here", lastNotes);
    }

    @Test
    void plainReleaseNamesNeedNoQuoting() throws Exception {
        assertEquals("v1.0", execute("git4mc load-release v1.0"));
        assertEquals("v2", execute("git4mc export-release v2"));
        execute("git4mc load-release demo v3");
        assertEquals("demo", lastRepository);
        assertEquals("v3", lastReleaseName);
    }

    /**
     * Mirrors Git4McCommands.releaseNameArgument(): the leaf reads the
     * release name and, when present, the repository argument from an
     * ancestor node exactly the way the real commands read "repo".
     */
    private RequiredArgumentBuilder<String, String> releaseNameArgument() {
        return RequiredArgumentBuilder.<String, String>argument("name", StringArgumentType.string())
                .executes(context -> {
                    lastReleaseName = releaseName(context);
                    try {
                        lastRepository = StringArgumentType.getString(context, "repo");
                    } catch (IllegalArgumentException absent) {
                        lastRepository = null;
                    }
                    return 1;
                });
    }

    /** Mirrors Git4McCommands.repositoryArgument() (word + suggestions). */
    private RequiredArgumentBuilder<String, String> repositoryArgument() {
        return RequiredArgumentBuilder.<String, String>argument("repo", StringArgumentType.word());
    }

    private static String releaseName(CommandContext<String> context) {
        return StringArgumentType.getString(context, "name");
    }

    private String execute(String input) throws CommandSyntaxException {
        lastRepository = null;
        lastReleaseName = null;
        lastNotes = null;
        ParseResults<String> results = dispatcher.parse(input, "source");
        assertTrue(results.getExceptions().isEmpty(),
                () -> input + " should parse, got " + results.getExceptions());
        dispatcher.execute(results);
        return lastReleaseName;
    }

    private void assertCommandFails(String input) {
        ParseResults<String> results = dispatcher.parse(input, "source");
        assertThrows(CommandSyntaxException.class,
                () -> dispatcher.execute(results), input);
    }
}
