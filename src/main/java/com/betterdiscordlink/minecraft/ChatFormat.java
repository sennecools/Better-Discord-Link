package com.betterdiscordlink.minecraft;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.TextColor;

final class ChatFormat {
    static final int MAX_TEXT = 1024;
    private static final int MAX_LABEL = 64;

    private ChatFormat() {
    }

    static Component discord(JsonObject data) {
        String author = clean(string(data, "author"), MAX_LABEL);
        MutableComponent name = Component.literal(author.isEmpty() ? "Discord" : author);
        String color = string(data, "roleColor");
        TextColor roleColor = color.isEmpty() ? null : TextColor.parseColor(color).result().orElse(null);
        name.withStyle(style -> roleColor == null ? style.withColor(ChatFormatting.WHITE) : style.withColor(roleColor));
        MutableComponent line = Component.literal("[Discord] ").withStyle(ChatFormatting.BLUE).append(name)
                .append(Component.literal(": ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(clean(string(data, "text"), MAX_TEXT)).withStyle(ChatFormatting.WHITE));
        JsonElement attachments = data.get("attachments");
        if (attachments instanceof JsonArray array) {
            for (JsonElement attachment : array) {
                if (attachment instanceof JsonPrimitive primitive && primitive.isString()) {
                    line.append(Component.literal(" [" + clean(primitive.getAsString(), MAX_LABEL) + "]").withStyle(ChatFormatting.DARK_GRAY));
                }
            }
        }
        return line;
    }

    static Component remote(JsonObject data) {
        String label = clean(string(data, "sourceLabel"), MAX_LABEL);
        if (label.isEmpty()) {
            label = clean(string(data, "sourceServer"), MAX_LABEL);
        }
        return player(label.isEmpty() ? "Remote" : label, data, ChatFormatting.GOLD);
    }

    static Component global(JsonObject data) {
        return player("Global", data, ChatFormatting.DARK_AQUA);
    }

    private static Component player(String label, JsonObject data, ChatFormatting labelColor) {
        MutableComponent line = Component.literal("[" + label + "] ").withStyle(labelColor);
        String star = clean(string(data, "starIcon"), 8);
        String level = data.get("level") instanceof JsonPrimitive primitive && primitive.isNumber()
                ? Long.toString(primitive.getAsLong()) : "";
        if (!star.isEmpty() || !level.isEmpty()) {
            line.append(Component.literal(star + level + " ").withStyle(ChatFormatting.YELLOW));
        }
        String rank = clean(string(data, "rank"), MAX_LABEL);
        if (!rank.isEmpty()) {
            line.append(Component.literal("[" + rank + "] ").withStyle(ChatFormatting.AQUA));
        }
        return line.append(Component.literal(clean(string(data, "name"), MAX_LABEL)).withStyle(ChatFormatting.WHITE))
                .append(Component.literal(": ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(clean(string(data, "text"), MAX_TEXT)).withStyle(ChatFormatting.WHITE));
    }

    static String string(JsonObject data, String key) {
        JsonElement value = data == null ? null : data.get(key);
        return value instanceof JsonPrimitive primitive && primitive.isString() ? primitive.getAsString() : "";
    }

    static String clean(String text, int limit) {
        StringBuilder out = new StringBuilder(Math.min(text.length(), limit));
        for (int i = 0; i < text.length() && out.length() < limit; i++) {
            char c = text.charAt(i);
            if (c == '§') {
                i++;
            } else if (c == '\n' || c == '\t') {
                out.append(' ');
            } else if (!Character.isISOControl(c)) {
                out.append(c);
            }
        }
        return out.toString().strip();
    }
}
