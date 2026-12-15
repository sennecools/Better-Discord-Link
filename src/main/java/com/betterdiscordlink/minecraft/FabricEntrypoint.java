//? if fabric {
/*package com.betterdiscordlink.minecraft;

import com.betterdiscordlink.minecraft.events.EventRelay;
import java.nio.file.Path;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.level.ServerPlayer;

public final class FabricEntrypoint implements DedicatedServerModInitializer {

    private static final String LOADER = "fabric";

    @Override
    public void onInitializeServer() {
        Path configDirectory = FabricLoader.getInstance().getConfigDir().resolve("betterdiscordlink");
        ServerLifecycleEvents.SERVER_STARTING.register(server -> EventRelay.start(server, configDirectory, LOADER));
        ServerLifecycleEvents.SERVER_STARTED.register(server -> EventRelay.started());
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> EventRelay.stopping());
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> EventRelay.stopped());
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> EventRelay.commands(dispatcher));
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> EventRelay.join(handler.getPlayer()));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> EventRelay.leave(handler.getPlayer()));
        // CHAT_MESSAGE only fires for messages that passed ALLOW_CHAT_MESSAGE, and observers cannot alter them
        ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) -> EventRelay.chat(sender, message.signedContent()));
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (entity instanceof ServerPlayer player) {
                EventRelay.death(player, source);
            }
        });
    }
}
*///?}
