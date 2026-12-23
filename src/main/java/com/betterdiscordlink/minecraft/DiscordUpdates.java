package com.betterdiscordlink.minecraft;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import net.minecraft.network.chat.Component;

/** Parses updates to an earlier Discord message; every parser returns null when its field is malformed. */
final class DiscordUpdates {
    private static final String SNOWFLAKE = "[1-9][0-9]{0,19}";
    private static final Pattern MESSAGE_ID = Pattern.compile(SNOWFLAKE);
    private static final Pattern CUSTOM_EMOJI = Pattern.compile("<a?:[A-Za-z0-9_]{2,32}:" + SNOWFLAKE + ">");
    // Extended_Pictographic also covers code points reserved for emoji newer than the running JVM's Unicode tables.
    private static final String PICTOGRAPH = "[\\p{IsEmoji}\\p{IsExtended_Pictographic}&&[^\\p{ASCII}]]"
            + "(?:\\p{IsEmoji_Modifier}|\\x{FE0F}|[\\x{E0020}-\\x{E007E}]{1,6}\\x{E007F})?";
    private static final Pattern UNICODE_EMOJI = Pattern.compile("[0-9#*]\\x{FE0F}?\\x{20E3}"
            + "|[\\x{1F1E6}-\\x{1F1FF}]{2}"
            + "|" + PICTOGRAPH + "(?:\\x{200D}" + PICTOGRAPH + "){0,9}");

    private DiscordUpdates() {
    }

    /** Reaction emoji and their counts, paired by position in Discord's order. */
    record Reactions(List<String> emoji, List<Integer> counts) {
    }

    static String messageId(JsonObject data) {
        String id = ChatFormat.string(data, "discordMessageId");
        return MESSAGE_ID.matcher(id).matches() ? id : null;
    }

    static Component edit(JsonObject data) {
        return data.get("newContent") instanceof JsonPrimitive content && content.isString()
                ? ChatFormat.discordBody(content.getAsString()) : null;
    }

    static Reactions reactions(JsonObject data) {
        if (!(data.get("reactions") instanceof JsonArray entries)) {
            return null;
        }
        List<String> emoji = new ArrayList<>(entries.size());
        List<Integer> counts = new ArrayList<>(entries.size());
        for (JsonElement entry : entries) {
            if (!(entry instanceof JsonObject reaction)) {
                return null;
            }
            String symbol = ChatFormat.string(reaction, "emoji");
            int count = count(reaction.get("count"));
            if (count < 1 || !UNICODE_EMOJI.matcher(symbol).matches() && !CUSTOM_EMOJI.matcher(symbol).matches()) {
                return null;
            }
            emoji.add(symbol);
            counts.add(count);
        }
        return new Reactions(List.copyOf(emoji), List.copyOf(counts));
    }

    private static int count(JsonElement value) {
        if (!(value instanceof JsonPrimitive number) || !number.isNumber()) {
            return 0;
        }
        try {
            return Integer.parseInt(number.getAsString());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
