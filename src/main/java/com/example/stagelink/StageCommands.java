package com.example.stagelink;

import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.minecraft.text.Text;

/** Accessible even to spectators without a console or remote. */
final class StageCommands {
    static void register() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher,registry) ->
                dispatcher.register(ClientCommandManager.literal("stagelink")
                        .executes(ctx -> {
                            ctx.getSource().sendFeedback(Text.literal(StageClient.diagnostics()));
                            return 1;
                        })
                        .then(ClientCommandManager.literal("watch").executes(ctx -> {
                            var projection = StageClient.screening();
                            if (projection != null) projection.watchNearby();
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("unwatch").executes(ctx -> {
                            var projection = StageClient.screening();
                            if (projection != null) projection.leave();
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("join").executes(ctx -> {
                            StageClient.invite();
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("listen").executes(ctx -> {
                            var mic=StageClient.microphone();
                            if(mic!=null) mic.requestListening();
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("mute").executes(ctx -> {
                            var mic=StageClient.microphone();
                            if(mic!=null) mic.listen(null);
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("off").executes(ctx -> {
                            var mic=StageClient.microphone();
                            if(mic!=null) mic.off();
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("leave").executes(ctx -> {
                            StageClient.consent(false);
                            return 1;
                        }))));
    }
}
