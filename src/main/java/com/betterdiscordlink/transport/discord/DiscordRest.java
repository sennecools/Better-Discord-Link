package com.betterdiscordlink.transport.discord;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class DiscordRest implements AutoCloseable {
    private static final URI API = URI.create("https://discord.com/api/v10");
    private static final String USER_AGENT = "DiscordBot (https://github.com/betterdiscordlink, 1.0)";
    private static final Set<String> WEBHOOK_HOSTS = Set.of("discord.com", "ptb.discord.com", "canary.discord.com", "discordapp.com");
    private static final Pattern WEBHOOK_PATH = Pattern.compile("/api(?:/v\\d+)?/webhooks/(\\d{1,20})/([A-Za-z0-9_-]{1,100})/?");
    private static final Pattern THREAD_QUERY = Pattern.compile("thread_id=(\\d{1,20})");
    private static final Pattern NUMERIC = Pattern.compile("\\d+");
    private static final Pattern FORBIDDEN_NAME = Pattern.compile("(?i)discord|clyde|^everyone$|^here$");
    private static final Set<String> MAJOR = Set.of("channels", "guilds", "webhooks", "interactions");
    private static final Set<String> IDEMPOTENT = Set.of("GET", "HEAD", "PUT", "PATCH", "DELETE");
    private static final int GLOBAL_PER_SECOND = 50;
    private static final int MAX_PENDING = 1000;
    private static final int MAX_PENDING_PER_ROUTE = 200;
    private static final int MAX_RATE_LIMIT_RETRIES = 5;
    private static final int MAX_ERROR_RETRIES = 3;
    private static final int MAX_CONTENT = 2000;
    private static final int MAX_USERNAME = 80;
    private static final long MAX_WAIT_MILLIS = TimeUnit.MINUTES.toMillis(10);

    private final String authorization;
    private final URI api;
    private final long retryBaseMillis;
    private final HttpClient http;
    private final ScheduledExecutorService timer;
    private final Object lock = new Object();
    private final Map<String, Lane> lanes = new HashMap<>();
    private final Map<String, Limit> routes = new HashMap<>();
    private final Map<String, Limit> buckets = new HashMap<>();
    private final long[] globalWindow = new long[GLOBAL_PER_SECOND];
    private int globalCursor;
    private long botGlobalUntil;
    private long anonymousGlobalUntil;
    private int pending;
    private boolean unauthorized;
    private boolean closed;
    volatile Runnable rateLimitApplied = () -> { }; // test seam: runs once a 429 has updated limiter state

    public DiscordRest(String botToken) {
        this(botToken, API, 500);
    }

    DiscordRest(String botToken, URI api, long retryBaseMillis) {
        this.authorization = botToken == null || botToken.isBlank() ? null : "Bot " + botToken.strip();
        this.api = URI.create(api.toString().replaceAll("/+$", ""));
        this.retryBaseMillis = retryBaseMillis;
        this.timer = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "BetterDiscordLink REST");
            thread.setDaemon(true);
            return thread;
        });
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public CompletableFuture<JsonElement> request(String method, String path, JsonElement body) {
        String verb = method == null ? "" : method.strip().toUpperCase(Locale.ROOT);
        if (!verb.matches("GET|POST|PUT|PATCH|DELETE")) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Unsupported HTTP method"));
        }
        Route route;
        try {
            route = Route.parse(verb, path);
        } catch (IllegalArgumentException e) {
            return CompletableFuture.failedFuture(e);
        }
        if (route.authenticated && authorization == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("Discord bot token is not configured"));
        }
        return enqueue(route, api.toString() + path, withSafeMentions(route, body));
    }

    public CompletableFuture<JsonElement> webhook(String url, String username, String avatarUrl, String content) {
        Matcher webhook;
        String thread = null;
        try {
            URI uri = URI.create(url == null ? "" : url.strip());
            webhook = WEBHOOK_PATH.matcher(uri.getRawPath() == null ? "" : uri.getRawPath());
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getRawUserInfo() != null || uri.getPort() != -1
                    || uri.getHost() == null || !WEBHOOK_HOSTS.contains(uri.getHost().toLowerCase(Locale.ROOT))
                    || uri.getRawFragment() != null || !webhook.matches()) {
                throw new IllegalArgumentException();
            }
            if (uri.getRawQuery() != null) {
                Matcher query = THREAD_QUERY.matcher(uri.getRawQuery());
                if (!query.matches()) throw new IllegalArgumentException();
                thread = query.group(1);
            }
        } catch (IllegalArgumentException e) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid Discord webhook URL"));
        }
        String text = truncate(content == null ? "" : content.strip(), MAX_CONTENT);
        if (text.isEmpty()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Webhook content is empty"));
        }
        JsonObject body = new JsonObject();
        String name = webhookName(username);
        if (!name.isEmpty()) body.addProperty("username", name);
        if (avatarUrl != null && avatarUrl.startsWith("https://")) body.addProperty("avatar_url", avatarUrl);
        body.addProperty("content", text);
        body.add("allowed_mentions", noMentions());
        String path = "/webhooks/" + webhook.group(1) + "/" + webhook.group(2) + "?wait=true" + (thread == null ? "" : "&thread_id=" + thread);
        return enqueue(Route.parse("POST", path), api.toString() + path, body);
    }

    @Override
    public void close() {
        List<Job> dropped = new ArrayList<>();
        synchronized (lock) {
            if (closed) return;
            closed = true;
            for (Lane lane : lanes.values()) {
                dropped.addAll(lane.queue);
                lane.queue.clear();
            }
            lanes.clear();
            routes.clear();
            buckets.clear();
            pending = 0;
        }
        IllegalStateException failure = new IllegalStateException("Discord REST client closed");
        dropped.forEach(job -> job.future.completeExceptionally(failure));
        timer.shutdownNow();
        http.shutdownNow();
    }

    static String webhookName(String username) {
        if (username == null) return "";
        String name = username.replaceAll("\\p{Cntrl}", " ").replaceAll("\\p{Cf}", "").replaceAll("\\s+", " ").strip();
        name = FORBIDDEN_NAME.matcher(name).replaceAll(match -> {
            String word = match.group();
            return Matcher.quoteReplacement(word.charAt(0) + "​" + word.substring(1));
        });
        return truncate(name, MAX_USERNAME).strip();
    }

    private static String truncate(String text, int codePoints) {
        if (text.codePointCount(0, text.length()) <= codePoints) return text;
        return text.substring(0, text.offsetByCodePoints(0, codePoints));
    }

    private static JsonObject noMentions() {
        JsonObject mentions = new JsonObject();
        mentions.add("parse", new JsonArray());
        return mentions;
    }

    private static JsonElement withSafeMentions(Route route, JsonElement body) {
        if (body == null || !body.isJsonObject() || route.method.equals("GET") || route.method.equals("DELETE")) return body;
        JsonObject copy = body.getAsJsonObject().deepCopy();
        if (route.interactionCallback) {
            if (copy.get("data") instanceof JsonObject data && !data.has("allowed_mentions")) {
                data.add("allowed_mentions", noMentions());
            }
        } else if (route.messages && !copy.has("allowed_mentions")) {
            copy.add("allowed_mentions", noMentions());
        }
        return copy;
    }

    private CompletableFuture<JsonElement> enqueue(Route route, String url, JsonElement body) {
        URI target;
        try {
            target = URI.create(url);
        } catch (IllegalArgumentException e) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid Discord API path"));
        }
        Job job = new Job(route, target, body == null ? null : body.toString());
        Lane start;
        synchronized (lock) {
            if (closed) return CompletableFuture.failedFuture(new IllegalStateException("Discord REST client closed"));
            if (route.authenticated && unauthorized) {
                return CompletableFuture.failedFuture(new IllegalStateException("Discord rejected the bot token"));
            }
            Lane lane = lanes.computeIfAbsent(route.key, key -> new Lane(key, routes.computeIfAbsent(key, ignored -> new Limit())));
            if (pending >= MAX_PENDING || lane.queue.size() >= MAX_PENDING_PER_ROUTE) {
                return CompletableFuture.failedFuture(new RejectedExecutionException("Discord REST queue is full"));
            }
            pending++;
            lane.queue.add(job);
            start = lane.busy ? null : lane;
            if (start != null) start.busy = true;
        }
        if (start != null) dispatch(start);
        return job.future;
    }

    private void dispatch(Lane lane) {
        Job job;
        synchronized (lock) {
            if (closed) return;
            job = lane.queue.peek();
            if (job == null) {
                lane.busy = false;
                if (lanes.get(lane.key) == lane) lanes.remove(lane.key);
                return;
            }
            long now = System.currentTimeMillis();
            long wait = Math.max(lane.limit.waitMillis(now), globalWait(job.route.authenticated, now));
            if (wait > 0) {
                schedule(() -> dispatch(lane), wait);
                return;
            }
            lane.limit.consume();
            if (job.route.authenticated) {
                globalWindow[globalCursor] = now;
                globalCursor = (globalCursor + 1) % GLOBAL_PER_SECOND;
            }
        }
        send(lane, job);
    }

    private long globalWait(boolean authenticated, long now) {
        if (!authenticated) return Math.max(0, anonymousGlobalUntil - now);
        long windowWait = globalWindow[globalCursor] + 1000 - now;
        return Math.max(Math.max(0, botGlobalUntil - now), windowWait);
    }

    private void send(Lane lane, Job job) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(job.target)
                .timeout(Duration.ofSeconds(15))
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json");
        if (job.route.authenticated) builder.header("Authorization", authorization);
        if (job.body != null) {
            builder.header("Content-Type", "application/json");
            builder.method(job.route.method, HttpRequest.BodyPublishers.ofString(job.body));
        } else {
            builder.method(job.route.method, HttpRequest.BodyPublishers.noBody());
        }
        CompletableFuture<HttpResponse<String>> call;
        try {
            call = http.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofString());
        } catch (RuntimeException e) {
            finish(lane, job, null, e);
            return;
        }
        call.whenComplete((response, error) -> {
            try {
                handle(lane, job, response, error);
            } catch (RuntimeException e) {
                finish(lane, job, null, e);
            }
        });
    }

    private void handle(Lane lane, Job job, HttpResponse<String> response, Throwable error) {
        if (error != null) {
            Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
            boolean retryable = cause instanceof ConnectException
                    || (cause instanceof IOException && IDEMPOTENT.contains(job.route.method));
            if (retryable && job.errorRetries < MAX_ERROR_RETRIES) {
                retryLater(lane, backoff(job.errorRetries++));
            } else {
                finish(lane, job, null, new IOException("Discord request failed: " + job.route.label, cause));
            }
            return;
        }
        int status = response.statusCode();
        long now = System.currentTimeMillis();
        JsonElement json = parse(response.body());
        synchronized (lock) {
            updateLimits(lane, job.route, response, now);
            if (status == 401 && job.route.authenticated) unauthorized = true;
        }
        if (status == 429) {
            long wait = rateLimited(lane, job.route, response, json, now);
            if (job.rateLimitRetries++ < MAX_RATE_LIMIT_RETRIES && wait <= MAX_WAIT_MILLIS) {
                retryLater(lane, 0);
            } else {
                finish(lane, job, null, new DiscordRestException(job.route.label, status, json));
            }
            return;
        }
        if (status >= 500 && IDEMPOTENT.contains(job.route.method) && job.errorRetries < MAX_ERROR_RETRIES) {
            retryLater(lane, backoff(job.errorRetries++));
            return;
        }
        if (status >= 200 && status < 300) {
            finish(lane, job, json, null);
        } else {
            finish(lane, job, null, new DiscordRestException(job.route.label, status, json));
        }
    }

    private long backoff(int attempt) {
        return retryBaseMillis << Math.min(attempt, 6);
    }

    private void retryLater(Lane lane, long delay) {
        if (delay <= 0) dispatch(lane);
        else schedule(() -> dispatch(lane), delay);
    }

    private void schedule(Runnable task, long delayMillis) {
        try {
            timer.schedule(task, delayMillis, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException ignored) {
            // Only happens after close(), which already failed every queued job.
        }
    }

    private void finish(Lane lane, Job job, JsonElement result, Throwable error) {
        synchronized (lock) {
            if (lane.queue.peek() == job) {
                lane.queue.poll();
                pending--;
            }
        }
        if (error != null) job.future.completeExceptionally(error);
        else job.future.complete(result);
        dispatch(lane);
    }

    private void updateLimits(Lane lane, Route route, HttpResponse<String> response, long now) {
        String hash = response.headers().firstValue("X-RateLimit-Bucket").orElse(null);
        pruneBuckets(now);
        if (hash != null && !hash.isBlank()) {
            String id = hash + "|" + route.majors;
            Limit shared = buckets.get(id);
            if (shared == null) {
                shared = lane.limit.shared ? new Limit() : lane.limit;
                shared.shared = true;
                buckets.put(id, shared);
            }
            lane.limit = shared;
            routes.put(route.key, shared);
        }
        Integer remaining = header(response, "X-RateLimit-Remaining").map(Double::intValue).orElse(null);
        Double resetAfter = header(response, "X-RateLimit-Reset-After").orElse(null);
        if (remaining != null && resetAfter != null) {
            lane.limit.remaining = remaining;
            lane.limit.resetAt = now + (long) Math.ceil(resetAfter * 1000);
        }
    }

    private long rateLimited(Lane lane, Route route, HttpResponse<String> response, JsonElement json, long now) {
        JsonObject body = json.isJsonObject() ? json.getAsJsonObject() : new JsonObject();
        double seconds = header(response, "Retry-After").orElse(1.0);
        if (body.get("retry_after") != null && body.get("retry_after").isJsonPrimitive()) {
            try {
                seconds = body.get("retry_after").getAsDouble();
            } catch (NumberFormatException ignored) {
                // Keep the header value.
            }
        }
        long wait = Math.max(0, (long) Math.ceil(seconds * 1000));
        boolean global = response.headers().firstValue("X-RateLimit-Global").map("true"::equalsIgnoreCase).orElse(false)
                || (body.get("global") != null && body.get("global").isJsonPrimitive() && body.get("global").getAsBoolean());
        synchronized (lock) {
            if (global) {
                if (route.authenticated) botGlobalUntil = Math.max(botGlobalUntil, now + wait);
                else anonymousGlobalUntil = Math.max(anonymousGlobalUntil, now + wait);
            } else {
                lane.limit.remaining = 0;
                lane.limit.resetAt = Math.max(lane.limit.resetAt, now + wait);
            }
        }
        rateLimitApplied.run();
        return wait;
    }

    private void pruneBuckets(long now) {
        if (buckets.size() + routes.size() < 1024) return;
        buckets.values().removeIf(limit -> limit.resetAt < now);
        routes.entrySet().removeIf(entry -> entry.getValue().resetAt < now && !lanes.containsKey(entry.getKey()));
    }

    private static Optional<Double> header(HttpResponse<String> response, String name) {
        return response.headers().firstValue(name).flatMap(value -> {
            try {
                double parsed = Double.parseDouble(value.strip());
                return Double.isFinite(parsed) && parsed >= 0 ? Optional.of(parsed) : Optional.empty();
            } catch (NumberFormatException e) {
                return Optional.empty();
            }
        });
    }

    private static JsonElement parse(String body) {
        if (body == null || body.isBlank()) return JsonNull.INSTANCE;
        try {
            return JsonParser.parseString(body);
        } catch (JsonParseException e) {
            return JsonNull.INSTANCE;
        }
    }

    public static final class DiscordRestException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final int status;
        private final int code;

        DiscordRestException(String route, int status, JsonElement body) {
            super("Discord " + route + " failed with HTTP " + status + describe(body));
            this.status = status;
            this.code = body.isJsonObject() && body.getAsJsonObject().get("code") instanceof com.google.gson.JsonPrimitive primitive
                    && primitive.isNumber() ? primitive.getAsInt() : 0;
        }

        private static String describe(JsonElement body) {
            if (!body.isJsonObject()) return "";
            JsonObject object = body.getAsJsonObject();
            StringBuilder text = new StringBuilder();
            if (object.get("code") != null && object.get("code").isJsonPrimitive()) text.append(" code ").append(object.get("code").getAsString());
            if (object.get("message") != null && object.get("message").isJsonPrimitive()) {
                text.append(": ").append(truncate(object.get("message").getAsString(), 200));
            }
            return text.toString();
        }

        public int status() {
            return status;
        }

        public int code() {
            return code;
        }
    }

    record Route(String method, String key, String majors, String label, boolean authenticated, boolean messages, boolean interactionCallback) {
        static Route parse(String method, String path) {
            if (path == null || !path.startsWith("/") || path.startsWith("//") || path.length() > 2048
                    || !path.matches("[A-Za-z0-9/_\\-.~%:@!$&'()*+,;=?]+")) {
                throw new IllegalArgumentException("Invalid Discord API path");
            }
            int query = path.indexOf('?');
            String[] segments = (query < 0 ? path : path.substring(0, query)).substring(1).split("/", -1);
            for (String segment : segments) {
                if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                    throw new IllegalArgumentException("Invalid Discord API path");
                }
            }
            String root = segments[0];
            boolean majorRoot = MAJOR.contains(root) && segments.length > 1;
            int majorLength = !majorRoot ? 0 : (root.equals("webhooks") || root.equals("interactions")) && segments.length > 2 ? 3 : 2;
            List<String> key = new ArrayList<>();
            List<String> label = new ArrayList<>();
            for (int i = 0; i < segments.length; i++) {
                String segment = segments[i];
                boolean variable = NUMERIC.matcher(segment).matches() || i > 0 && segments[i - 1].equals("reactions")
                        || i > 1 && segments[i - 2].equals("reactions") || i < majorLength && i > 0;
                key.add(i < majorLength ? segment : variable ? ":id" : segment);
                label.add(variable ? ":id" : segment);
            }
            String majors = String.join("/", key.subList(0, Math.max(1, majorLength)));
            boolean anonymous = root.equals("interactions") || root.equals("webhooks") && segments.length > 2;
            boolean messages = root.equals("webhooks") && segments.length > 2
                    || root.equals("channels") && segments.length >= 3 && segments[2].equals("messages")
                    && (segments.length == 3 || segments.length == 4 && method.equals("PATCH"));
            boolean callback = root.equals("interactions") && segments.length == 4 && segments[3].equals("callback");
            return new Route(method, method + " /" + String.join("/", key), majors, method + " /" + String.join("/", label),
                    !anonymous, messages, callback);
        }
    }

    private static final class Limit {
        private int remaining = -1;
        private long resetAt;
        private boolean shared;

        long waitMillis(long now) {
            if (remaining == 0 && now < resetAt) return resetAt - now;
            return 0;
        }

        void consume() {
            if (remaining > 0) remaining--;
            else if (remaining == 0) remaining = -1;
        }
    }

    private static final class Lane {
        private final String key;
        private final ArrayDeque<Job> queue = new ArrayDeque<>();
        private Limit limit;
        private boolean busy;

        Lane(String key, Limit limit) {
            this.key = key;
            this.limit = limit;
        }
    }

    private static final class Job {
        private final Route route;
        private final URI target;
        private final String body;
        private final CompletableFuture<JsonElement> future = new CompletableFuture<>();
        private int rateLimitRetries;
        private int errorRetries;

        Job(Route route, URI target, String body) {
            this.route = route;
            this.target = target;
            this.body = body;
        }
    }
}
