//? if fabric {
/*package com.betterdiscordlink.minecraft.events.mixin;

import com.betterdiscordlink.minecraft.events.EventRelay;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(PlayerAdvancements.class)
abstract class PlayerAdvancementsMixin {

    @Shadow
    private ServerPlayer player;

    // Fabric API has no advancement event; the rewards grant runs exactly once, when the advancement completes
    @Inject(method = "award", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/advancements/AdvancementRewards;grant(Lnet/minecraft/server/level/ServerPlayer;)V"))
    private void betterdiscordlink$earned(AdvancementHolder advancement, String criterion, CallbackInfoReturnable<Boolean> cir) {
        EventRelay.advancement(this.player, advancement);
    }
}
*///?}
