package com.betterdiscordlink.mixin.server;

import com.betterdiscordlink.mixin.LoginGate;
import net.minecraft.network.chat.Component;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(ServerLoginPacketListenerImpl.class)
public abstract class LoginDisconnectMixin {
    @ModifyArg(
            method = "disconnect(Lnet/minecraft/network/chat/Component;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/network/protocol/login/ClientboundLoginDisconnectPacket;<init>(Lnet/minecraft/network/chat/Component;)V")
    )
    private Component betterdiscordlink$privateReason(Component reason) {
        return LoginGate.outgoing(reason);
    }
}
