package com.betterdiscordlink.transport.discord;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

final class Json {
    private Json() {
    }

    static String str(JsonObject object, String key) {
        JsonElement value = object == null ? null : object.get(key);
        return value instanceof JsonPrimitive primitive && (primitive.isString() || primitive.isNumber())
                ? primitive.getAsString() : null;
    }

    static JsonObject obj(JsonObject object, String key) {
        JsonElement value = object == null ? null : object.get(key);
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : null;
    }

    static JsonArray arr(JsonObject object, String key) {
        JsonElement value = object == null ? null : object.get(key);
        return value != null && value.isJsonArray() ? value.getAsJsonArray() : new JsonArray();
    }

    static long num(JsonObject object, String key, long fallback) {
        JsonElement value = object == null ? null : object.get(key);
        if (value instanceof JsonPrimitive primitive && primitive.isNumber()) {
            try {
                return primitive.getAsBigDecimal().longValue();
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    static double dbl(JsonObject object, String key, double fallback) {
        JsonElement value = object == null ? null : object.get(key);
        return value instanceof JsonPrimitive primitive && primitive.isNumber() ? primitive.getAsDouble() : fallback;
    }

    static boolean bool(JsonObject object, String key) {
        JsonElement value = object == null ? null : object.get(key);
        return value instanceof JsonPrimitive primitive && primitive.isBoolean() && primitive.getAsBoolean();
    }

    static List<String> strings(JsonArray array) {
        List<String> out = new ArrayList<>();
        for (JsonElement element : array) {
            if (element instanceof JsonPrimitive primitive && (primitive.isString() || primitive.isNumber())) {
                out.add(primitive.getAsString());
            }
        }
        return out;
    }

    static JsonArray array(Collection<String> values) {
        JsonArray out = new JsonArray();
        values.stream().sorted().forEach(out::add);
        return out;
    }
}
