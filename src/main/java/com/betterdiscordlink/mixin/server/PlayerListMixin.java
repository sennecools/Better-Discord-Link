package com.betterdiscordlink.mixin.server;

import com.betterdiscordlink.minecraft.RuntimeBridge;
import com.betterdiscordlink.minecraft.events.EventRelay;
import com.betterdiscordlink.mixin.JoinLeaveBroadcast;
import com.betterdiscordlink.mixin.LoginGate;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import java.net.SocketAddress;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
//? if >=1.21.9 {
/*import net.minecraft.server.players.NameAndId;
*///?} else {
import com.mojang.authlib.GameProfile;
//?}

@Mixin(PlayerList.class)
public abstract class PlayerListMixin {
    //? if >=1.21.9 {
    /*@Inject(method = "canPlayerLogin", at = @At("RETURN"), cancellable = true)
    private void betterdiscordlink$admit(SocketAddress address, NameAndId player, CallbackInfoReturnable<Component> cir) {
        if (cir.getReturnValue() == null) {
            boolean operator = ((PlayerList) (Object) this).isOp(player);
            Component denial = LoginGate.admit(player.id(), player.name(), operator);
            if (denial != null) {
                cir.setReturnValue(denial);
            }
        }
    }
    *///?} else {
    @Inject(method = "canPlayerLogin", at = @At("RETURN"), cancellable = true)
    private void betterdiscordlink$admit(SocketAddress address, GameProfile profile, CallbackInfoReturnable<Component> cir) {
        if (cir.getReturnValue() == null) {
            boolean operator = ((PlayerList) (Object) this).isOp(profile);
            Component denial = LoginGate.admit(profile.getId(), profile.getName(), operator);
            if (denial != null) {
                cir.setReturnValue(denial);
            }
        }
    }
    //?}

    @WrapOperation(method = "placeNewPlayer", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/players/PlayerList;broadcastSystemMessage(Lnet/minecraft/network/chat/Component;Z)V"))
    private void betterdiscordlink$join(PlayerList list, Component message, boolean overlay, Operation<Void> original, @Local(argsOnly = true) ServerPlayer player) {
        JoinLeaveBroadcast.send(list, message, RuntimeBridge.joinMessage(player), overlay, original);
    }

    @Inject(method = {"placeNewPlayer", "remove"}, at = @At("RETURN"))
    private void betterdiscordlink$playersChanged(CallbackInfo ci) {
        EventRelay.players(((PlayerList) (Object) this).getPlayers());
    }

    @Inject(method = "respawn", at = @At("RETURN"))
    private void betterdiscordlink$playerReplaced(CallbackInfoReturnable<ServerPlayer> cir) {
        EventRelay.players(((PlayerList) (Object) this).getPlayers());
    }

    @Inject(method = "broadcastChatMessage(Lnet/minecraft/network/chat/PlayerChatMessage;Lnet/minecraft/commands/CommandSourceStack;Lnet/minecraft/network/chat/ChatType$Bound;)V", at = @At("HEAD"))
    private void betterdiscordlink$announce(PlayerChatMessage message, CommandSourceStack source, ChatType.Bound bound, CallbackInfo ci) {
        if (bound.chatType().is(ChatType.SAY_COMMAND)) {
            RuntimeBridge.announcement(source.getPlayer(), message.decoratedContent().getString(), "say");
        }
    }
}
