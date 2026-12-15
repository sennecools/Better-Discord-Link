package com.betterdiscordlink.transport.hub;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

record Envelope(int v, String type, String id, String origin, String session, long seq, long ts, JsonObject data) {
    static final int VERSION = 1;
    static final int MAX_FRAME_BYTES = 262_144;
    static final String HUB_ORIGIN = "hub";

    private static final Gson GSON = new GsonBuilder().serializeNulls().disableHtmlEscaping().create();

    Envelope {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(data, "data");
    }

    static Envelope parse(String text) throws ProtocolException {
        if (oversized(text)) {
            throw new ProtocolException("FRAME_TOO_LARGE", "frame exceeds " + MAX_FRAME_BYTES + " bytes", null);
        }
        JsonObject root = parseStrict(text);
        String refId = root.get("id") instanceof JsonPrimitive p && p.isString() ? p.getAsString() : null;
        long version = requireInteger(root, "v", refId);
        if (version != VERSION) {
            throw new ProtocolException("UNSUPPORTED_VERSION", "unsupported protocol version " + version, refId);
        }
        String type = requireString(root, "type", refId);
        String id = requireString(root, "id", refId);
        if (type.isEmpty() || id.isEmpty()) {
            throw invalid("type and id must be non-empty", refId);
        }
        String origin = requireString(root, "origin", refId);
        String session = requireString(root, "session", refId);
        long seq = requireInteger(root, "seq", refId);
        if (seq < 1) {
            throw invalid("seq must be >= 1", refId);
        }
        long ts = requireInteger(root, "ts", refId);
        if (ts < 0) {
            throw invalid("ts must be >= 0", refId);
        }
        if (!(root.get("data") instanceof JsonObject data)) {
            throw invalid("data must be an object", refId);
        }
        return new Envelope(VERSION, type, id, origin, session, seq, ts, data);
    }

    String toJson() {
        JsonObject out = new JsonObject();
        out.addProperty("v", v);
        out.addProperty("type", type);
        out.addProperty("id", id);
        out.addProperty("origin", origin);
        out.addProperty("session", session);
        out.addProperty("seq", seq);
        out.addProperty("ts", ts);
        out.add("data", data);
        return GSON.toJson(out);
    }

    static boolean oversized(CharSequence text) {
        // UTF-8 never encodes a UTF-16 char in fewer bytes, so the char count is a cheap lower bound.
        return text.length() > MAX_FRAME_BYTES
                || text.toString().getBytes(StandardCharsets.UTF_8).length > MAX_FRAME_BYTES;
    }

    private static JsonObject parseStrict(String text) throws ProtocolException {
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            JsonElement element = GSON.getAdapter(JsonElement.class).read(reader);
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw invalid("trailing data after JSON value", null);
            }
            if (!(element instanceof JsonObject object)) {
                throw invalid("frame must be a JSON object", null);
            }
            return object;
        } catch (IOException | JsonParseException | IllegalStateException e) {
            throw invalid("malformed JSON", null);
        }
    }

    private static String requireString(JsonObject root, String name, String refId) throws ProtocolException {
        if (root.get(name) instanceof JsonPrimitive p && p.isString()) {
            return p.getAsString();
        }
        throw invalid(name + " must be a string", refId);
    }

    private static long requireInteger(JsonObject root, String name, String refId) throws ProtocolException {
        if (root.get(name) instanceof JsonPrimitive p && p.isNumber()) {
            try {
                return p.getAsBigDecimal().longValueExact();
            } catch (ArithmeticException | NumberFormatException e) {
                throw invalid(name + " must be an integer", refId);
            }
        }
        throw invalid(name + " must be an integer", refId);
    }

    private static ProtocolException invalid(String message, String refId) {
        return new ProtocolException("INVALID_ENVELOPE", message, refId);
    }

    static final class ProtocolException extends Exception {
        private static final long serialVersionUID = 1L;
        private final String code;
        private final String refId;

        ProtocolException(String code, String message, String refId) {
            super(message);
            this.code = code;
            this.refId = refId;
        }

        String code() {
            return code;
        }

        String refId() {
            return refId;
        }
    }
}
