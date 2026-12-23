package com.betterdiscordlink.mixin.server;

import com.betterdiscordlink.minecraft.RuntimeBridge;
import com.betterdiscordlink.mixin.JoinLeaveBroadcast;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ServerGamePacketListenerImpl.class)
public abstract class PlayerDisconnectMixin {
    @Shadow
    public ServerPlayer player;

    @WrapOperation(method = "removePlayerFromWorld", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/players/PlayerList;broadcastSystemMessage(Lnet/minecraft/network/chat/Component;Z)V"))
    private void betterdiscordlink$leave(PlayerList list, Component message, boolean overlay, Operation<Void> original) {
        JoinLeaveBroadcast.send(list, message, RuntimeBridge.leaveMessage(player), overlay, original);
    }
}
