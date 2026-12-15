package com.betterdiscordlink.minecraft;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ServerStatusTest {
    @Test
    void reportsPlayersAndRoundedTiming() {
        JsonObject data = ServerStatus.payload(List.of("senne1009", "Steve"), 69, 10_240_000, 20.0f);
        assertEquals(2, data.get("online").getAsInt());
        assertEquals(69, data.get("max").getAsInt());
        assertEquals("Steve", data.getAsJsonArray("players").get(1).getAsString());
        assertEquals(20.0, data.get("tps").getAsDouble());
        assertEquals(10.2, data.get("mspt").getAsDouble());
    }

    @Test
    void capsTpsByLagAndHandlesIdleServer() {
        assertEquals(10.0, ServerStatus.payload(List.of(), 10, 100_000_000, 20.0).get("tps").getAsDouble());
        JsonObject idle = ServerStatus.payload(List.of(), 10, 0, 20.0);
        assertEquals(20.0, idle.get("tps").getAsDouble());
        assertEquals(0, idle.get("online").getAsInt());
    }
}
