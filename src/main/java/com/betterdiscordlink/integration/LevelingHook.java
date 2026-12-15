package com.betterdiscordlink.integration;

import com.google.gson.JsonObject;
import java.lang.invoke.MethodHandle;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** Better Leveling public API: {@code BetterLevelingAPI.getProgressionView(UUID)} read from its committed cache. */
final class LevelingHook {
    static final String API = "com.betterleveling.api.BetterLevelingAPI";
    static final String VIEW = "com.betterleveling.api.PlayerProgressionView";

    private final MethodHandle view;
    private final MethodHandle level;
    private final MethodHandle starIcon;
    private final AtomicBoolean failureLogged = new AtomicBoolean();

    private LevelingHook(MethodHandle view, MethodHandle level, MethodHandle starIcon) {
        this.view = view;
        this.level = level;
        this.starIcon = starIcon;
    }

    static LevelingHook load(Reflect.Classes classes) {
        return Reflect.load("Better Leveling", classes, found -> {
            Class<?> api = found.find(API);
            Class<?> view = found.find(VIEW);
            return new LevelingHook(Reflect.method(api, "getProgressionView", UUID.class),
                    Reflect.method(view, "level"), Reflect.method(view, "starIcon"));
        });
    }

    void decorate(UUID player, JsonObject data) {
        try {
            Optional<?> progression = (Optional<?>) view.invoke(player);
            if (progression.isEmpty()) {
                return;
            }
            Object snapshot = progression.get();
            int playerLevel = (int) level.invoke(snapshot);
            String icon = (String) starIcon.invoke(snapshot);
            data.addProperty("level", playerLevel);
            if (icon != null && !icon.isBlank()) {
                data.addProperty("starIcon", icon);
            }
        } catch (Throwable t) {
            Reflect.warnOnce(failureLogged, "Better Leveling API call failed; chat level stays empty", t);
        }
    }
}
