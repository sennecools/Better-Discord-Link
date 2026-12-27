package com.betterdiscordlink.minecraft;

import java.util.List;
//? if neoforge {
import net.minecraft.network.protocol.common.custom.BrandPayload;
//?}
import net.minecraft.server.level.ServerPlayer;

/** The players who finished joining: written by the server thread only, readable from any thread. */
final class OnlinePlayers {
    private volatile List<ServerPlayer> players = List.of();

    void update(List<ServerPlayer> current) {
        //? if neoforge {
        // NeoForge creates a connection's channel sets on the first lookup, without synchronisation.
        for (ServerPlayer player : current) {
            if (player.connection.isAcceptingMessages()) {
                player.connection.hasChannel(BrandPayload.TYPE);
            }
        }
        //?}
        players = List.copyOf(current);
    }

    List<ServerPlayer> list() {
        return players;
    }
}
