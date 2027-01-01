package com.sassobullo.git4mc;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class Git4Mc implements ModInitializer {
    public static final String MOD_ID = "git4mc";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitialize() {
        CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) ->
                Git4McCommands.register(dispatcher, buildContext));
        Git4McTextInput.register();
        // Task 27: keep the runtime per-player selection in sync with each
        // player's dimension lifecycle (join, respawn, teleport, disconnect).
        PlayerSelectionSync.register();

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            Git4McTextInput.cancel(handler.player);
            // Task 49: an open anvil prompt dies with its player too.
            Git4McAnvilPrompt.cancel(handler.player);
        });

        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            try {
                Git4McCommands.service(server);
                LOGGER.info("git4mc service started for {}", server.getWorldPath(
                        net.minecraft.world.level.storage.LevelResource.DATA));
            } catch (RuntimeException e) {
                // Commands and GUIs retry service creation lazily. A malformed
                // optional HTTP configuration must not prevent the server from
                // starting or making the rest of git4mc unavailable.
                LOGGER.error("Could not start the git4mc service", e);
            }
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            Git4McTextInput.clear();
            Git4McAnvilPrompt.clear();
            Git4McCommands.close(server);
            LOGGER.info("git4mc service stopped");
        });

        LOGGER.info("git4mc initialized");
    }

    public static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(MOD_ID, path);
    }
}
