package com.betterdiscordlink.integration;

import com.betterdiscordlink.bridge.Bridge;
import com.betterdiscordlink.core.GrantLedger;
import com.betterdiscordlink.core.RoleReconciler;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Path;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;

/** Optional Better Leveling, FTB Ranks and LuckPerms support, resolved reflectively once per server session. */
public final class Integrations implements AutoCloseable {
    static final String LEDGER_FILE = "grants.json";

    private final MinecraftServer server;
    private final Bridge bridge;
    private final Hooks hooks;
    private final RoleReconciler reconciler;
    private volatile boolean closed;

    public Integrations(MinecraftServer server, Bridge bridge, Path directory) throws IOException {
        this.server = server;
        this.bridge = bridge;
        GrantLedger ledger = new GrantLedger(directory.resolve(LEDGER_FILE));
        this.hooks = Hooks.load(Reflect.Classes.of(Integrations.class.getClassLoader()), server,
                server::isSameThread, uuid -> {
                    PlayerList players = server.getPlayerList();
                    ServerPlayer online = players == null ? null : players.getPlayer(uuid);
                    return online == null ? null : online.getGameProfile();
                });
        this.reconciler = new RoleReconciler(ledger, hooks, bridge::send);
    }

    /** Reconciles provider grants against the current identity snapshot; always runs on the server thread. */
    public void reconcile() {
        if (closed) {
            return;
        }
        if (!server.isSameThread()) {
            server.execute(this::reconcile);
            return;
        }
        reconciler.reconcile(bridge.snapshot(), bridge.config().roleMappings);
    }

    /** Adds starIcon, level and rank to an outbound chat payload when the providing mods are installed. */
    public void decorate(ServerPlayer player, JsonObject data) {
        hooks.decorate(player.getUUID(), player, data);
    }

    @Override
    public void close() {
        closed = true;
        try {
            reconciler.close();
        } finally {
            hooks.close();
        }
    }
}
