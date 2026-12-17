package com.betterdiscordlink.minecraft;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.regex.Pattern;

public final class WebsiteChat {
    private static final System.Logger LOGGER = System.getLogger("betterdiscordlink");
    private static final Pattern RGB = Pattern.compile("#[0-9a-fA-F]{6}");
    private static final CopyOnWriteArrayList<Consumer<String>> SUBSCRIBERS = new CopyOnWriteArrayList<>();

    private WebsiteChat() {
    }

    public static AutoCloseable subscribe(Consumer<String> listener) {
        Objects.requireNonNull(listener, "listener");
        Consumer<String> subscription = listener::accept;
        SUBSCRIBERS.add(subscription);
        return () -> SUBSCRIBERS.remove(subscription);
    }

    // Called off the server thread after Better Map has accepted the Minecraft message.
    public static String send(String id, String name, String text) {
        UUID messageId;
        try {
            messageId = UUID.fromString(Objects.requireNonNullElse(id, ""));
        } catch (IllegalArgumentException e) {
            return "rejected";
        }
        name = ChatFormat.clean(Objects.requireNonNullElse(name, ""), 64);
        text = ChatFormat.clean(Objects.requireNonNullElse(text, ""), ChatFormat.MAX_TEXT);
        if (!messageId.toString().equalsIgnoreCase(id) || name.isBlank() || text.isBlank()) {
            return "rejected";
        }
        Session session = RuntimeBridge.session();
        if (session == null) {
            return "game_only";
        }
        return session.sendWebsiteChat(messageId, name, text);
    }

    static void publishDiscord(JsonObject data, String serverId) {
        if (SUBSCRIBERS.isEmpty()) {
            return;
        }
        String json = discordEvent(data, serverId).toString();
        for (Consumer<String> subscription : SUBSCRIBERS) {
            try {
                subscription.accept(json);
            } catch (RuntimeException e) {
                LOGGER.log(System.Logger.Level.WARNING, "Website chat subscriber failed", e);
            }
        }
    }

    static JsonObject discordEvent(JsonObject data, String serverId) {
        String author = label(data, "author");
        String messageId = ChatFormat.string(data, "messageId");
        JsonObject event = new JsonObject();
        event.addProperty("id", messageId.isEmpty() ? UUID.randomUUID().toString() : messageId);
        event.addProperty("at", System.currentTimeMillis());
        event.addProperty("source", "discord");
        event.addProperty("name", author.isEmpty() ? "Discord" : author);
        event.addProperty("authorId", ChatFormat.string(data, "discordId"));
        event.addProperty("text", discordText(data));
        String roleName = label(data, "roleName");
        if (!roleName.isEmpty()) {
            event.addProperty("roleName", roleName);
        }
        String color = ChatFormat.string(data, "roleColor");
        if (RGB.matcher(color).matches()) {
            event.addProperty("color", color.toUpperCase(Locale.ROOT));
        }
        String replyAuthor = label(data, "replyToAuthor");
        String replyText = ChatFormat.clean(ChatFormat.string(data, "replyToText"), 256);
        if (!replyAuthor.isEmpty() || !replyText.isEmpty()) {
            JsonObject reply = new JsonObject();
            reply.addProperty("serverId", serverId);
            reply.addProperty("name", replyAuthor.isEmpty() ? "Discord" : replyAuthor);
            reply.addProperty("text", replyText.isEmpty() ? "(attachment)" : replyText);
            String replyId = ChatFormat.string(data, "replyToId");
            if (!replyId.isEmpty()) {
                reply.addProperty("id", replyId);
            }
            event.add("reply", reply);
        }
        return event;
    }

    private static String discordText(JsonObject data) {
        StringBuilder text = new StringBuilder(ChatFormat.clean(ChatFormat.string(data, "text"), ChatFormat.MAX_TEXT));
        if (data.get("attachments") instanceof JsonArray attachments) {
            for (JsonElement attachment : attachments) {
                if (attachment instanceof JsonPrimitive name && name.isString()) {
                    if (!text.isEmpty()) {
                        text.append(' ');
                    }
                    text.append('[').append(ChatFormat.clean(name.getAsString(), 64)).append(']');
                }
            }
        }
        return text.toString();
    }

    private static String label(JsonObject data, String key) {
        return ChatFormat.clean(ChatFormat.string(data, key), 64);
    }
}
