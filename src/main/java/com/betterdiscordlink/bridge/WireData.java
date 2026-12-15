package com.betterdiscordlink.bridge;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

final class WireData {
    private WireData() {
    }

    static String string(JsonObject data, String key) {
        JsonElement element = data == null ? null : data.get(key);
        if (element instanceof JsonPrimitive primitive && primitive.isString()) {
            return primitive.getAsString();
        }
        return null;
    }

    static long requireLong(JsonObject data, String key) {
        JsonElement element = data == null ? null : data.get(key);
        if (element instanceof JsonPrimitive primitive && primitive.isNumber()) {
            try {
                return primitive.getAsBigDecimal().longValueExact();
            } catch (ArithmeticException | NumberFormatException ignored) {
                // falls through to the uniform error below
            }
        }
        throw new IllegalArgumentException(key + " must be an integer");
    }

    static long optionalLong(JsonObject data, String key, long fallback) {
        return data != null && data.has(key) && !data.get(key).isJsonNull() ? requireLong(data, key) : fallback;
    }

    static boolean optionalBoolean(JsonObject data, String key, boolean fallback) {
        JsonElement element = data == null ? null : data.get(key);
        if (element instanceof JsonPrimitive primitive && primitive.isBoolean()) {
            return primitive.getAsBoolean();
        }
        return fallback;
    }
}
