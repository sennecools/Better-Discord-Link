package com.betterdiscordlink.bridge;

import com.betterdiscordlink.config.Config;
import com.betterdiscordlink.core.AdmissionPolicy;
import com.betterdiscordlink.core.ChallengePool;
import com.betterdiscordlink.core.IdentitySnapshot;
import com.betterdiscordlink.storage.StateStore;
import com.betterdiscordlink.transport.discord.DiscordTransport;
import com.betterdiscordlink.transport.hub.HubTransport;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;

public final class Bridge implements AutoCloseable {
    public static final String IDENTITY_CHANGED = "identity.changed";
    static final int DEFAULT_POOL_SIZE = 8;
    static final int MAX_POOL_SIZE = 64;
    static final int MAX_BUFFERED_DELTAS = 4096;
    static final long TICK_SECONDS = 30;
    static final long RESYNC_RETRY_MS = 30_000;
    static final long ASSEMBLY_TIMEOUT_MS = 60_000;

    private static final Logger LOGGER = LoggerFactory.getLogger("BetterDiscordLink");
    private static final String BOOT_ID = UUID.randomUUID().toString();

    private final Config config;
    private final String mcVersion;
    private final String loader;
    private final BiConsumer<String, JsonObject> inbound;
    private final Function<Bridge, Transport> transportFactory;
    private final StateStore store;
    private final Path storeFile;
    private final Path requirementFile;
    private final boolean storeBlocked;
    private final GlobalOptOuts optOuts;
    private final ChallengePool pool;
    private final AdmissionPolicy policy;

    private final Object lock = new Object();
    private final SnapshotAssembler assembler = new SnapshotAssembler();
    private final ArrayDeque<JsonObject> bufferedDeltas = new ArrayDeque<>();
    private final List<Runnable> deferred = new ArrayList<>();
    private volatile IdentitySnapshot snapshot;
    private volatile boolean hubGlobalChat = true;
    private volatile String hubInvite = "";
    private volatile Boolean hubRequirement;
    private int depth;
    private boolean identityChangeQueued;
    private boolean sessionAccepted;
    private long hubRevision = -1;
    private boolean resyncPending;
    private boolean fullResyncPending;
    private long resyncRequestedAt;
    private long lastResyncFrom = Long.MIN_VALUE;
    private int poolSize = DEFAULT_POOL_SIZE;

    private final Object lifecycle = new Object();
    private volatile Transport transport;
    private volatile boolean closed;
    private boolean started;
    private ScheduledExecutorService scheduler;

    public Bridge(Path directory, Config config, String mcVersion, String loader,
                  BiConsumer<String, JsonObject> inbound) throws IOException {
        this(directory, config, mcVersion, loader, inbound, Bridge::createTransport);
    }

    Bridge(Path directory, Config config, String mcVersion, String loader, BiConsumer<String, JsonObject> inbound,
           Function<Bridge, Transport> transportFactory) throws IOException {
        Objects.requireNonNull(directory, "directory");
        this.config = Objects.requireNonNull(config, "config");
        this.mcVersion = Objects.requireNonNull(mcVersion, "mcVersion");
        this.loader = Objects.requireNonNull(loader, "loader");
        this.inbound = Objects.requireNonNull(inbound, "inbound");
        this.transportFactory = Objects.requireNonNull(transportFactory, "transportFactory");
        this.policy = new AdmissionPolicy(config.requiredRoleIds, config.deniedRoleIds);
        Files.createDirectories(directory);
        this.optOuts = new GlobalOptOuts(directory.resolve("global-chat-optout.json"));
        if (config.disabled()) {
            this.storeFile = null;
            this.store = null;
        } else {
            Path cache = directory.resolve("cache");
            Files.createDirectories(cache);
            this.storeFile = cache.resolve(scope(config) + ".json");
            this.store = new StateStore(storeFile);
        }
        this.requirementFile = config.hub() ? storeFile.resolveSibling(scope(config) + ".requirement.json") : null;
        this.hubRequirement = loadRequirement();
        this.snapshot = store == null ? IdentitySnapshot.empty() : store.load();
        this.storeBlocked = config.discord() && !snapshot.initialized() && storeDamaged();
        if (storeBlocked) {
            LOGGER.error("Standalone identity store {} is unreadable or was quarantined; verified admission stays "
                    + "closed and no identity data is written until it is restored or removed", storeFile.getFileName());
        }
        this.pool = new ChallengePool(this::send);
    }

    static String scope(Config config) {
        if (config.hub()) {
            return "hub-" + config.serverId;
        }
        if (config.discord()) {
            return "discord-" + config.guildId;
        }
        throw new IllegalStateException("disabled mode has no identity cache");
    }

    private static Transport createTransport(Bridge bridge) {
        if (bridge.config.hub()) {
            return new HubTransport(bridge);
        }
        if (bridge.config.discord()) {
            return new DiscordTransport(bridge);
        }
        return null;
    }

    public void start() {
        synchronized (lifecycle) {
            if (started || closed) {
                return;
            }
            started = true;
            if (config.disabled()) {
                LOGGER.info("Better Discord Link is disabled");
                return;
            }
            LOGGER.info("Starting Better Discord Link bridge in {} mode", config.mode);
            Transport created = transportFactory.apply(this);
            if (created == null) {
                throw new IllegalStateException("No transport for mode " + config.mode);
            }
            transport = created;
            scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "BetterDiscordLink-bridge");
                thread.setDaemon(true);
                return thread;
            });
            scheduler.scheduleWithFixedDelay(() -> tick(System.currentTimeMillis()),
                    TICK_SECONDS, TICK_SECONDS, TimeUnit.SECONDS);
            created.start();
        }
    }

    @Override
    public void close() {
        Transport current;
        synchronized (lifecycle) {
            if (closed) {
                return;
            }
            current = transport;
            if (scheduler != null) {
                scheduler.shutdownNow();
            }
        }
        locked(() -> {
            sessionAccepted = false;
            resetSession();
            deferred.add(pool::clear);
            return null;
        });
        synchronized (lifecycle) {
            closed = true;
            transport = null;
        }
        if (current != null) {
            try {
                current.close();
            } catch (RuntimeException e) {
                LOGGER.warn("Transport failed to close cleanly: {}", e.toString());
            }
        }
    }

    public void receive(String type, JsonObject data) {
        if (closed || type == null) {
            return;
        }
        JsonObject payload = data == null ? new JsonObject() : data;
        locked(() -> {
            try {
                dispatch(type, payload, System.currentTimeMillis());
            } catch (RuntimeException e) {
                LOGGER.warn("Ignoring invalid {} message: {}", type, e.getMessage());
            }
            return null;
        });
    }

    public void disconnected() {
        locked(() -> {
            if (sessionAccepted) {
                LOGGER.info("Bridge transport disconnected; admission continues from cached revision {}",
                        snapshot.revision());
            }
            sessionAccepted = false;
            hubRevision = -1;
            resetSession();
            deferred.add(pool::clear);
            return null;
        });
    }

    public boolean send(String type, JsonObject data) {
        Transport current = transport;
        if (current == null) {
            return false;
        }
        try {
            return current.send(type, data);
        } catch (RuntimeException e) {
            LOGGER.warn("Failed to send {}: {}", type, e.toString());
            return false;
        }
    }

    public boolean connected() {
        Transport current = transport;
        return current != null && current.connected();
    }

    public boolean global(UUID player) {
        return globalEnabled() && !optOuts.contains(player);
    }

    public boolean toggle(UUID player) {
        try {
            return !optOuts.toggle(player);
        } catch (IOException e) {
            LOGGER.warn("Could not save global chat preference: {}", e.getMessage());
            return !optOuts.contains(player);
        }
    }

    public boolean globalEnabled() {
        return !config.disabled() && config.globalChat && hubGlobalChat;
    }

    public String bootId() {
        return BOOT_ID;
    }

    public String invite() {
        String invite = hubInvite;
        return invite.isEmpty() ? config.discordInvite : invite;
    }

    public long revision() {
        return snapshot.revision();
    }

    public IdentitySnapshot snapshot() {
        return snapshot;
    }

    public AdmissionPolicy.Decision admit(UUID player, String name) {
        return policy.decide(true, player, name, snapshot, required(), pool);
    }

    boolean required() {
        if (config.disabled()) {
            return false;
        }
        if (config.verificationRequired || !config.hub()) {
            return config.verificationRequired;
        }
        Boolean remote = hubRequirement;
        return remote == null || remote;
    }

    public Config config() {
        return config;
    }

    public String mcVersion() {
        return mcVersion;
    }

    public String loader() {
        return loader;
    }

    void tick(long now) {
        if (closed) {
            return;
        }
        locked(() -> {
            try {
                refresh(now);
            } catch (RuntimeException e) {
                LOGGER.warn("Bridge refresh failed: {}", e.toString());
            }
            return null;
        });
    }

    private void refresh(long now) {
        if (!sessionAccepted || !connected()) {
            return;
        }
        if (assembler.active() && now - assembler.startedAt() > ASSEMBLY_TIMEOUT_MS) {
            LOGGER.warn("Identity snapshot transfer timed out; requesting a new one");
            assembler.reset();
            requestResync(0, now);
        }
        long current = snapshot.revision();
        boolean behind = current < 0 || current < hubRevision || resyncPending;
        if (behind && (!resyncPending || now - resyncRequestedAt >= RESYNC_RETRY_MS)) {
            requestResync(current < 0 || fullResyncPending ? 0 : current, now);
        }
        int desired = poolSize;
        deferred.add(() -> pool.refill(desired));
    }

    private <T> T locked(Supplier<T> action) {
        List<Runnable> events = null;
        T result;
        synchronized (lock) {
            depth++;
            try {
                result = action.get();
            } finally {
                depth--;
                if (depth == 0 && !deferred.isEmpty()) {
                    events = new ArrayList<>(deferred);
                    deferred.clear();
                    identityChangeQueued = false;
                }
            }
        }
        if (events != null) {
            for (Runnable event : events) {
                try {
                    event.run();
                } catch (RuntimeException e) {
                    LOGGER.warn("Deferred bridge action failed: {}", e.toString());
                }
            }
        }
        return result;
    }

    private void dispatch(String type, JsonObject data, long now) {
        if ("welcome".equals(type)) {
            onWelcome(data, now);
            return;
        }
        switch (type) {
            case "pong", "ack" -> {
                return;
            }
            case "error" -> {
                LOGGER.warn("Remote error {}: {}", WireData.string(data, "code"), WireData.string(data, "message"));
                return;
            }
            default -> {
            }
        }
        if (!sessionAccepted) {
            LOGGER.debug("Ignoring {} outside an accepted session", type);
            return;
        }
        switch (type) {
            case "state.snapshot", "state.delta" -> {
                if (storeBlocked) {
                    LOGGER.error("Ignoring {} because the standalone identity store is damaged", type);
                } else if ("state.snapshot".equals(type)) {
                    onSnapshot(data, now);
                } else {
                    onDelta(data, now);
                }
            }
            case "challenge.reserved" -> deferred.add(() -> pool.accept(data));
            case "chat.discord", "chat.edit", "chat.reactions", "chat.linked", "server.command" ->
                    deferred.add(() -> inbound.accept(type, data));
            case "chat.remote" -> {
                if (globalEnabled()) {
                    deferred.add(() -> inbound.accept(type, data));
                }
            }
            default -> LOGGER.debug("Ignoring unsupported message type {}", type);
        }
    }

    private void onWelcome(JsonObject data, long now) {
        long protocol = WireData.optionalLong(data, "protocolVersion", 1);
        if (protocol != 1) {
            sessionAccepted = false;
            LOGGER.error("Remote speaks protocol version {}, expected 1; ignoring its state", protocol);
            return;
        }
        if (config.hub()) {
            String remoteId = WireData.string(data, "serverId");
            if (!config.serverId.equals(remoteId)) {
                sessionAccepted = false;
                LOGGER.error("Hub token belongs to server '{}' but serverId is '{}'; ignoring hub state until they match",
                        remoteId, config.serverId);
                return;
            }
        }
        resetSession();
        sessionAccepted = true;
        hubGlobalChat = WireData.optionalBoolean(data, "globalChatEnabled", true);
        hubInvite = httpsOrEmpty(WireData.string(data, "discordInvite"));
        poolSize = (int) Math.max(0, Math.min(MAX_POOL_SIZE,
                WireData.optionalLong(data, "challengePoolSize", DEFAULT_POOL_SIZE)));
        hubRevision = WireData.optionalLong(data, "currentRevision", -1);
        deferred.add(pool::clear);
        if (config.hub() && data.get("verificationRequired") instanceof JsonPrimitive flag && flag.isBoolean()) {
            updateRequirement(flag.getAsBoolean());
        }
        long local = snapshot.revision();
        if (local < 0 || (hubRevision >= 0 && hubRevision < local)) {
            requestResync(0, now);
        } else if (hubRevision < 0 || hubRevision > local) {
            requestResync(local, now);
        }
        int desired = poolSize;
        deferred.add(() -> pool.refill(desired));
    }

    private void onSnapshot(JsonObject data, long now) {
        JsonObject merged;
        try {
            merged = assembler.accept(data, now);
        } catch (RuntimeException e) {
            assembler.reset();
            LOGGER.warn("Discarding invalid identity snapshot chunk: {}", e.getMessage());
            requestResyncThrottled(0, now);
            return;
        }
        if (merged == null) {
            return;
        }
        long revision = WireData.requireLong(merged, "revision");
        if (!fullResyncPending && revision < snapshot.revision()) {
            LOGGER.debug("Ignoring stale identity snapshot {}", revision);
            return;
        }
        IdentitySnapshot next;
        try {
            next = IdentitySnapshot.fromSnapshot(merged);
        } catch (RuntimeException e) {
            LOGGER.warn("Discarding invalid identity snapshot: {}", e.getMessage());
            requestResyncThrottled(0, now);
            return;
        }
        resyncPending = false;
        fullResyncPending = false;
        lastResyncFrom = Long.MIN_VALUE;
        hubRevision = Math.max(hubRevision, next.revision());
        commit(next);
        List<JsonObject> replay = new ArrayList<>(bufferedDeltas);
        bufferedDeltas.clear();
        for (JsonObject delta : replay) {
            if (fullResyncPending) {
                buffer(delta);
            } else {
                applyDelta(delta, now);
            }
        }
    }

    private void onDelta(JsonObject data, long now) {
        long revision = WireData.requireLong(data, "revision");
        long previous = WireData.requireLong(data, "prevRevision");
        if (revision <= previous) {
            throw new IllegalArgumentException("revision must follow prevRevision");
        }
        hubRevision = Math.max(hubRevision, revision);
        if (fullResyncPending) {
            buffer(data);
            return;
        }
        applyDelta(data, now);
    }

    private void buffer(JsonObject delta) {
        if (bufferedDeltas.size() >= MAX_BUFFERED_DELTAS) {
            bufferedDeltas.clear();
        }
        bufferedDeltas.add(delta);
    }

    private void applyDelta(JsonObject data, long now) {
        long current = snapshot.revision();
        long revision = WireData.requireLong(data, "revision");
        long previous = WireData.requireLong(data, "prevRevision");
        if (current < 0) {
            requestResyncThrottled(0, now);
            return;
        }
        if (revision <= current) {
            return;
        }
        if (previous != current) {
            LOGGER.info("Identity revision gap ({} -> {} while at {}); resyncing", previous, revision, current);
            requestResyncThrottled(current, now);
            return;
        }
        IdentitySnapshot next;
        try {
            next = snapshot.applyDelta(data);
        } catch (RuntimeException e) {
            LOGGER.warn("Rejecting identity delta {}: {}", revision, e.getMessage());
            requestResyncThrottled(current, now);
            return;
        }
        lastResyncFrom = Long.MIN_VALUE;
        if (resyncPending && next.revision() >= hubRevision) {
            resyncPending = false;
        }
        commit(next);
    }

    private void requestResyncThrottled(long from, long now) {
        if (resyncPending && now - resyncRequestedAt < RESYNC_RETRY_MS) {
            return;
        }
        requestResync(from, now);
    }

    private void requestResync(long from, long now) {
        if (storeBlocked) {
            return;
        }
        long fromRevision = from > 0 && from == lastResyncFrom ? 0 : Math.max(0, from);
        resyncPending = true;
        fullResyncPending = fromRevision == 0;
        resyncRequestedAt = now;
        lastResyncFrom = fromRevision;
        JsonObject request = new JsonObject();
        request.addProperty("fromRevision", fromRevision);
        send("state.resync", request);
    }

    private void commit(IdentitySnapshot next) {
        if (storeBlocked) {
            throw new IllegalStateException("identity store is blocked");
        }
        snapshot = next;
        if (store != null) {
            try {
                store.save(next);
            } catch (IOException | UncheckedIOException e) {
                LOGGER.warn("Could not persist identity cache at revision {}: {}", next.revision(), e.getMessage());
            }
        }
        if (!identityChangeQueued) {
            identityChangeQueued = true;
            deferred.add(() -> inbound.accept(IDENTITY_CHANGED, new JsonObject()));
        }
    }

    private void resetSession() {
        assembler.reset();
        bufferedDeltas.clear();
        resyncPending = false;
        fullResyncPending = false;
        resyncRequestedAt = 0;
        lastResyncFrom = Long.MIN_VALUE;
    }

    private Boolean loadRequirement() {
        if (requirementFile == null || Files.notExists(requirementFile)) {
            return null;
        }
        try {
            JsonElement root = JsonParser.parseString(Files.readString(requirementFile, StandardCharsets.UTF_8));
            if (root.isJsonObject() && root.getAsJsonObject().get("verificationRequired") instanceof JsonPrimitive flag
                    && flag.isBoolean()) {
                return flag.getAsBoolean();
            }
        } catch (IOException | JsonParseException e) {
            LOGGER.warn("Hub verification requirement cache unreadable: {}", e.getMessage());
            return null;
        }
        LOGGER.warn("Hub verification requirement cache is malformed; requiring verification until the hub answers");
        return null;
    }

    private void updateRequirement(boolean required) {
        if (Boolean.valueOf(required).equals(hubRequirement)) {
            return;
        }
        hubRequirement = required;
        JsonObject root = new JsonObject();
        root.addProperty("verificationRequired", required);
        Path temp = requirementFile.resolveSibling(requirementFile.getFileName() + ".tmp");
        try {
            Files.writeString(temp, root.toString(), StandardCharsets.UTF_8);
            try {
                Files.move(temp, requirementFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, requirementFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            LOGGER.warn("Could not persist hub verification requirement: {}", e.getMessage());
        }
    }

    private boolean storeDamaged() {
        return Files.exists(storeFile) || Files.exists(storeFile.resolveSibling(storeFile.getFileName() + ".corrupt"));
    }

    private static String httpsOrEmpty(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        try {
            URI uri = new URI(value.trim());
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null ? value.trim() : "";
        } catch (Exception e) {
            return "";
        }
    }
}
