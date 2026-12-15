package com.betterdiscordlink.transport.discord;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.DoubleSupplier;

public final class Gateway implements AutoCloseable {
    static final URI DEFAULT_URI = URI.create("wss://gateway.discord.gg/?v=10&encoding=json");
    static final String QUERY = "/?v=10&encoding=json";
    static final int INTENTS = 1 | 1 << 1 | 1 << 2 | 1 << 9 | 1 << 15;
    static final long IDENTIFY_SPACING_MS = 5_500;
    static final long HELLO_TIMEOUT_MS = 30_000;
    static final long MAX_BACKOFF_MS = 60_000;
    static final long MIN_LIMIT_WAIT_MS = 1_000;
    static final int RESUMABLE_CLOSE = 4_000;
    public static final String DISCONNECTED = "DISCONNECTED";
    private static final Set<Integer> FATAL_CLOSES = Set.of(4004, 4010, 4011, 4012, 4013, 4014);
    private static final Set<Integer> SESSION_CLOSES = Set.of(4007, 4009);
    private static final System.Logger LOG = System.getLogger("betterdiscordlink");

    interface Socket {
        void send(String text);

        void close(int code, String reason);
    }

    interface Events {
        void text(String message);

        void closed(int code, String reason);

        void failed(Throwable error);
    }

    interface SessionLimits {
        CompletableFuture<JsonElement> gatewayBot();
    }

    interface Connector {
        CompletableFuture<Socket> connect(URI uri, Events events);
    }

    interface Scheduler {
        Runnable schedule(Runnable task, long delayMs);

        void execute(Runnable task);

        long now();

        void shutdown();
    }

    private final String token;
    private final BiConsumer<String, JsonObject> dispatch;
    private final SessionLimits limits;
    private final AutoCloseable owned;
    private final Connector connector;
    private final Scheduler scheduler;
    private final DoubleSupplier random;

    private volatile boolean started;
    private volatile boolean closed;
    private volatile boolean connected;

    private int generation;
    private Socket socket;
    private String sessionId;
    private String resumeUrl;
    private JsonElement sequence = JsonNull.INSTANCE;
    private long heartbeatIntervalMs;
    private boolean ackReceived;
    private Runnable heartbeatTask;
    private Runnable pendingTask;
    private long lastIdentifyAt = Long.MIN_VALUE / 2;
    private int failures;
    private boolean fatal;

    public Gateway(String botToken, BiConsumer<String, JsonObject> dispatch) {
        this(normalize(botToken), dispatch, new DiscordRest(normalize(botToken)), true);
    }

    public Gateway(String botToken, BiConsumer<String, JsonObject> dispatch, DiscordRest rest) {
        this(normalize(botToken), dispatch, Objects.requireNonNull(rest, "rest"), false);
    }

    private Gateway(String token, BiConsumer<String, JsonObject> dispatch, DiscordRest rest, boolean ownsRest) {
        this(token, dispatch, () -> rest.request("GET", "/gateway/bot", null), ownsRest ? rest : null,
                new JdkConnector(), new ExecutorScheduler(), () -> ThreadLocalRandom.current().nextDouble());
    }

    Gateway(String botToken, BiConsumer<String, JsonObject> dispatch, SessionLimits limits, AutoCloseable owned,
            Connector connector, Scheduler scheduler, DoubleSupplier random) {
        this.token = normalize(botToken);
        this.dispatch = Objects.requireNonNull(dispatch, "dispatch");
        this.limits = Objects.requireNonNull(limits, "limits");
        this.owned = owned;
        this.connector = connector;
        this.scheduler = scheduler;
        this.random = random;
    }

    public void start() {
        synchronized (this) {
            if (started || closed) return;
            started = true;
        }
        scheduler.execute(this::connect);
    }

    public boolean connected() {
        return connected && !closed;
    }

    @Override
    public void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
        }
        connected = false;
        scheduler.execute(() -> drop(1000, "shutdown"));
        scheduler.shutdown();
        if (owned != null) {
            try {
                owned.close();
            } catch (Exception e) {
                LOG.log(System.Logger.Level.WARNING, "Discord gateway REST client failed to close", e);
            }
        }
    }

    private static String normalize(String botToken) {
        Objects.requireNonNull(botToken, "botToken");
        String trimmed = botToken.replaceFirst("(?i)^\\s*Bot\\s+", "").strip();
        if (trimmed.isEmpty()) throw new IllegalArgumentException("Discord bot token is blank");
        return trimmed;
    }

    private void connect() {
        if (closed || fatal) return;
        pendingTask = null;
        int gen = ++generation;
        if (canResume()) {
            open(gen, URI.create(resumeUrl + QUERY));
            return;
        }
        CompletableFuture<JsonElement> info;
        try {
            info = limits.gatewayBot();
        } catch (RuntimeException e) {
            info = CompletableFuture.failedFuture(e);
        }
        info.whenComplete((body, error) -> scheduler.execute(() -> {
            if (gen != generation || closed) return;
            if (error == null) startSession(gen, body);
            else limitsFailed(error);
        }));
    }

    private void startSession(int gen, JsonElement body) {
        int remaining;
        long resetAfter;
        URI uri;
        try {
            JsonObject info = body.getAsJsonObject();
            JsonObject limit = info.getAsJsonObject("session_start_limit");
            remaining = limit.get("remaining").getAsInt();
            resetAfter = limit.get("reset_after").getAsLong();
            JsonElement url = info.get("url");
            uri = url != null && url.isJsonPrimitive() && url.getAsString().startsWith("wss://")
                    ? URI.create(stripTrailingSlash(url.getAsString()) + QUERY) : DEFAULT_URI;
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Discord /gateway/bot returned an unexpected body, retrying");
            reconnect(false);
            return;
        }
        if (remaining <= 0) {
            long wait = Math.max(MIN_LIMIT_WAIT_MS, resetAfter);
            LOG.log(System.Logger.Level.WARNING, "Discord daily session start limit reached, retrying in "
                    + (wait / 1000) + "s");
            pendingTask = scheduler.schedule(this::connect, wait);
            return;
        }
        if (remaining <= 10) {
            LOG.log(System.Logger.Level.WARNING, "Discord session start limit nearly exhausted: " + remaining + " left");
        }
        open(gen, uri);
    }

    private void limitsFailed(Throwable error) {
        Throwable cause = error;
        while (cause instanceof java.util.concurrent.CompletionException && cause.getCause() != null) cause = cause.getCause();
        if (cause instanceof DiscordRest.DiscordRestException rest && rest.status() == 401) {
            fatal = true;
            LOG.log(System.Logger.Level.ERROR, "Discord rejected the bot token, gateway disabled");
            return;
        }
        LOG.log(System.Logger.Level.WARNING, "Discord /gateway/bot request failed: " + rootMessage(error));
        reconnect(false);
    }

    private void open(int gen, URI uri) {
        CompletableFuture<Socket> future;
        try {
            future = connector.connect(uri, new BoundEvents(gen));
        } catch (RuntimeException e) {
            future = CompletableFuture.failedFuture(e);
        }
        future.whenComplete((opened, error) -> scheduler.execute(() -> {
            if (gen != generation || closed) {
                if (opened != null) opened.close(1000, "stale");
                return;
            }
            if (error != null) {
                LOG.log(System.Logger.Level.WARNING, "Discord gateway connection failed: " + rootMessage(error));
                lost(-1);
                return;
            }
            socket = opened;
            pendingTask = scheduler.schedule(() -> {
                if (gen != generation) return;
                LOG.log(System.Logger.Level.WARNING, "Discord gateway sent no HELLO, reconnecting");
                drop(RESUMABLE_CLOSE, "hello timeout");
                reconnect(false);
            }, HELLO_TIMEOUT_MS);
        }));
    }

    private boolean canResume() {
        return sessionId != null && resumeUrl != null && !sequence.isJsonNull();
    }

    private void receive(String text) {
        try {
            handle(JsonParser.parseString(text).getAsJsonObject());
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Discord gateway sent malformed payload, reconnecting");
            drop(RESUMABLE_CLOSE, "malformed payload");
            reconnect(false);
        }
    }

    private void handle(JsonObject payload) {
        JsonElement s = payload.get("s");
        if (s != null && !s.isJsonNull()) sequence = s;
        JsonElement d = payload.get("d");
        switch (payload.get("op").getAsInt()) {
            case 0 -> onDispatch(payload.get("t").getAsString(), d);
            case 1 -> sendHeartbeat();
            case 7 -> {
                drop(RESUMABLE_CLOSE, "reconnect requested");
                reconnect(true);
            }
            case 9 -> onInvalidSession(d != null && d.isJsonPrimitive() && d.getAsBoolean());
            case 10 -> onHello(d.getAsJsonObject().get("heartbeat_interval").getAsLong());
            case 11 -> ackReceived = true;
            default -> { }
        }
    }

    private void onHello(long intervalMs) {
        cancelPending();
        heartbeatIntervalMs = intervalMs;
        ackReceived = true;
        int gen = generation;
        heartbeatTask = scheduler.schedule(() -> heartbeat(gen), (long) (intervalMs * random.getAsDouble()));
        if (canResume()) sendResume();
        else scheduleIdentify();
    }

    private void heartbeat(int gen) {
        if (gen != generation) return;
        if (!ackReceived) {
            LOG.log(System.Logger.Level.WARNING, "Discord gateway heartbeat not acknowledged, reconnecting");
            drop(RESUMABLE_CLOSE, "zombied connection");
            reconnect(true);
            return;
        }
        ackReceived = false;
        sendHeartbeat();
        heartbeatTask = scheduler.schedule(() -> heartbeat(gen), heartbeatIntervalMs);
    }

    private void sendHeartbeat() {
        JsonObject payload = new JsonObject();
        payload.addProperty("op", 1);
        payload.add("d", sequence);
        send(payload);
    }

    private void scheduleIdentify() {
        int gen = generation;
        long delay = Math.max(0, lastIdentifyAt + IDENTIFY_SPACING_MS - scheduler.now());
        pendingTask = scheduler.schedule(() -> {
            if (gen != generation) return;
            pendingTask = null;
            lastIdentifyAt = scheduler.now();
            JsonObject properties = new JsonObject();
            properties.addProperty("os", System.getProperty("os.name", "unknown"));
            properties.addProperty("browser", "betterdiscordlink");
            properties.addProperty("device", "betterdiscordlink");
            JsonObject d = new JsonObject();
            d.addProperty("token", token);
            d.addProperty("intents", INTENTS);
            d.add("properties", properties);
            JsonObject payload = new JsonObject();
            payload.addProperty("op", 2);
            payload.add("d", d);
            send(payload);
        }, delay);
    }

    private void sendResume() {
        JsonObject d = new JsonObject();
        d.addProperty("token", token);
        d.addProperty("session_id", sessionId);
        d.add("seq", sequence);
        JsonObject payload = new JsonObject();
        payload.addProperty("op", 6);
        payload.add("d", d);
        send(payload);
    }

    private void onInvalidSession(boolean resumable) {
        disconnected();
        if (!resumable) clearSession();
        long delay = 1_000 + (long) (4_000 * random.getAsDouble());
        if (canResume()) {
            int gen = generation;
            cancelPending();
            pendingTask = scheduler.schedule(() -> {
                if (gen != generation) return;
                pendingTask = null;
                sendResume();
            }, delay);
            return;
        }
        drop(RESUMABLE_CLOSE, "invalid session");
        if (!fatal) pendingTask = scheduler.schedule(this::connect, Math.max(delay, backoff()));
    }

    private void onDispatch(String type, JsonElement d) {
        JsonObject data = d != null && d.isJsonObject() ? d.getAsJsonObject() : new JsonObject();
        if ("READY".equals(type)) {
            sessionId = data.get("session_id").getAsString();
            JsonElement url = data.get("resume_gateway_url");
            resumeUrl = url != null && url.isJsonPrimitive() && url.getAsString().startsWith("wss://")
                    ? stripTrailingSlash(url.getAsString()) : null;
            markConnected();
        } else if ("RESUMED".equals(type)) {
            markConnected();
        }
        deliver(type, data);
    }

    private void deliver(String type, JsonObject data) {
        if (closed) return;
        try {
            dispatch.accept(type, data);
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.ERROR, "Discord gateway dispatch handler failed for " + type, e);
        }
    }

    private void disconnected() {
        boolean was = connected;
        connected = false;
        if (was) deliver(DISCONNECTED, new JsonObject());
    }

    private void markConnected() {
        failures = 0;
        connected = !closed;
    }

    private void lost(int code) {
        disconnected();
        cancelTimers();
        socket = null;
        generation++;
        if (closed) return;
        if (FATAL_CLOSES.contains(code)) {
            fatal = true;
            LOG.log(System.Logger.Level.ERROR, "Discord gateway refused the bot (close " + code
                    + "): check the token and enable the Server Members and Message Content intents");
            return;
        }
        if (SESSION_CLOSES.contains(code)) clearSession();
        reconnect(false);
    }

    private void drop(int code, String reason) {
        disconnected();
        cancelTimers();
        generation++;
        Socket current = socket;
        socket = null;
        if (current != null) current.close(code, reason);
    }

    private void reconnect(boolean immediate) {
        if (closed || fatal) return;
        long delay = backoff();
        pendingTask = scheduler.schedule(this::connect, immediate && failures == 1 ? 0 : delay);
    }

    private long backoff() {
        failures++;
        long base = Math.min(MAX_BACKOFF_MS, 1_000L << Math.min(failures - 1, 6));
        return base / 2 + (long) (base / 2 * random.getAsDouble());
    }

    private void clearSession() {
        sessionId = null;
        resumeUrl = null;
        sequence = JsonNull.INSTANCE;
    }

    private void cancelTimers() {
        if (heartbeatTask != null) heartbeatTask.run();
        heartbeatTask = null;
        cancelPending();
    }

    private void cancelPending() {
        if (pendingTask != null) pendingTask.run();
        pendingTask = null;
    }

    private void send(JsonObject payload) {
        if (socket != null) socket.send(payload.toString());
    }

    private static String stripTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private static String rootMessage(Throwable error) {
        Throwable root = error;
        while (root.getCause() != null) root = root.getCause();
        return root.getClass().getSimpleName() + ": " + root.getMessage();
    }

    private final class BoundEvents implements Events {
        private final int gen;

        BoundEvents(int gen) {
            this.gen = gen;
        }

        @Override
        public void text(String message) {
            scheduler.execute(() -> {
                if (gen == generation && !closed) receive(message);
            });
        }

        @Override
        public void closed(int code, String reason) {
            scheduler.execute(() -> {
                if (gen != generation) return;
                LOG.log(System.Logger.Level.WARNING, "Discord gateway closed (" + code + ")");
                lost(code);
            });
        }

        @Override
        public void failed(Throwable error) {
            scheduler.execute(() -> {
                if (gen != generation) return;
                LOG.log(System.Logger.Level.WARNING, "Discord gateway error: " + rootMessage(error));
                lost(-1);
            });
        }
    }

    static final class JdkConnector implements Connector {
        private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

        @Override
        public CompletableFuture<Socket> connect(URI uri, Events events) {
            JdkListener listener = new JdkListener(events);
            return client.newWebSocketBuilder()
                    .connectTimeout(Duration.ofSeconds(15))
                    .buildAsync(uri, listener)
                    .thenApply(ws -> new JdkSocket(ws, events));
        }
    }

    static final class JdkSocket implements Socket {
        private final WebSocket ws;
        private final Events events;
        private CompletableFuture<?> tail = CompletableFuture.completedFuture(null);

        JdkSocket(WebSocket ws, Events events) {
            this.ws = ws;
            this.events = events;
        }

        @Override
        public synchronized void send(String text) {
            tail = tail.thenCompose(ignored -> ws.sendText(text, true)).whenComplete((ignored, error) -> {
                if (error != null) {
                    ws.abort();
                    events.failed(error);
                }
            });
        }

        @Override
        public synchronized void close(int code, String reason) {
            tail = tail.handle((ignored, error) -> null)
                    .thenCompose(ignored -> ws.sendClose(code, reason))
                    .orTimeout(5, TimeUnit.SECONDS)
                    .whenComplete((ignored, error) -> ws.abort());
        }
    }

    static final class JdkListener implements WebSocket.Listener {
        private final Events events;
        private final StringBuilder buffer = new StringBuilder();
        private boolean done;

        JdkListener(Events events) {
            this.events = events;
        }

        @Override
        public void onOpen(WebSocket ws) {
            ws.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
            buffer.append(data);
            if (last) {
                String message = buffer.toString();
                buffer.setLength(0);
                events.text(message);
            }
            ws.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onBinary(WebSocket ws, ByteBuffer data, boolean last) {
            ws.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
            if (!done) {
                done = true;
                events.closed(statusCode, reason);
            }
            return null;
        }

        @Override
        public void onError(WebSocket ws, Throwable error) {
            if (!done) {
                done = true;
                events.failed(error);
            }
        }
    }

    static final class ExecutorScheduler implements Scheduler {
        private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "BetterDiscordLink Gateway");
            thread.setDaemon(true);
            return thread;
        });
        private volatile Thread thread;

        @Override
        public Runnable schedule(Runnable task, long delayMs) {
            try {
                ScheduledFuture<?> future = executor.schedule(guard(task), delayMs, TimeUnit.MILLISECONDS);
                return () -> future.cancel(false);
            } catch (java.util.concurrent.RejectedExecutionException e) {
                return () -> { };
            }
        }

        @Override
        public void execute(Runnable task) {
            try {
                executor.execute(guard(task));
            } catch (java.util.concurrent.RejectedExecutionException ignored) {
                // shut down: late socket callbacks are irrelevant
            }
        }

        @Override
        public long now() {
            return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
        }

        @Override
        public void shutdown() {
            executor.shutdown();
            if (Thread.currentThread() == thread) return;
            try {
                executor.awaitTermination(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        private Runnable guard(Runnable task) {
            return () -> {
                thread = Thread.currentThread();
                try {
                    task.run();
                } catch (RuntimeException e) {
                    LOG.log(System.Logger.Level.ERROR, "Discord gateway task failed", e);
                }
            };
        }
    }
}
