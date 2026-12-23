package com.betterdiscordlink.minecraft;

import com.betterdiscordlink.bridge.Bridge;
import com.betterdiscordlink.config.Config;
import com.betterdiscordlink.console.ConsoleRelay;
import com.betterdiscordlink.core.RemoteCommandPolicy;
import com.betterdiscordlink.integration.Integrations;
import com.betterdiscordlink.integration.VanishAdapter;
import com.betterdiscordlink.transport.discord.DiscordTransport;
import com.betterdiscordlink.transport.hub.HubTransport;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.thread.BlockableEventLoop;
import net.minecraft.world.entity.player.ChatVisiblity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class Session implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger("betterdiscordlink");
    private static final long STATUS_PERIOD_SECONDS = 60;
    private static final int WEBSITE_SEND_TIMEOUT_SECONDS = 5;
    private static final int MAX_EVENT_TEXT = 256;

    private final MinecraftServer server;
    private final Bridge bridge;
    private final Integrations integrations;
    private final ConsoleRelay console;
    private final VanishAdapter vanish;
    private final BetterUiChat betterUi = BetterUiChat.load();
    private ScheduledExecutorService scheduler;
    private volatile boolean closed;

    Session(MinecraftServer server, Path directory, Config config, String loader, String mcVersion) throws IOException {
        this.server = server;
        this.vanish = VanishAdapter.load(config.hiddenPlayers);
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

    String sendWebsiteChat(UUID id, String name, String text, JsonObject context) {
        if (closed || bridge.config().disabled()) {
            return "game_only";
        }
        if (server.isSameThread()) {
            return "partial";
        }
        try {
            if (bridge.config().hub()) {
                return HubTransport.sendWebsite(bridge, id, name, text, context);
            }
            return DiscordTransport.sendWebsite(bridge, id, name, text).get(WEBSITE_SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "ambiguous";
        } catch (ExecutionException | TimeoutException e) {
            return "ambiguous";
        }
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
        if (player != null && hidden(player)) {
            return;
        }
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
        event("join", player, discordLine(player, bridge.config().joinLeaveMessages.discordJoin, "joined"), null, null);
        status(null);
    }

    void leave(ServerPlayer player) {
        event("leave", player, discordLine(player, bridge.config().joinLeaveMessages.discordLeave, "left"), null, null);
        status(player);
    }

    Component joinMessage(ServerPlayer player) {
        return gameLine(player, bridge.config().joinLeaveMessages.join);
    }

    Component leaveMessage(ServerPlayer player) {
        return gameLine(player, bridge.config().joinLeaveMessages.leave);
    }

    // Vanish mods recognise the vanilla line, so a hidden player keeps it.
    private Component gameLine(ServerPlayer player, String format) {
        return bridge.config().joinLeaveMessages.enabled && !hidden(player) ? joinLeaveLine(player, format) : null;
    }

    private String discordLine(ServerPlayer player, String format, String verb) {
        return bridge.config().joinLeaveMessages.enabled
                ? ChatFormat.clean(joinLeaveLine(player, format).getString(), MAX_EVENT_TEXT)
                : player.getScoreboardName() + " " + verb + " the server";
    }

    private Component joinLeaveLine(ServerPlayer player, String format) {
        JsonObject data = new JsonObject();
        integrations.decorate(player, data);
        return joinLeaveLine(format, player.getScoreboardName(), bridge.config().label(), ChatFormat.string(data, "rank"));
    }

    static Component joinLeaveLine(String format, String name, String serverLabel, String rank) {
        Component label = ChatFormat.rank(rank);
        return StyledText.render(format, Map.of("player", Component.literal(name), "server", Component.literal(serverLabel),
                "rank", label == null ? Component.empty() : label));
    }

    /** Relays a typed message; shown is the text that the players on this server get to see. */
    void chat(ServerPlayer player, String text, String shown) {
        chat(player, text, bridge.global(player.getUUID()), "chat", shown);
    }

    boolean chat(ServerPlayer player, String text, boolean global, String kind) {
        return chat(player, text, global, kind, text);
    }

    private boolean chat(ServerPlayer player, String text, boolean global, String kind, String shown) {
        boolean enabled = global && bridge.globalEnabled();
        if (!enabled) {
            return false;
        }
        JsonObject data = chatPayload(player, text, true, kind);
        if (data == null) {
            return false;
        }
        if (player != null) {
            integrations.decorate(player, data);
        }
        if (!bridge.send("chat.minecraft", data)) {
            return false;
        }
        if (showsTypedText(kind, text, shown)) {
            nameLocalChat(player, data);
        }
        return true;
    }

    // Any other line would leave its name for a later chat line with the same text, or give away what was typed.
    static boolean showsTypedText(String kind, String text, String shown) {
        return kind.equals("chat") && text.equals(shown);
    }

    // The same rule as vanilla, which also filters for everyone else when the sender has filtering enabled.
    static boolean seesTypedText(ServerPlayer sender, ServerPlayer reader) {
        return reader.getChatVisibility() == ChatVisiblity.FULL && !sender.shouldFilterMessageTo(reader);
    }

    private void nameLocalChat(ServerPlayer sender, JsonObject data) {
        if (!server.isSameThread()) {
            onServerThread(() -> nameLocalChat(sender, data));
            return;
        }
        String localMessageId = ChatFormat.string(data, "localMessageId");
        String senderName = ChatFormat.string(data, "name");
        String text = ChatFormat.string(data, "text");
        Set<UUID> readers = new HashSet<>();
        forGlobalPlayers(player -> {
            if (seesTypedText(sender, player)) {
                readers.add(player.getUUID());
            }
        });
        afterBroadcast(() -> forGlobalPlayers(player -> {
            if (readers.contains(player.getUUID()) && seesTypedText(sender, player)) {
                betterUi.sendLocalChat(player, localMessageId, senderName, text);
            }
        }));
    }

    static JsonObject chatPayload(ServerPlayer player, String text, boolean global, String kind) {
        if (text == null || text.isBlank()) {
            return null;
        }
        if (text.codePointCount(0, text.length()) > 4096) {
            text = text.substring(0, text.offsetByCodePoints(0, 4096));
        }
        JsonObject data = new JsonObject();
        data.addProperty("localMessageId", UUID.randomUUID().toString());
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

    void maintenance(boolean enabled, String message) {
        String detail = enabled
                ? "Maintenance mode enabled: " + (message == null || message.isBlank()
                        ? "Server is currently in maintenance mode. Please check Discord for updates!" : message)
                : "Maintenance mode disabled; the server is open again.";
        event("maintenance", null, detail, null, null);
    }

    boolean hidden(ServerPlayer player) {
        return vanish.hidden(player.getUUID(), player);
    }

    private void status(ServerPlayer leaving) {
        List<String> names = server.getPlayerList().getPlayers().stream()
                .filter(player -> player != leaving && !hidden(player))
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
        server.execute(guarded(task));
    }

    private void afterBroadcast(Runnable task) {
        afterBroadcast(server, server.getTickCount(), guarded(task));
    }

    // NeoForge fires its chat event before it queues the broadcast, so only a task queued by a queued task runs later.
    static void afterBroadcast(BlockableEventLoop<TickTask> queue, int tick, Runnable task) {
        enqueue(queue, tick, () -> enqueue(queue, tick, task));
    }

    // Unlike execute, this never runs the task immediately on the server thread.
    private static void enqueue(BlockableEventLoop<TickTask> queue, int tick, Runnable task) {
        //? if >=1.21.2 {
        /*queue.schedule(new TickTask(tick, task));*/
        //?} else {
        queue.tell(new TickTask(tick, task));
        //?}
    }

    private Runnable guarded(Runnable task) {
        return () -> {
            if (!closed && server.isSameThread()) {
                try {
                    task.run();
                } catch (RuntimeException e) {
                    LOGGER.error("Better Discord Link task failed", e);
                }
            }
        };
    }

    private void handle(String type, JsonObject data) {
        switch (type) {
            case "chat.discord" -> {
                if (!bridge.globalEnabled()) {
                    return;
                }
                WebsiteChat.publishDiscord(data, bridge.config().serverId);
                String messageId = DiscordUpdates.messageId(data);
                var chat = ChatFormat.discordLine(data);
                forGlobalPlayers(player -> {
                    if (!betterUi.sendChat(player, messageId, chat.line(), chat.bodyIndex())) {
                        player.sendSystemMessage(chat.line());
                    }
                });
                server.sendSystemMessage(chat.line());
            }
            case "chat.edit" -> {
                String messageId = DiscordUpdates.messageId(data);
                Component content = DiscordUpdates.edit(data);
                if (messageId != null && content != null) {
                    forGlobalPlayers(player -> betterUi.sendEdit(player, messageId, content));
                }
            }
            case "chat.reactions" -> {
                String messageId = DiscordUpdates.messageId(data);
                DiscordUpdates.Reactions reactions = DiscordUpdates.reactions(data);
                if (messageId != null && reactions != null) {
                    forGlobalPlayers(player ->
                            betterUi.sendReactions(player, messageId, reactions.emoji(), reactions.counts()));
                }
            }
            case "chat.linked" -> {
                String localMessageId = ChatFormat.string(data, "localMessageId");
                String messageId = DiscordUpdates.messageId(data);
                if (messageId != null) {
                    // Waits as long as the line's name does, so a fast link cannot overtake it.
                    afterBroadcast(() -> forGlobalPlayers(player ->
                            betterUi.sendLink(player, localMessageId, messageId)));
                }
            }
            case "chat.remote" -> {
                Component line = ChatFormat.remote(data);
                forGlobalPlayers(player -> player.sendSystemMessage(line));
                server.sendSystemMessage(line);
            }
            case "identity.changed" -> integrations.reconcile();
            case "server.command" -> remoteCommand(data);
            default -> LOGGER.debug("Ignoring inbound Better Discord Link message {}", type);
        }
    }

    private void forGlobalPlayers(Consumer<ServerPlayer> action) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (bridge.global(player.getUUID())) {
                action.accept(player);
            }
        }
    }

    private void remoteCommand(JsonObject data) {
        String actor = ChatFormat.clean(ChatFormat.string(data, "actor"), 64);
        Config.RemoteCommands settings = bridge.config().remoteCommands;
        RemoteCommandPolicy.Verdict verdict = RemoteCommandPolicy.check(settings.enabled, settings.allowedPrefixes,
                ChatFormat.string(data, "command"));
        JsonObject result = new JsonObject();
        result.addProperty("refId", ChatFormat.string(data, "refId"));
        if (!verdict.allowed()) {
            LOGGER.warn("Rejected remote command from {}: {}", actor.isEmpty() ? "hub" : actor, verdict.error());
            result.addProperty("ok", false);
            result.addProperty("output", "");
            result.addProperty("error", verdict.error());
        } else {
            LOGGER.info("Running remote command from {}: /{}", actor.isEmpty() ? "hub" : actor, verdict.command());
            List<String> lines = new ArrayList<>();
            AtomicBoolean succeeded = new AtomicBoolean();
            CommandSourceStack source = server.createCommandSourceStack()
                    .withSource(new Capture(lines))
                    .withCallback((success, value) -> succeeded.compareAndSet(false, success));
            server.getCommands().performPrefixedCommand(source, verdict.command());
            result.addProperty("ok", succeeded.get());
            result.addProperty("output", RemoteCommandPolicy.output(lines));
            result.add("error", JsonNull.INSTANCE);
        }
        bridge.send("server.command.result", result);
    }

    private record Capture(List<String> lines) implements CommandSource {
        @Override
        public void sendSystemMessage(Component message) {
            lines.add(message.getString());
        }

        @Override
        public boolean acceptsSuccess() {
            return true;
        }

        @Override
        public boolean acceptsFailure() {
            return true;
        }

        @Override
        public boolean shouldInformAdmins() {
            return false;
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
