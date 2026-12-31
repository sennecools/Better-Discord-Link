package com.betterdiscordlink.minecraft;

import com.betterdiscordlink.bridge.Bridge;
import com.betterdiscordlink.config.Config;
import com.mojang.brigadier.CommandDispatcher;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class RuntimeBridge {
    private static final Logger LOGGER = LoggerFactory.getLogger("betterdiscordlink");

    private static final OnlinePlayers ONLINE = new OnlinePlayers();

    private static MinecraftServer server;
    private static Path directory;
    private static String loader;
    private static String mcVersion;
    private static volatile Session session;
    private static volatile State state = State.STARTING;
    private static volatile String mode = Config.MODE_DISABLED;
    private static volatile Config maintenanceConfig;
    private static boolean running;

    enum State { STARTING, ACTIVE, DISABLED, FAILED }

    private RuntimeBridge() {
    }

    public static synchronized void start(MinecraftServer minecraftServer, Path configDirectory, String loaderName, String version) {
        shutdown();
        server = minecraftServer;
        directory = configDirectory;
        loader = loaderName;
        mcVersion = version;
        running = false;
        boot();
        Session current = session;
        if (current != null) {
            current.event("starting", null, "Server is starting", null, null);
        }
    }

    public static synchronized void started() {
        running = true;
        Session current = session;
        if (current != null) {
            current.event("started", null, "Server has started", null, null);
            current.running();
        }
    }

    public static synchronized void stopping() {
        running = false;
        Session current = session;
        if (current != null) {
            current.stopTimer();
            current.event("stopping", null, "Server is stopping", null, null);
        }
    }

    public static synchronized void stopped() {
        Session current = session;
        if (current != null) {
            current.event("stopped", null, "Server has stopped", null, null);
        }
        shutdown();
        ONLINE.update(List.of());
        server = null;
    }

    public static boolean admissionBlocked() {
        State current = state;
        return current == State.STARTING || current == State.FAILED;
    }

    public static Config maintenanceConfig() {
        return maintenanceConfig;
    }

    static synchronized boolean setMaintenance(boolean enabled) {
        Config current = maintenanceConfig;
        if (server == null || directory == null || current == null) {
            return false;
        }
        boolean was = current.maintenanceMode;
        try {
            current.setMaintenanceMode(directory, enabled);
        } catch (IOException | RuntimeException e) {
            LOGGER.error("Better Discord Link could not save maintenance mode ({})", e.getClass().getName());
            return false;
        }
        if (was != enabled) {
            Session currentSession = session;
            if (currentSession != null) {
                try {
                    currentSession.maintenance(enabled, current.maintenanceMessage);
                } catch (RuntimeException e) {
                    LOGGER.error("Better Discord Link could not announce maintenance mode ({})", e.getClass().getName());
                }
            }
        }
        return true;
    }

    static synchronized String reload() {
        if (server == null) {
            return "Server is not running";
        }
        shutdown();
        boot();
        Session current = session;
        if (current != null && running) {
            current.running();
        }
        return "Reloaded: " + describe();
    }

    static String describe() {
        return switch (state) {
            case ACTIVE -> mode + " mode, active";
            case DISABLED -> "disabled by config";
            case FAILED -> "failed to start, logins are blocked until fixed and reloaded";
            case STARTING -> "starting, logins are blocked";
        };
    }

    /** Takes over the server's player list after every change to it; server thread only. */
    public static void players(List<ServerPlayer> players) {
        ONLINE.update(players);
    }

    public static void join(ServerPlayer player) {
        Session current = session;
        if (current != null) {
            current.join(player);
        }
    }

    public static void leave(ServerPlayer player) {
        Session current = session;
        if (current != null) {
            current.leave(player);
        }
    }

    /** The configured in-game join line, or null to keep the vanilla one. */
    public static Component joinMessage(ServerPlayer player) {
        Session current = session;
        return current == null ? null : current.joinMessage(player);
    }

    /** The configured in-game leave line, or null to keep the vanilla one. */
    public static Component leaveMessage(ServerPlayer player) {
        Session current = session;
        return current == null ? null : current.leaveMessage(player);
    }

    public static void chat(ServerPlayer player, String text) {
        Session current = session;
        if (current != null) {
            current.chat(player, text, current.bridge().global(player.getUUID()), "chat");
        }
    }

    public static void death(ServerPlayer player, String text) {
        Session current = session;
        if (current != null) {
            current.event("death", player, text, null, null);
        }
    }

    public static boolean visibleAdvancementsOnly() {
        Session current = session;
        return current != null && current.bridge().config().visibleAdvancementsOnly;
    }

    public static void advancement(ServerPlayer player, String title, String description) {
        Session current = session;
        if (current != null) {
            String text = player.getScoreboardName() + " has made the advancement [" + title + "]";
            current.event("advancement", player, text, title, description);
        }
    }

    public static void announcement(ServerPlayer sender, String text, String kind) {
        Session current = session;
        if (current != null) {
            current.announcement(sender, text, kind);
        }
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        Commands.register(dispatcher);
    }

    public static Bridge bridge() {
        Session current = session;
        return current == null ? null : current.bridge();
    }

    static Session session() {
        return session;
    }


    private static void boot() {
        maintenanceConfig = null;
        Config config;
        try {
            config = Config.load(directory);
        } catch (IOException | RuntimeException e) {
            fail("Better Discord Link could not load " + Config.FILE_NAME + " in " + directory, e);
            return;
        }
        maintenanceConfig = config;
        if (config.disabled()) {
            mode = Config.MODE_DISABLED;
            state = State.DISABLED;
            LOGGER.info("Better Discord Link is disabled by config");
            return;
        }
        mode = config.mode;
        Session created;
        try {
            created = new Session(server, ONLINE, directory, config, loader, mcVersion);
        } catch (IOException | RuntimeException e) {
            fail("Better Discord Link failed to start in " + mode + " mode", e);
            return;
        }
        try {
            created.start();
        } catch (RuntimeException e) {
            created.close();
            fail("Better Discord Link failed to start in " + mode + " mode", e);
            return;
        }
        session = created;
        state = State.ACTIVE;
    }

    // Exception messages may echo config values such as tokens, so only the type is logged.
    private static void fail(String message, Exception e) {
        state = State.FAILED;
        LOGGER.error("{} ({}); logins are blocked until the problem is fixed and /bdl reload succeeds",
                message, e.getClass().getName());
    }

    private static void shutdown() {
        state = State.STARTING;
        maintenanceConfig = null;
        Session current = session;
        session = null;
        if (current != null) {
            try {
                current.close();
            } catch (RuntimeException e) {
                LOGGER.error("Better Discord Link failed to shut down cleanly ({})", e.getClass().getName());
            }
        }
    }
}
