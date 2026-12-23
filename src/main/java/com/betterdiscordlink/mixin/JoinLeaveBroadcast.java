package com.betterdiscordlink.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.network.chat.Component;
import net.minecraft.server.players.PlayerList;

public final class JoinLeaveBroadcast {
    private JoinLeaveBroadcast() {
    }

    /** Shows players the custom line; the console keeps the vanilla one, which panels and log parsers rely on. */
    public static void send(PlayerList list, Component vanilla, Component custom, boolean overlay, Operation<Void> original) {
        if (custom == null) {
            original.call(list, vanilla, overlay);
        } else {
            list.broadcastSystemMessage(vanilla, reader -> custom, overlay);
        }
    }
}
