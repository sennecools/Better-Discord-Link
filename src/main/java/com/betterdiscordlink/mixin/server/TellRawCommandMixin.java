package com.betterdiscordlink.mixin.server;

import com.betterdiscordlink.mixin.TellrawRelay;
import com.mojang.brigadier.Command;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.commands.TellRawCommand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(TellRawCommand.class)
public abstract class TellRawCommandMixin {
    @ModifyArg(
            method = "register",
            at = @At(value = "INVOKE", target = "Lcom/mojang/brigadier/builder/RequiredArgumentBuilder;executes(Lcom/mojang/brigadier/Command;)Lcom/mojang/brigadier/builder/ArgumentBuilder;", remap = false)
    )
    private static Command<CommandSourceStack> betterdiscordlink$relay(Command<CommandSourceStack> command) {
        return TellrawRelay.wrap(command);
    }
}
