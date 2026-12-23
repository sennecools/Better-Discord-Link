package com.betterdiscordlink.transport.discord;

import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class DiscordText {
    static final int LIMIT = 2000;
    private static final Pattern FORMATTING = Pattern.compile("§[0-9a-fk-orx]", Pattern.CASE_INSENSITIVE);
    private static final Pattern TOKENS = Pattern.compile("<(@!?|@&|#)(\\d{1,20})>|<a?:(\\w{1,32}):\\d{1,20}>");
    private static final String MARKDOWN = "\\*_~`|>[]#";
    private static final String FENCE = "```";

    private DiscordText() {
    }

    static String plain(String text) {
        return text == null ? "" : FORMATTING.matcher(text).replaceAll("").replaceAll("\\p{Cntrl}", " ");
    }

    static String escape(String text) {
        String source = plain(text);
        StringBuilder out = new StringBuilder(source.length() + 8);
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            if (MARKDOWN.indexOf(c) >= 0 || c == '-' && (i == 0 || source.charAt(i - 1) == '\n')) {
                out.append('\\');
            }
            out.append(c);
        }
        return out.toString();
    }

    static String clip(String text, int max) {
        if (text.length() <= max) {
            return text;
        }
        int end = max - 1;
        if (Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end) + "…";
    }

    static String render(String content, Map<String, String> users, Map<String, String> roles, Map<String, String> channels) {
        if (content == null) {
            return "";
        }
        Matcher matcher = TOKENS.matcher(content);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String replacement;
            if (matcher.group(3) != null) {
                replacement = ":" + matcher.group(3) + ":";
            } else {
                String id = matcher.group(2);
                replacement = switch (matcher.group(1)) {
                    case "@&" -> "@" + roles.getOrDefault(id, "unknown-role");
                    case "#" -> "#" + channels.getOrDefault(id, "unknown-channel");
                    default -> "@" + users.getOrDefault(id, "unknown-user");
                };
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(out);
        return out.toString().strip();
    }

    static List<String> codeBlocks(List<String> lines) {
        int budget = LIMIT - (FENCE.length() * 2 + 2);
        List<String> blocks = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String raw : lines) {
            String line = clip(raw.replace("\r", "").replace(FENCE, "`​``"), budget);
            if (current.length() > 0 && current.length() + 1 + line.length() > budget) {
                blocks.add(FENCE + "\n" + current + "\n" + FENCE);
                current.setLength(0);
            }
            if (current.length() > 0) {
                current.append('\n');
            }
            current.append(line);
        }
        if (current.length() > 0) {
            blocks.add(FENCE + "\n" + current + "\n" + FENCE);
        }
        return blocks;
    }

    static String event(JsonObject data, boolean customJoinLeave) {
        String event = Json.str(data, "event");
        String name = "**" + escape(Json.str(data, "name")) + "**";
        String text = Json.str(data, "text");
        String body = text == null || text.isBlank() ? null : escape(text);
        if (event == null) {
            return body;
        }
        return switch (event) {
            case "starting" -> "🟡 Server is starting";
            case "started" -> "🟢 Server started";
            case "stopping" -> "🟠 Server is stopping";
            case "stopped" -> "🔴 Server stopped";
            case "join" -> "📥 " + (customJoinLeave && body != null ? body : name + " joined the game");
            case "leave" -> "📤 " + (customJoinLeave && body != null ? body : name + " left the game");
            case "death" -> "💀 " + (body != null ? body : name + " died");
            case "advancement" -> advancement(name, data, body);
            case "maintenance" -> "🛠 " + (body != null ? body : "Maintenance mode changed");
            default -> body;
        };
    }

    private static String advancement(String name, JsonObject data, String body) {
        String title = Json.str(data, "advancementTitle");
        if (title == null || title.isBlank()) {
            return body == null ? null : "🏆 " + body;
        }
        String description = Json.str(data, "advancementDesc");
        String line = "🏆 " + name + " has made the advancement **" + escape(title) + "**";
        return description == null || description.isBlank() ? line : line + "\n-# " + escape(description);
    }
}
