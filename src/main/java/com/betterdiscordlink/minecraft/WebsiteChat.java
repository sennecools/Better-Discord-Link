package com.betterdiscordlink.minecraft;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.regex.Pattern;

public final class WebsiteChat {
    private static final System.Logger LOGGER = System.getLogger("betterdiscordlink");
    private static final Pattern RGB = Pattern.compile("#[0-9a-fA-F]{6}");
    private static final Pattern UUID_TEXT = Pattern.compile("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");
    private static final Pattern DISCORD_ID = Pattern.compile("[1-9][0-9]{0,19}");
    private static final TypeAdapter<JsonElement> JSON = new Gson().getAdapter(JsonElement.class);
    private static final CopyOnWriteArrayList<Consumer<String>> SUBSCRIBERS = new CopyOnWriteArrayList<>();

    private WebsiteChat() {
    }

    /** The listener is called on the chat thread, which every player's chat waits for, so it must not block. */
    public static AutoCloseable subscribe(Consumer<String> listener) {
        Objects.requireNonNull(listener, "listener");
        Consumer<String> subscription = listener::accept;
        SUBSCRIBERS.add(subscription);
        return () -> SUBSCRIBERS.remove(subscription);
    }

    public static String send(String id, String name, String text) {
        return send(id, name, text, null);
    }

    // Called off the server thread after Better Map has accepted the message and resolved any Discord reply ID.
    public static String send(String id, String name, String text, String contextJson) {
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
        return session.sendWebsiteChat(messageId, name, text, context(contextJson));
    }

    static JsonObject context(String json) {
        if (json == null) {
            return null;
        }
        try (JsonReader reader = new JsonReader(new StringReader(json))) {
            if (!(JSON.read(reader) instanceof JsonObject input) || reader.peek() != JsonToken.END_DOCUMENT) {
                return null;
            }
            JsonObject context = new JsonObject();
            String minecraftUuid = contextString(input, "minecraftUuid", 36);
            if (minecraftUuid != null && UUID_TEXT.matcher(minecraftUuid).matches()) {
                context.addProperty("minecraftUuid", minecraftUuid);
            }
            String rank = contextString(input, "rank", 64);
            if (rank != null) {
                context.addProperty("rank", rank);
            }
            if (input.get("reply") instanceof JsonObject reply) {
                String name = contextString(reply, "name", 80);
                String text = contextString(reply, "text", 512);
                if (name != null && text != null) {
                    JsonObject sanitized = new JsonObject();
                    sanitized.addProperty("name", name);
                    sanitized.addProperty("text", text);
                    String id = contextString(reply, "id", Integer.MAX_VALUE);
                    if (id != null) {
                        sanitized.addProperty("id", id);
                    }
                    String discordId = contextString(reply, "discordMessageId", 20);
                    if (discordId != null && DISCORD_ID.matcher(discordId).matches()) {
                        sanitized.addProperty("discordMessageId", discordId);
                    }
                    context.add("reply", sanitized);
                }
            }
            return context.isEmpty() ? null : context;
        } catch (IOException | JsonParseException | IllegalStateException e) {
            return null;
        }
    }

    private static String contextString(JsonObject data, String key, int limit) {
        if (!(data.get(key) instanceof JsonPrimitive value) || !value.isString()) {
            return null;
        }
        String text = value.getAsString();
        if (text.codePointCount(0, text.length()) > limit || text.codePoints().anyMatch(codePoint ->
                Character.isISOControl(codePoint) || Character.getType(codePoint) == Character.SURROGATE)) {
            return null;
        }
        return text;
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
