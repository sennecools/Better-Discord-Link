package com.betterdiscordlink.minecraft;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.List;

final class ServerStatus {
    private ServerStatus() {
    }

    static JsonObject payload(List<String> players, int max, double averageTickNanos, double tickRate) {
        double mspt = averageTickNanos / 1_000_000.0;
        double tps = mspt <= 0 ? tickRate : Math.min(tickRate, 1000.0 / mspt);
        JsonArray names = new JsonArray();
        players.forEach(names::add);
        JsonObject data = new JsonObject();
        data.addProperty("online", players.size());
        data.addProperty("max", max);
        data.add("players", names);
        data.addProperty("tps", round(tps));
        data.addProperty("mspt", round(mspt));
        return data;
    }

    private static double round(double value) {
        return Math.round(value * 10.0) / 10.0;
    }
}
