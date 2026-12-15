package com.betterdiscordlink.transport.discord;

import com.betterdiscordlink.config.Config;
import com.betterdiscordlink.core.IdentitySnapshot;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

final class FakeHost implements DiscordTransport.Host {
    record Message(String type, JsonObject data) {
    }

    final Config config = new Config();
    final List<Message> received = new ArrayList<>();
    IdentitySnapshot snapshot = IdentitySnapshot.empty();
    int disconnects;
    boolean rejectState;

    @Override
    public Config config() {
        return config;
    }

    @Override
    public IdentitySnapshot snapshot() {
        return snapshot;
    }

    @Override
    public void receive(String type, JsonObject data) {
        received.add(new Message(type, data.deepCopy()));
        if (rejectState) {
            return;
        }
        if (type.equals("state.snapshot")) {
            snapshot = IdentitySnapshot.fromSnapshot(data);
        } else if (type.equals("state.delta")) {
            snapshot = snapshot.applyDelta(data);
        }
    }

    @Override
    public void disconnected() {
        disconnects++;
    }

    List<JsonObject> of(String type) {
        return received.stream().filter(m -> m.type().equals(type)).map(Message::data).toList();
    }

    JsonObject last(String type) {
        List<JsonObject> all = of(type);
        return all.isEmpty() ? null : all.get(all.size() - 1);
    }
}
