package com.betterdiscordlink.transport.hub;

import com.betterdiscordlink.bridge.Bridge;
import com.betterdiscordlink.bridge.Transport;
import com.betterdiscordlink.config.Config;
import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;

public final class HubTransport implements Transport {
    static final String ENDPOINT_PATH = "/mc-link/ws";
    // Keep in sync with mod_version in gradle.properties.
    static final String MOD_VERSION = "1.1.1";
    static final int CLOSE_NORMAL = 1000;
    static final int CLOSE_SUPERSEDED = 4001;
    static final int CLOSE_UNSUPPORTED_VERSION = 4002;
    static final Set<String> FORWARDED = Set.of(
            "welcome", "state.snapshot", "state.delta", "challenge.reserved", "chat.discord", "chat.edit",
            "chat.reactions", "chat.linked", "chat.remote", "server.command");

    private static final Logger LOG = LoggerFactory.getLogger("BetterDiscordLink/Hub");
    private static final int SEEN_IDS = 4096;
    private static final int WEBSITE_POST_HISTORY = 4096;
    private static final String WEBSITE_CAPABILITY = "website_chat";
    private static final String WEBSITE_POST = "chat.website";
    private static final Set<String> WEBSITE_STATUSES = Set.of("sent", "partial", "ambiguous", "game_only");
    private static final Map<Bridge, HubTransport> ACTIVE = new ConcurrentHashMap<>();

    interface Host {
        URI endpoint();

        String token();

        String serverId();

        JsonObject hello();

        void receive(String type, JsonObject data);

        void disconnected();
    }

    record Timing(Duration ping, Duration liveness, Duration welcome, Duration send, Duration backoffBase,
                  Duration backoffMax, Duration drain) {
        static final Timing DEFAULT = new Timing(Duration.ofSeconds(20), Duration.ofSeconds(45),
                Duration.ofSeconds(15), Duration.ofSeconds(10), Duration.ofSeconds(1), Duration.ofSeconds(60),
                Duration.ofSeconds(3));
    }

    private final Host host;
    private final Timing timing;
    private final LongSupplier clock;
    private final Object lock = new Object();
    private final OutboundQueue queue = new OutboundQueue();
    private final Map<String, WebsitePost> websitePosts = new LinkedHashMap<>();
    private final Map<String, Boolean> seen = new LinkedHashMap<>(256, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > SEEN_IDS;
        }
    };

    private HttpClient http;
    private ScheduledExecutorService scheduler;
    private Thread writer;
    private Connection current;
    private boolean started;
    private boolean closing;
    private boolean closed;
    private boolean writing;
    private int failures;

    public HubTransport(Bridge bridge) {
        this(new BridgeHost(bridge), Timing.DEFAULT, System::currentTimeMillis);
    }

    HubTransport(Host host, Timing timing, LongSupplier clock) {
        this.host = Objects.requireNonNull(host, "host");
        this.timing = Objects.requireNonNull(timing, "timing");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    static URI endpoint(String hubUrl) {
        URI base;
        try {
            base = new URI(hubUrl);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("hubUrl is not a valid URI", e);
        }
        String scheme = base.getScheme() == null ? "" : base.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("ws") && !scheme.equals("wss") || base.getHost() == null) {
            throw new IllegalArgumentException("hubUrl must be a ws:// or wss:// URL");
        }
        String path = base.getRawPath() == null ? "" : base.getRawPath();
        if (!path.endsWith(ENDPOINT_PATH)) {
            path = path.replaceAll("/+$", "") + ENDPOINT_PATH;
        }
        try {
            return new URI(scheme, base.getRawUserInfo(), base.getHost(), base.getPort(), path, null, null);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("hubUrl is not a valid URI", e);
        }
    }

    @Override
    public void start() {
        synchronized (lock) {
            if (started) {
                throw new IllegalStateException("hub transport already started");
            }
            if (closed) {
                throw new IllegalStateException("hub transport is closed");
            }
            started = true;
            http = HttpClient.newBuilder().connectTimeout(timing.welcome()).build();
            ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1,
                    runnable -> daemon(runnable, "BDL Hub Scheduler"));
            executor.setRemoveOnCancelPolicy(true);
            scheduler = executor;
            writer = daemon(this::writeLoop, "BDL Hub Writer");
            writer.start();
            if (host instanceof BridgeHost bridgeHost) {
                ACTIVE.put(bridgeHost.bridge, this);
            }
            scheduler.execute(this::connect);
        }
    }

    @Override
    public boolean send(String type, JsonObject data) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(data, "data");
        OutboundQueue.Policy policy = OutboundQueue.policy(type);
        if (policy == null || WEBSITE_POST.equals(type)) {
            LOG.warn("Refusing to send unsupported hub message type {}", type);
            return false;
        }
        long now = clock.getAsLong();
        OutboundQueue.Item item = OutboundQueue.item(type, UUID.randomUUID().toString(), data.deepCopy(), now);
        if (!fitsFrame(item, now)) {
            return false;
        }
        synchronized (lock) {
            if (closed || policy.sessionScoped() && !welcomed(current)) {
                return false;
            }
            boolean accepted = queue.offer(item, now);
            if (accepted) {
                lock.notifyAll();
            } else {
                LOG.debug("Hub outbound queue rejected {}", type);
            }
            return accepted;
        }
    }

    private boolean fitsFrame(OutboundQueue.Item item, long now) {
        String probe = new Envelope(Envelope.VERSION, item.type(), item.id(), host.serverId(),
                UUID.randomUUID().toString(), Long.MAX_VALUE, now, item.data()).toJson();
        if (Envelope.oversized(probe)) {
            LOG.warn("Dropping {} frame larger than {} bytes", item.type(), Envelope.MAX_FRAME_BYTES);
            return false;
        }
        return true;
    }

    public static String sendWebsite(Bridge bridge, UUID id, String name, String text)
            throws InterruptedException, ExecutionException, TimeoutException {
        return sendWebsite(bridge, id, name, text, null);
    }

    public static String sendWebsite(Bridge bridge, UUID id, String name, String text, JsonObject context)
            throws InterruptedException, ExecutionException, TimeoutException {
        HubTransport transport = ACTIVE.get(bridge);
        return transport == null ? "game_only" : transport.sendWebsite(id, name, text, context)
                .get(OutboundQueue.policy(WEBSITE_POST).ttlMillis(), TimeUnit.MILLISECONDS);
    }

    CompletableFuture<String> sendWebsite(UUID id, String name, String text) {
        return sendWebsite(id, name, text, null);
    }

    CompletableFuture<String> sendWebsite(UUID id, String name, String text, JsonObject context) {
        String messageId = id.toString();
        synchronized (lock) {
            WebsitePost existing = websitePosts.get(messageId);
            if (existing != null) {
                return existing.result;
            }
            Connection connection = current;
            if (closing || !welcomed(connection) || !connection.websiteChat) {
                return CompletableFuture.completedFuture("game_only");
            }
            if (websitePosts.size() >= WEBSITE_POST_HISTORY) {
                var oldest = websitePosts.entrySet().iterator();
                if (!oldest.next().getValue().result.isDone()) {
                    return CompletableFuture.completedFuture("partial");
                }
                oldest.remove();
            }
            long now = clock.getAsLong();
            JsonObject data = new JsonObject();
            data.addProperty("messageId", messageId);
            data.addProperty("name", name);
            data.addProperty("text", text);
            if (connection.websiteChatContext && context != null) {
                data.add("context", context.deepCopy());
            }
            OutboundQueue.Item item = OutboundQueue.item(WEBSITE_POST, UUID.randomUUID().toString(), data, now);
            if (!fitsFrame(item, now) || !queue.offer(item, clock.getAsLong())) {
                return CompletableFuture.completedFuture("partial");
            }
            WebsitePost post = new WebsitePost(item.id());
            websitePosts.put(messageId, post);
            connection.pendingWebsitePosts.put(item.id(), post);
            post.timeout = scheduler.schedule(() -> {
                synchronized (lock) {
                    connection.finishWebsitePost(post, post.failureStatus());
                }
            }, item.expiresAt() - clock.getAsLong(), TimeUnit.MILLISECONDS);
            lock.notifyAll();
            return post.result;
        }
    }

    private static final class WebsitePost {
        private final String frameId;
        private final CompletableFuture<String> result = new CompletableFuture<>();
        private boolean dispatched;
        private ScheduledFuture<?> timeout;

        private WebsitePost(String frameId) {
            this.frameId = frameId;
        }

        private String failureStatus() {
            return dispatched ? "ambiguous" : "partial";
        }
    }

    @Override
    public boolean connected() {
        synchronized (lock) {
            return welcomed(current);
        }
    }

    /** Waits up to Timing.drain for queued frames (e.g. server.event stopped) to be written and acked first. */
    @Override
    public void close() {
        Connection connection;
        synchronized (lock) {
            if (closing) {
                return;
            }
            closing = true;
            if (host instanceof BridgeHost bridgeHost) {
                ACTIVE.remove(bridgeHost.bridge, this);
            }
            if (current != null) {
                current.failWebsitePosts();
            }
            long deadline = System.nanoTime() + timing.drain().toNanos();
            while (welcomed(current) && (writing || queue.size() > 0 || queue.unackedSize() > 0)) {
                long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                if (remaining <= 0) {
                    LOG.warn("Closing hub connection with {} frames undelivered", queue.size() + queue.unackedSize());
                    break;
                }
                try {
                    lock.wait(remaining);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            closed = true;
            connection = current;
            current = null;
            if (connection != null) {
                connection.ended = true;
                connection.cancelTimers();
            }
            lock.notifyAll();
        }
        if (connection != null && connection.ws != null) {
            try {
                connection.ws.sendClose(CLOSE_NORMAL, "shutdown").get(1, TimeUnit.SECONDS);
            } catch (Exception e) {
                LOG.debug("Hub close handshake did not complete", e);
            }
            connection.ws.abort();
        }
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
        if (writer != null) {
            writer.interrupt();
        }
        if (http != null) {
            http.shutdownNow();
        }
    }

    private static boolean welcomed(Connection connection) {
        return connection != null && connection.welcomed && !connection.ended;
    }

    private static Thread daemon(Runnable runnable, String name) {
        Thread thread = new Thread(runnable, name);
        thread.setDaemon(true);
        return thread;
    }

    private void connect() {
        Connection connection;
        synchronized (lock) {
            if (closed) {
                return;
            }
            connection = new Connection();
            current = connection;
        }
        try {
            http.newWebSocketBuilder()
                    .header("Authorization", "Bearer " + host.token())
                    .connectTimeout(timing.welcome())
                    .buildAsync(host.endpoint(), connection)
                    .whenComplete((ws, error) -> {
                        if (error != null) {
                            connection.handshakeFailed(error);
                        }
                    });
        } catch (RuntimeException e) {
            connection.handshakeFailed(e);
        }
    }

    private void scheduleReconnect(boolean slow) {
        if (closed || scheduler == null || scheduler.isShutdown()) {
            return;
        }
        failures++;
        long delay = slow ? timing.backoffMax().toMillis() : backoffMillis(failures, timing);
        scheduler.schedule(this::connect, delay, TimeUnit.MILLISECONDS);
    }

    private boolean firstFailure() {
        synchronized (lock) {
            return failures == 0;
        }
    }

    static long backoffMillis(int failures, Timing timing) {
        long max = timing.backoffMax().toMillis();
        long base = timing.backoffBase().toMillis() << Math.min(Math.max(failures - 1, 0), 20);
        long capped = Math.min(base, max);
        long jittered = (long) (capped * (0.8 + 0.4 * ThreadLocalRandom.current().nextDouble()));
        return Math.max(1, Math.min(jittered, max));
    }

    private void writeLoop() {
        while (true) {
            Frame frame;
            synchronized (lock) {
                while ((frame = nextFrame()) == null) {
                    if (closed) {
                        return;
                    }
                    try {
                        lock.wait();
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                writing = true;
            }
            try {
                frame.connection.ws.sendText(frame.json, true).get(timing.send().toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                frame.connection.fail("send failed: " + e, false);
            } finally {
                synchronized (lock) {
                    writing = false;
                    lock.notifyAll();
                }
            }
        }
    }

    private Frame nextFrame() {
        Connection connection = current;
        if (closed || connection == null || connection.ws == null || connection.ended) {
            return null;
        }
        OutboundQueue.Item item = connection.control.pollFirst();
        if (item == null && connection.welcomed) {
            item = queue.poll(clock.getAsLong());
            if (item != null) {
                queue.sent(item);
                WebsitePost post = connection.pendingWebsitePosts.get(item.id());
                if (post != null) {
                    post.dispatched = true;
                }
            }
        }
        if (item == null) {
            return null;
        }
        Envelope envelope = new Envelope(Envelope.VERSION, item.type(), item.id(), host.serverId(),
                connection.session, ++connection.seqOut, clock.getAsLong(), item.data());
        return new Frame(connection, envelope.toJson());
    }

    private record Frame(Connection connection, String json) {
    }

    private static final class BridgeHost implements Host {
        private final Bridge bridge;

        BridgeHost(Bridge bridge) {
            this.bridge = Objects.requireNonNull(bridge, "bridge");
        }

        @Override
        public URI endpoint() {
            return HubTransport.endpoint(bridge.config().hubUrl);
        }

        @Override
        public String token() {
            return bridge.config().hubToken;
        }

        @Override
        public String serverId() {
            return bridge.config().serverId;
        }

        @Override
        public JsonObject hello() {
            Config config = bridge.config();
            JsonObject data = new JsonObject();
            data.addProperty("protocolVersion", Envelope.VERSION);
            data.addProperty("modVersion", MOD_VERSION);
            data.addProperty("mcVersion", bridge.mcVersion());
            data.addProperty("loader", bridge.loader());
            data.addProperty("bootId", bridge.bootId());
            data.addProperty("lastRevision", Math.max(0, bridge.revision()));
            JsonArray capabilities = new JsonArray();
            capabilities.add("chat");
            capabilities.add("chat.updates");
            capabilities.add(WEBSITE_CAPABILITY);
            if (config.globalChat) {
                capabilities.add("global_chat");
            }
            if (config.verificationRequired) {
                capabilities.add("verify");
            }
            if (config.roleMappings != null && !config.roleMappings.isEmpty()) {
                capabilities.add("roles");
            }
            if (config.console) {
                capabilities.add("console");
            }
            capabilities.add("events");
            capabilities.add("player_profiles");
            if (config.remoteCommands.enabled) {
                capabilities.add("remote_commands");
            }
            data.add("capabilities", capabilities);
            return data;
        }

        @Override
        public void receive(String type, JsonObject data) {
            bridge.receive(type, data);
        }

        @Override
        public void disconnected() {
            bridge.disconnected();
        }
    }

    private final class Connection implements WebSocket.Listener {
        private final ArrayDeque<OutboundQueue.Item> control = new ArrayDeque<>();
        private final Map<String, WebsitePost> pendingWebsitePosts = new HashMap<>();
        private final StringBuilder partial = new StringBuilder();
        private volatile WebSocket ws;
        private volatile long lastInboundAt;
        private String session = "";
        private boolean welcomed;
        private boolean websiteChatAdvertised;
        private boolean websiteChat;
        private boolean websiteChatContext;
        private volatile boolean ended;
        private boolean overflow;
        private long seqOut;
        private long seqIn;
        private ScheduledFuture<?> welcomeTimer;
        private ScheduledFuture<?> heartbeat;

        @Override
        public void onOpen(WebSocket webSocket) {
            JsonObject hello = host.hello();
            synchronized (lock) {
                if (ended || current != this || closed) {
                    webSocket.abort();
                    return;
                }
                ws = webSocket;
                websiteChatAdvertised = hello.get("capabilities") instanceof JsonArray capabilities
                        && capabilities.contains(new JsonPrimitive(WEBSITE_CAPABILITY));
                lastInboundAt = clock.getAsLong();
                welcomeTimer = scheduler.schedule(() -> fail("no welcome within " + timing.welcome(), false),
                        timing.welcome().toMillis(), TimeUnit.MILLISECONDS);
            }
            control("hello", hello);
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            if (ended) {
                return null;
            }
            if (!overflow) {
                partial.append(data);
                if (partial.length() > Envelope.MAX_FRAME_BYTES) {
                    overflow = true;
                    partial.setLength(0);
                }
            }
            if (last) {
                String text = partial.toString();
                partial.setLength(0);
                if (overflow) {
                    overflow = false;
                    lastInboundAt = clock.getAsLong();
                    error(null, "FRAME_TOO_LARGE", "frame exceeds " + Envelope.MAX_FRAME_BYTES + " bytes");
                } else {
                    handle(text);
                }
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
            if (last) {
                error(null, "INVALID_ENVELOPE", "binary frames are not supported");
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            if (ended) {
                return null;
            }
            switch (statusCode) {
                case CLOSE_SUPERSEDED -> LOG.warn("Hub session superseded by another connection for this server");
                case CLOSE_UNSUPPORTED_VERSION -> LOG.error("Hub does not support protocol v{}", Envelope.VERSION);
                default -> LOG.info("Hub closed the connection ({} {})", statusCode, reason);
            }
            ended(statusCode == CLOSE_SUPERSEDED || statusCode == CLOSE_UNSUPPORTED_VERSION);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            if (ended) {
                return;
            }
            LOG.warn("Hub connection error: {}", error.toString());
            ended(false);
        }

        void handshakeFailed(Throwable error) {
            Throwable cause = error;
            while (cause.getCause() != null && !(cause instanceof WebSocketHandshakeException)) {
                cause = cause.getCause();
            }
            boolean rejected = false;
            if (cause instanceof WebSocketHandshakeException handshake) {
                int status = handshake.getResponse().statusCode();
                rejected = status == 401 || status == 403;
                if (rejected) {
                    LOG.error("Hub rejected the configured hubToken (HTTP {})", status);
                } else {
                    LOG.warn("Hub handshake failed (HTTP {})", status);
                }
            } else if (firstFailure()) {
                LOG.warn("Cannot reach hub: {}", cause.toString());
            } else {
                LOG.debug("Cannot reach hub: {}", cause.toString());
            }
            ended(rejected);
        }

        void fail(String reason, boolean slow) {
            fail(reason, slow, 0);
        }

        private void fail(String reason, boolean slow, int closeCode) {
            if (ended) {
                return;
            }
            LOG.warn("Dropping hub connection: {}", reason);
            WebSocket socket = ws;
            ended(slow);
            if (socket == null) {
                return;
            }
            if (closeCode == 0) {
                socket.abort();
            } else {
                socket.sendClose(closeCode, reason).orTimeout(1, TimeUnit.SECONDS)
                        .whenComplete((ignored, error) -> socket.abort());
            }
        }

        private void ended(boolean slow) {
            boolean notify;
            synchronized (lock) {
                if (ended) {
                    return;
                }
                ended = true;
                failWebsitePosts();
                cancelTimers();
                control.clear();
                notify = welcomed && !closed;
                if (current == this) {
                    current = null;
                    queue.connectionLost(clock.getAsLong());
                    scheduleReconnect(slow);
                }
                lock.notifyAll();
            }
            if (notify) {
                try {
                    host.disconnected();
                } catch (RuntimeException e) {
                    LOG.error("Bridge failed to handle hub disconnect", e);
                }
            }
        }

        void cancelTimers() {
            if (welcomeTimer != null) {
                welcomeTimer.cancel(false);
            }
            if (heartbeat != null) {
                heartbeat.cancel(false);
            }
        }

        private void control(String type, JsonObject data) {
            synchronized (lock) {
                if (ended) {
                    return;
                }
                control.addLast(new OutboundQueue.Item(type, UUID.randomUUID().toString(), data, Long.MAX_VALUE, true,
                        OutboundQueue.Lane.HIGH));
                lock.notifyAll();
            }
        }

        private void error(String refId, String code, String message) {
            LOG.debug("Rejecting hub frame {}: {} {}", refId, code, message);
            JsonObject data = new JsonObject();
            data.add("refId", refId == null ? JsonNull.INSTANCE : new JsonPrimitive(refId));
            data.addProperty("code", code);
            data.addProperty("message", message);
            control("error", data);
        }

        private void ack(String refId, String error) {
            JsonObject data = new JsonObject();
            data.addProperty("refId", refId);
            data.addProperty("ok", error == null);
            data.add("error", error == null ? JsonNull.INSTANCE : new JsonPrimitive(error));
            control("ack", data);
        }

        private void heartbeat() {
            long now = clock.getAsLong();
            if (now - lastInboundAt > timing.liveness().toMillis()) {
                fail("no frames from hub for " + (now - lastInboundAt) + " ms", false);
                return;
            }
            JsonObject data = new JsonObject();
            data.addProperty("ts", now);
            control("ping", data);
        }

        private void handle(String text) {
            lastInboundAt = clock.getAsLong();
            Envelope envelope;
            try {
                envelope = Envelope.parse(text);
            } catch (Envelope.ProtocolException e) {
                error(e.refId(), e.code(), e.getMessage());
                return;
            }
            if (!Envelope.HUB_ORIGIN.equals(envelope.origin())) {
                error(envelope.id(), "INVALID_ENVELOPE", "origin must be hub");
                return;
            }
            if (envelope.type().equals("welcome")) {
                welcome(envelope);
                return;
            }
            synchronized (lock) {
                if (!welcomed) {
                    error(envelope.id(), "INVALID_STATE", "no welcome received yet");
                    return;
                }
                if (!session.equals(envelope.session())) {
                    error(envelope.id(), "STALE_SESSION", "frame belongs to another session");
                    return;
                }
                if (envelope.seq() <= seqIn) {
                    error(envelope.id(), "INVALID_SEQ", "seq " + envelope.seq() + " is not after " + seqIn);
                    return;
                }
                seqIn = envelope.seq();
            }
            JsonObject data = envelope.data();
            switch (envelope.type()) {
                case "pong" -> {
                }
                case "ping" -> {
                    JsonObject pong = new JsonObject();
                    pong.add("ts", data.has("ts") ? data.get("ts") : new JsonPrimitive(clock.getAsLong()));
                    control("pong", pong);
                }
                case "ack" -> {
                    if (data.get("ok") instanceof JsonPrimitive p && p.isBoolean()) {
                        settle(data, p.getAsBoolean());
                    }
                }
                case "error" -> {
                    LOG.warn("Hub reported error {}: {}", string(data, "code"), string(data, "message"));
                    settle(data, false);
                }
                case "chat.website.result" -> websiteResult(envelope.id(), data);
                default -> forward(envelope);
            }
        }

        private void settle(JsonObject data, boolean ok) {
            String refId = string(data, "refId");
            if (refId == null) {
                return;
            }
            synchronized (lock) {
                if (current != this || ended) {
                    return;
                }
                queue.settle(refId);
                WebsitePost post = pendingWebsitePosts.get(refId);
                if (!ok && post != null && post.dispatched) {
                    finishWebsitePost(post, "partial");
                }
                lock.notifyAll();
            }
            if (!ok) {
                LOG.warn("Hub refused frame {}: {}", refId, data.get("error"));
            }
        }

        private void websiteResult(String refId, JsonObject data) {
            synchronized (lock) {
                if (!websiteChat || ended) {
                    error(refId, "UNSUPPORTED_TYPE", "website chat was not negotiated");
                    return;
                }
                String messageId = string(data, "messageId");
                String status = string(data, "status");
                if (!canonicalUuid(messageId) || status == null || !WEBSITE_STATUSES.contains(status)) {
                    error(refId, "BAD_DATA", "invalid website chat result");
                    return;
                }
                WebsitePost post = websitePosts.get(messageId);
                if (post != null && post.dispatched) {
                    finishWebsitePost(post, status);
                }
                ack(refId, null);
            }
        }

        private void failWebsitePosts() {
            for (WebsitePost post : List.copyOf(pendingWebsitePosts.values())) {
                finishWebsitePost(post, post.failureStatus());
            }
        }

        private void finishWebsitePost(WebsitePost post, String status) {
            if (pendingWebsitePosts.remove(post.frameId) == null) {
                return;
            }
            post.timeout.cancel(false);
            post.timeout = null;
            if (post.dispatched) {
                queue.settle(post.frameId);
            } else {
                queue.discard(WEBSITE_POST, post.frameId);
            }
            post.result.complete(status);
            lock.notifyAll();
        }

        private static boolean canonicalUuid(String value) {
            try {
                return value != null && UUID.fromString(value).toString().equals(value);
            } catch (IllegalArgumentException e) {
                return false;
            }
        }

        private void forward(Envelope envelope) {
            if (!FORWARDED.contains(envelope.type())) {
                error(envelope.id(), "UNSUPPORTED_TYPE", "unsupported message type " + envelope.type());
                return;
            }
            boolean duplicate;
            synchronized (lock) {
                duplicate = seen.containsKey(envelope.id());
            }
            if (duplicate) {
                ack(envelope.id(), null);
                return;
            }
            JsonObject data = envelope.data();
            if (envelope.type().equals("server.command")) {
                data = data.deepCopy();
                data.addProperty("refId", envelope.id());
            }
            try {
                host.receive(envelope.type(), data);
            } catch (RuntimeException e) {
                LOG.error("Bridge failed to handle hub {}", envelope.type(), e);
                ack(envelope.id(), "INTERNAL");
                return;
            }
            synchronized (lock) {
                seen.put(envelope.id(), Boolean.TRUE);
            }
            ack(envelope.id(), null);
        }

        private void welcome(Envelope envelope) {
            JsonObject data = envelope.data();
            String assigned = string(data, "session");
            synchronized (lock) {
                if (welcomed) {
                    error(envelope.id(), "INVALID_STATE", "duplicate welcome");
                    return;
                }
            }
            if (!(data.get("protocolVersion") instanceof JsonPrimitive version) || !version.isNumber()
                    || version.getAsDouble() != Envelope.VERSION) {
                fail("hub welcome does not speak protocol v1", true, CLOSE_UNSUPPORTED_VERSION);
                return;
            }
            if (assigned == null || assigned.isEmpty()
                    || !envelope.session().isEmpty() && !envelope.session().equals(assigned)) {
                fail("welcome must carry the assigned session", false);
                return;
            }
            synchronized (lock) {
                if (ended) {
                    return;
                }
                session = assigned;
                websiteChat = websiteChatAdvertised
                        && data.get("websiteChat") instanceof JsonPrimitive flag && flag.isBoolean() && flag.getAsBoolean();
                websiteChatContext = websiteChat
                        && data.get("websiteChatContext") instanceof JsonPrimitive contextFlag
                        && contextFlag.isBoolean() && contextFlag.getAsBoolean();
                welcomed = true;
                seqIn = envelope.seq();
                failures = 0;
                if (welcomeTimer != null) {
                    welcomeTimer.cancel(false);
                }
                long period = timing.ping().toMillis();
                heartbeat = scheduler.scheduleAtFixedRate(this::heartbeat, period, period, TimeUnit.MILLISECONDS);
                lock.notifyAll();
            }
            LOG.info("Connected to hub as {} (session {})", string(data, "serverId"), assigned);
            try {
                host.receive("welcome", data);
            } catch (RuntimeException e) {
                LOG.error("Bridge failed to handle hub welcome", e);
            }
        }

        private static String string(JsonObject data, String name) {
            return data.get(name) instanceof JsonPrimitive p && p.isString() ? p.getAsString() : null;
        }
    }
}
