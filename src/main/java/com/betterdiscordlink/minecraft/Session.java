package com.betterdiscordlink.minecraft;

import com.betterdiscordlink.bridge.Bridge;
import com.betterdiscordlink.config.Config;
import com.betterdiscordlink.console.ConsoleRelay;
import com.betterdiscordlink.integration.Integrations;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class Session implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger("betterdiscordlink");
    private static final long STATUS_PERIOD_SECONDS = 60;

    private final MinecraftServer server;
    private final Bridge bridge;
    private final Integrations integrations;
    private final ConsoleRelay console;
    private ScheduledExecutorService scheduler;
    private volatile boolean closed;

    Session(MinecraftServer server, Path directory, Config config, String loader, String mcVersion) throws IOException {
        this.server = server;
        Bridge created = new Bridge(directory, config, mcVersion, loader, this::inbound);
        Integrations integrationsCreated = null;
        ConsoleRelay consoleCreated = null;
        try {
            integrationsCreated = new Integrations(server, created, directory);
            consoleCreated = config.console ? new ConsoleRelay(created) : null;
        } catch (IOException | RuntimeException e) {
            if (integrationsCreated != null) {
                integrationsCreated.close();
            }
            created.close();
            throw e;
        }
        this.bridge = created;
        this.integrations = integrationsCreated;
        this.console = consoleCreated;
    }

    Bridge bridge() {
        return bridge;
    }

    void start() {
        bridge.start();
        if (console != null) {
            console.start();
        }
    }

    void running() {
        integrations.reconcile();
        status(null);
        if (scheduler == null) {
            scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "BetterDiscordLink-Status");
                thread.setDaemon(true);
                return thread;
            });
            scheduler.scheduleAtFixedRate(() -> onServerThread(() -> status(null)),
                    STATUS_PERIOD_SECONDS, STATUS_PERIOD_SECONDS, TimeUnit.SECONDS);
        }
    }

    void stopTimer() {
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
    }

    void event(String event, ServerPlayer player, String text, String title, String description) {
        JsonObject data = new JsonObject();
        data.addProperty("event", event);
        data.addProperty("bootId", bridge.bootId());
        if (player != null) {
            data.addProperty("uuid", player.getUUID().toString());
            data.addProperty("name", player.getScoreboardName());
        }
        data.addProperty("text", text);
        if (title != null) {
            data.addProperty("advancementTitle", title);
        }
        if (description != null) {
            data.addProperty("advancementDesc", description);
        }
        bridge.send("server.event", data);
    }

    void join(ServerPlayer player) {
        integrations.reconcile();
        event("join", player, player.getScoreboardName() + " joined the server", null, null);
        status(null);
    }

    void leave(ServerPlayer player) {
        event("leave", player, player.getScoreboardName() + " left the server", null, null);
        status(player);
    }

    boolean chat(ServerPlayer player, String text, boolean global, String kind) {
        JsonObject data = chatPayload(player, text, global && bridge.globalEnabled(), kind);
        if (data == null) {
            return false;
        }
        if (player != null) {
            integrations.decorate(player, data);
        }
        return bridge.send("chat.minecraft", data);
    }

    static JsonObject chatPayload(ServerPlayer player, String text, boolean global, String kind) {
        if (text == null || text.isBlank()) {
            return null;
        }
        if (text.codePointCount(0, text.length()) > 4096) {
            text = text.substring(0, text.offsetByCodePoints(0, 4096));
        }
        JsonObject data = new JsonObject();
        data.addProperty("uuid", player == null ? "00000000-0000-0000-0000-000000000000" : player.getUUID().toString());
        data.addProperty("name", player == null ? "Server" : player.getScoreboardName());
        data.addProperty("displayName", player == null ? "Server" : player.getDisplayName().getString());
        data.addProperty("text", text);
        data.addProperty("global", global);
        data.addProperty("kind", kind);
        return data;
    }

    void announcement(ServerPlayer sender, String text, String kind) {
        chat(sender, text, sender == null || bridge.global(sender.getUUID()), kind);
    }

    private void status(ServerPlayer leaving) {
        List<String> names = server.getPlayerList().getPlayers().stream()
                .filter(player -> player != leaving)
                .map(player -> player.getScoreboardName())
                .toList();
        bridge.send("server.status", ServerStatus.payload(names, server.getMaxPlayers(),
                server.getAverageTickTimeNanos(), server.tickRateManager().tickrate()));
    }

    private void inbound(String type, JsonObject data) {
        if (!closed) {
            onServerThread(() -> handle(type, data));
        }
    }

    private void onServerThread(Runnable task) {
        server.execute(() -> {
            if (!closed && server.isSameThread()) {
                try {
                    task.run();
                } catch (RuntimeException e) {
                    LOGGER.error("Better Discord Link task failed", e);
                }
            }
        });
    }

    private void handle(String type, JsonObject data) {
        switch (type) {
            case "chat.discord" -> server.getPlayerList().broadcastSystemMessage(ChatFormat.discord(data), false);
            case "chat.remote" -> {
                Component line = ChatFormat.remote(data);
                for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                    if (bridge.global(player.getUUID())) {
                        player.sendSystemMessage(line);
                    }
                }
                server.sendSystemMessage(line);
            }
            case "identity.changed" -> integrations.reconcile();
            default -> LOGGER.debug("Ignoring inbound Better Discord Link message {}", type);
        }
    }

    @Override
    public void close() {
        closed = true;
        stopTimer();
        try {
            if (console != null) {
                console.close();
            }
        } finally {
            try {
                integrations.close();
            } finally {
                bridge.close();
            }
        }
    }
}
