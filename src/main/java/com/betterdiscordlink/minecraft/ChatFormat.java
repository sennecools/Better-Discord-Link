package com.betterdiscordlink.minecraft;

import com.betterdiscordlink.core.RankText;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;

final class ChatFormat {
    static final int MAX_TEXT = 1024;
    private static final int MAX_LABEL = 64;
    private static final int MAX_REPLY = 256;
    private static final int MAX_SNIPPET = 48;
    private static final String ELLIPSIS = "...";

    private ChatFormat() {
    }

    static Component discord(JsonObject data) {
        String author = clean(string(data, "author"), MAX_LABEL);
        MutableComponent name = Component.literal(author.isEmpty() ? "Discord" : author);
        String color = string(data, "roleColor");
        TextColor roleColor = color.isEmpty() ? null : TextColor.parseColor(color).result().orElse(null);
        name.withStyle(style -> roleColor == null ? style.withColor(ChatFormatting.WHITE) : style.withColor(roleColor));
        MutableComponent line = Component.empty();
        Component header = replyHeader(data);
        if (header != null) {
            line.append(header).append(Component.literal("\n"));
        }
        line.append(Component.literal("[Discord] ").withStyle(ChatFormatting.BLUE)).append(name)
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

    /** Stacked reply header quoting the replied-to message with a full-text hover; null for a non-reply. */
    private static Component replyHeader(JsonObject data) {
        String author = clean(string(data, "replyToAuthor"), MAX_LABEL);
        String quoted = clean(string(data, "replyToText"), MAX_REPLY);
        if (author.isEmpty() && quoted.isEmpty()) {
            return null;
        }
        Component snippet = quoted.isEmpty()
                ? Component.literal("(attachment)").withStyle(ChatFormatting.DARK_GRAY, ChatFormatting.ITALIC)
                : Component.literal(snippet(quoted)).withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC);
        MutableComponent header = Component.literal("  \u250C\u2500 ").withStyle(ChatFormatting.DARK_GRAY)
                .append(Component.literal("Reply: ").withStyle(ChatFormatting.GRAY))
                .append(snippet);
        return header.withStyle(style -> hover(style, Component.literal(replyTooltip(data))));
    }

    private static String snippet(String quoted) {
        if (quoted.codePointCount(0, quoted.length()) <= MAX_SNIPPET) {
            return quoted;
        }
        int cut = quoted.offsetByCodePoints(0, MAX_SNIPPET - ELLIPSIS.length());
        return quoted.substring(0, cut) + ELLIPSIS;
    }

    /** Hover text for the reply header: the replied-to author and full quoted text, empty for a non-reply. */
    static String replyTooltip(JsonObject data) {
        String author = clean(string(data, "replyToAuthor"), MAX_LABEL);
        String quoted = clean(string(data, "replyToText"), MAX_REPLY);
        if (author.isEmpty()) {
            return quoted.isEmpty() ? "" : "Replying to:\n" + quoted;
        }
        return quoted.isEmpty() ? "Replying to " + author : "Replying to " + author + "\n" + quoted;
    }

    private static Style hover(Style style, Component tooltip) {
        //? if >=1.21.5 {
        /*return style.withHoverEvent(new HoverEvent.ShowText(tooltip));
        *///?} else {
        return style.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, tooltip));
        //?}
    }

    /** The text of a SHOW_TEXT hover event on this style, or null. */
    static String hoverText(Style style) {
        HoverEvent event = style.getHoverEvent();
        //? if >=1.21.5 {
        /*return event instanceof HoverEvent.ShowText show ? show.value().getString() : null;
        *///?} else {
        if (event == null || event.getAction() != HoverEvent.Action.SHOW_TEXT) {
            return null;
        }
        Component value = event.getValue(HoverEvent.Action.SHOW_TEXT);
        return value == null ? null : value.getString();
        //?}
    }

    /** "Discord: <invite>" where the invite opens in the browser when clicked. */
    static Component invite(String url) {
        MutableComponent link = Component.literal(url).withStyle(style -> openUrl(style, url)
                .withColor(ChatFormatting.AQUA).withUnderlined(true));
        link.withStyle(style -> hover(style, Component.literal("Open the Discord invite")));
        return Component.literal("Discord: ").withStyle(ChatFormatting.GRAY).append(link);
    }

    private static Style openUrl(Style style, String url) {
        //? if >=1.21.5 {
        /*return style.withClickEvent(new ClickEvent.OpenUrl(java.net.URI.create(url)));
        *///?} else {
        return style.withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, url));
        //?}
    }

    /** The URL an OPEN_URL click event on this style opens, or null. */
    static String clickUrl(Style style) {
        ClickEvent event = style.getClickEvent();
        //? if >=1.21.5 {
        /*return event instanceof ClickEvent.OpenUrl open ? open.uri().toString() : null;
        *///?} else {
        return event != null && event.getAction() == ClickEvent.Action.OPEN_URL ? event.getValue() : null;
        //?}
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
        Style prefix = Style.EMPTY.withColor(ChatFormatting.YELLOW);
        MutableComponent star = legacy(string(data, "starIcon"), prefix, 8);
        String level = data.get("level") instanceof JsonPrimitive primitive && primitive.isNumber()
                ? Long.toString(primitive.getAsLong()) : "";
        if (!star.getString().isEmpty() || !level.isEmpty()) {
            line.append(star).append(Component.literal(level + " ").withStyle(prefix));
        }
        Component rank = rank(string(data, "rank"));
        if (rank != null) {
            line.append(rank).append(Component.literal(" "));
        }
        return line.append(Component.literal(clean(string(data, "name"), MAX_LABEL)).withStyle(ChatFormatting.WHITE))
                .append(Component.literal(": ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(clean(string(data, "text"), MAX_TEXT)).withStyle(ChatFormatting.WHITE));
    }

    /** The rank as {@code [Rank]} keeping its colour codes (aqua when it has none); null when blank. */
    static Component rank(String raw) {
        Style base = Style.EMPTY.withColor(ChatFormatting.AQUA);
        MutableComponent parsed = legacy(raw, base, MAX_LABEL);
        String plain = parsed.getString().strip();
        if (plain.isEmpty()) {
            return null;
        }
        if (RankText.bracketed(plain)) {
            return parsed;
        }
        return Component.literal("[").withStyle(base).append(parsed).append(Component.literal("]").withStyle(base));
    }

    /** Parses legacy {@code &}/{@code §} colour, format and {@code &#RRGGBB} hex codes into styled siblings. */
    static MutableComponent legacy(String raw, Style base, int limit) {
        MutableComponent out = Component.empty();
        StringBuilder run = new StringBuilder();
        Style style = base;
        int visible = 0;
        for (int i = 0; i < raw.length() && visible < limit; i++) {
            char c = raw.charAt(i);
            if ((c == '&' || c == '§') && i + 1 < raw.length()) {
                Style next = code(raw, i, base, style);
                if (next != null) {
                    flush(out, run, style);
                    style = next;
                    i += codeLength(raw, i) - 1;
                    continue;
                }
            }
            if (c == '\n' || c == '\t') {
                c = ' ';
            } else if (Character.isISOControl(c)) {
                continue;
            }
            run.append(c);
            visible++;
        }
        flush(out, run, style);
        return out;
    }

    private static void flush(MutableComponent out, StringBuilder run, Style style) {
        if (!run.isEmpty()) {
            out.append(Component.literal(run.toString()).withStyle(style));
            run.setLength(0);
        }
    }

    private static int codeLength(String raw, int at) {
        return raw.charAt(at + 1) == '#' ? 8 : 2;
    }

    private static Style code(String raw, int at, Style base, Style current) {
        char key = raw.charAt(at + 1);
        if (key == '#') {
            if (at + 8 > raw.length()) {
                return null;
            }
            try {
                return current.withColor(TextColor.fromRgb(Integer.parseInt(raw.substring(at + 2, at + 8), 16)));
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if (Character.toLowerCase(key) == 'r') {
            return base;
        }
        ChatFormatting format = ChatFormatting.getByCode(Character.toLowerCase(key));
        if (format == null || format == ChatFormatting.RESET) {
            return null;
        }
        return format.isColor() ? Style.EMPTY.withColor(format) : current.applyFormat(format);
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
