package com.betterdiscordlink.bridge;

import com.google.gson.JsonObject;

public interface Transport extends AutoCloseable {
    void start();

    boolean send(String type, JsonObject data);

    boolean connected();

    @Override
    void close();
}
