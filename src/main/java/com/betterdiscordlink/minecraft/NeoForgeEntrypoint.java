//? if neoforge {
package com.betterdiscordlink.minecraft;

import com.betterdiscordlink.minecraft.events.EventRelay;
import java.nio.file.Path;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.ServerChatEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.AdvancementEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;

@Mod(value = "betterdiscordlink", dist = Dist.DEDICATED_SERVER)
public final class NeoForgeEntrypoint {

    private static final String LOADER = "neoforge";

    public NeoForgeEntrypoint() {
        Path configDirectory = FMLPaths.CONFIGDIR.get().resolve("betterdiscordlink");
        IEventBus bus = NeoForge.EVENT_BUS;
        bus.addListener(ServerStartingEvent.class, event -> EventRelay.start(event.getServer(), configDirectory, LOADER));
        bus.addListener(ServerStartedEvent.class, event -> EventRelay.started());
        bus.addListener(ServerStoppingEvent.class, event -> EventRelay.stopping());
        bus.addListener(ServerStoppedEvent.class, event -> EventRelay.stopped());
        bus.addListener(RegisterCommandsEvent.class, event -> EventRelay.commands(event.getDispatcher()));
        bus.addListener(PlayerEvent.PlayerLoggedInEvent.class, event -> {
            if (event.getEntity() instanceof ServerPlayer player) {
                EventRelay.join(player);
            }
        });
        bus.addListener(PlayerEvent.PlayerLoggedOutEvent.class, event -> {
            if (event.getEntity() instanceof ServerPlayer player) {
                EventRelay.leave(player);
            }
        });
        // LOWEST ignoring cancelled events: only observe chat and deaths that really happen, never modify them
        bus.addListener(EventPriority.LOWEST, false, ServerChatEvent.class,
                event -> EventRelay.guard("chat", () -> chat(event)));
        bus.addListener(EventPriority.LOWEST, false, LivingDeathEvent.class, event -> {
            if (event.getEntity() instanceof ServerPlayer player) {
                EventRelay.death(player, event.getSource());
            }
        });
        bus.addListener(AdvancementEvent.AdvancementEarnEvent.class, event -> {
            if (event.getEntity() instanceof ServerPlayer player) {
                EventRelay.advancement(player, event.getAdvancement());
            }
        });
    }

    private static void chat(ServerChatEvent event) {
        Session session = RuntimeBridge.session();
        if (session != null) {
            session.chat(event.getPlayer(), event.getRawText(), event.getMessage().getString());
        }
    }
}
//?}
