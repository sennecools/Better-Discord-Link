package com.betterdiscordlink.mixin.server;

import java.util.Map;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.AdvancementProgress;
import net.minecraft.server.PlayerAdvancements;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(PlayerAdvancements.class)
public interface AdvancementProgressAccessor {
    // Reading existing progress avoids creating entries for every unstarted modded advancement.
    @Accessor("progress")
    Map<AdvancementHolder, AdvancementProgress> betterdiscordlink$progress();
}
