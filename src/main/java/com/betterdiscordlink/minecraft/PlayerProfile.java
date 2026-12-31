package com.betterdiscordlink.minecraft;

import com.betterdiscordlink.mixin.server.AdvancementProgressAccessor;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.StatType;
import net.minecraft.stats.Stats;

final class PlayerProfile {
    private static final Pattern SKIN = Pattern.compile("https?://textures\\.minecraft\\.net/texture/([a-f0-9]{32,64})");
    private static final Pattern STAR = Pattern.compile("(?:^|[:/])atm[_-]?star$");

    private PlayerProfile() {}

    static JsonObject capture(ServerPlayer player) {
        JsonObject data = new JsonObject();
        data.addProperty("uuid", player.getUUID().toString());
        data.addProperty("name", player.getScoreboardName());
        data.addProperty("sampledAt", System.currentTimeMillis());
        data.addProperty("playtimeTicks", player.getStats().getValue(Stats.CUSTOM.get(Stats.PLAY_TIME)));
        addCounters(data, player);
        JsonArray ids = new JsonArray();
        boolean star = false;
        int remaining = 240_000;
        boolean truncated = false;
        var progress = (AdvancementProgressAccessor) player.getAdvancements();
        for (var entry : progress.betterdiscordlink$progress().entrySet()) {
            if (!entry.getValue().isDone()) {
                continue;
            }
            String id = entry.getKey().id().toString();
            boolean isStar = isAtmStar(id);
            star |= isStar;
            if (!isStar && entry.getKey().value().display().isEmpty()) {
                continue;
            }
            // Resource identifiers are ASCII and need no JSON escaping.
            if (id.length() + 3 > remaining) {
                truncated = true;
                continue;
            }
            ids.add(id);
            remaining -= id.length() + 3;
        }
        data.add("advancements", ids);
        data.addProperty("truncated", truncated);
        data.addProperty("atmStar", star);
        //? if >=1.21.9 {
        /*var properties = player.getGameProfile().properties();
        *///?} else {
        var properties = player.getGameProfile().getProperties();
        //?}
        for (var texture : properties.get("textures")) {
            if (addSkin(data, texture.value())) {
                break;
            }
        }
        return data;
    }

    private static void addCounters(JsonObject data, ServerPlayer player) {
        var stats = player.getStats();
        addCounter(data, "deaths", stats.getValue(Stats.CUSTOM.get(Stats.DEATHS)));
        addCounter(data, "mobKills", stats.getValue(Stats.CUSTOM.get(Stats.MOB_KILLS)));
        addCounter(data, "playerKills", stats.getValue(Stats.CUSTOM.get(Stats.PLAYER_KILLS)));
        addCounter(data, "blocksMined", total(player, Stats.BLOCK_MINED));
        addCounter(data, "itemsCrafted", total(player, Stats.ITEM_CRAFTED));
        long distance = 0;
        for (int cm : new int[] {
                stats.getValue(Stats.CUSTOM.get(Stats.WALK_ONE_CM)), stats.getValue(Stats.CUSTOM.get(Stats.SPRINT_ONE_CM)),
                stats.getValue(Stats.CUSTOM.get(Stats.CROUCH_ONE_CM)), stats.getValue(Stats.CUSTOM.get(Stats.SWIM_ONE_CM)),
                stats.getValue(Stats.CUSTOM.get(Stats.WALK_ON_WATER_ONE_CM)),
                stats.getValue(Stats.CUSTOM.get(Stats.WALK_UNDER_WATER_ONE_CM)),
                stats.getValue(Stats.CUSTOM.get(Stats.CLIMB_ONE_CM)), stats.getValue(Stats.CUSTOM.get(Stats.FLY_ONE_CM)),
                stats.getValue(Stats.CUSTOM.get(Stats.AVIATE_ONE_CM)), stats.getValue(Stats.CUSTOM.get(Stats.BOAT_ONE_CM)),
                stats.getValue(Stats.CUSTOM.get(Stats.MINECART_ONE_CM)), stats.getValue(Stats.CUSTOM.get(Stats.HORSE_ONE_CM)),
                stats.getValue(Stats.CUSTOM.get(Stats.PIG_ONE_CM)), stats.getValue(Stats.CUSTOM.get(Stats.STRIDER_ONE_CM))}) {
            distance = saturatingAdd(distance, cm);
        }
        addCounter(data, "distanceCm", distance);
    }

    private static <T> long total(ServerPlayer player, StatType<T> type) {
        long sum = 0;
        for (T value : type.getRegistry()) {
            sum = saturatingAdd(sum, player.getStats().getValue(type, value));
        }
        return sum;
    }

    static long saturatingAdd(long sum, long value) {
        if (value <= 0) {
            return sum;
        }
        return sum > Long.MAX_VALUE - value ? Long.MAX_VALUE : sum + value;
    }

    static void addCounter(JsonObject data, String key, long value) {
        // A negative value is corrupt, so the counter stays unknown instead of becoming 0.
        if (value >= 0) {
            data.addProperty(key, value);
        }
    }

    static boolean isAtmStar(String id) {
        return STAR.matcher(id).find() && !id.contains(":recipes/");
    }

    static boolean addSkin(JsonObject data, String encoded) {
        if (encoded == null || encoded.length() > 16384) {
            return false;
        }
        try {
            String json = new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
            JsonObject skin = JsonParser.parseString(json).getAsJsonObject()
                    .getAsJsonObject("textures").getAsJsonObject("SKIN");
            Matcher match = SKIN.matcher(skin.get("url").getAsString());
            if (!match.matches()) {
                return false;
            }
            data.addProperty("skinUrl", "https://textures.minecraft.net/texture/" + match.group(1));
            return true;
        } catch (RuntimeException invalidTexture) {
            return false;
        }
    }
}
