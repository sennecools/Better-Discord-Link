package com.betterdiscordlink.transport.discord;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiscordRestTest {
    private static final String TOKEN = "bot-secret-token";

    private HttpServer server;
    private DiscordRest rest;
    private final List<Seen> seen = new CopyOnWriteArrayList<>();
    private final ConcurrentLinkedQueue<Reply> replies = new ConcurrentLinkedQueue<>();
    private final Semaphore arrivals = new Semaphore(0);

    record Seen(String method, String path, String query, String authorization, String body, long at) {
        JsonObject json() {
            return JsonParser.parseString(body).getAsJsonObject();
        }
    }

    record Reply(int status, String body, Map<String, String> headers, long delayMillis) {
        static Reply ok(String body) {
            return new Reply(200, body, Map.of(), 0);
        }
    }

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/", this::handle);
        server.start();
        rest = new DiscordRest(TOKEN, api(), 20);
    }

    // NeoForge test VMs set java.net.preferIPv6Addresses=system, so the loopback may be ::1 rather than 127.0.0.1.
    private URI api() {
        InetSocketAddress bound = server.getAddress();
        String host = bound.getAddress().getHostAddress();
        return URI.create("http://" + (bound.getAddress() instanceof Inet6Address ? "[" + host + "]" : host) + ":" + bound.getPort() + "/api/v10");
    }

    @AfterEach
    void stop() {
        rest.close();
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        seen.add(new Seen(exchange.getRequestMethod(), exchange.getRequestURI().getRawPath(), exchange.getRequestURI().getRawQuery(),
                exchange.getRequestHeaders().getFirst("Authorization"), body, System.nanoTime()));
        arrivals.release();
        Reply reply = replies.poll();
        if (reply == null) reply = Reply.ok("{}");
        if (reply.delayMillis > 0) {
            try {
                Thread.sleep(reply.delayMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        reply.headers.forEach((name, value) -> exchange.getResponseHeaders().add(name, value));
        byte[] bytes = reply.body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(reply.status, reply.status == 204 ? -1 : bytes.length);
        if (reply.status != 204) exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(10, TimeUnit.SECONDS);
    }

    private static Throwable failure(CompletableFuture<?> future) {
        ExecutionException error = assertThrows(ExecutionException.class, () -> future.get(10, TimeUnit.SECONDS));
        return error.getCause();
    }

    @Test
    void authenticatedRequestSendsBotTokenAndParsesJson() throws Exception {
        replies.add(Reply.ok("{\"id\":\"42\"}"));
        JsonElement result = await(rest.request("get", "/channels/123/messages?limit=5", null));
        assertEquals("42", result.getAsJsonObject().get("id").getAsString());
        Seen request = seen.get(0);
        assertEquals("GET", request.method());
        assertEquals("/api/v10/channels/123/messages", request.path());
        assertEquals("limit=5", request.query());
        assertEquals("Bot " + TOKEN, request.authorization());
    }

    @Test
    void noContentCompletesWithJsonNull() throws Exception {
        replies.add(new Reply(204, "", Map.of(), 0));
        assertEquals(JsonNull.INSTANCE, await(rest.request("DELETE", "/channels/1/messages/2", null)));
    }

    @Test
    void channelMessagesDefaultToNoMentionsButKeepExplicitSetting() throws Exception {
        JsonObject body = new JsonObject();
        body.addProperty("content", "@everyone hi");
        await(rest.request("POST", "/channels/1/messages", body));
        assertEquals("{\"parse\":[]}", seen.get(0).json().get("allowed_mentions").toString());
        assertFalse(body.has("allowed_mentions"));

        JsonObject explicit = new JsonObject();
        explicit.addProperty("content", "<@1>");
        JsonObject mentions = new JsonObject();
        mentions.add("users", JsonParser.parseString("[\"1\"]"));
        explicit.add("allowed_mentions", mentions);
        await(rest.request("POST", "/channels/1/messages", explicit));
        assertEquals("{\"users\":[\"1\"]}", seen.get(1).json().get("allowed_mentions").toString());
    }

    @Test
    void interactionCallbackNeverCarriesBotToken() throws Exception {
        JsonObject body = JsonParser.parseString("{\"type\":4,\"data\":{\"content\":\"@here\"}}").getAsJsonObject();
        await(rest.request("POST", "/interactions/987/interaction-token/callback", body));
        await(rest.request("PATCH", "/webhooks/555/interaction-token/messages/@original", JsonParser.parseString("{\"content\":\"x\"}")));
        Seen callback = seen.get(0);
        assertNull(callback.authorization());
        assertEquals("{\"parse\":[]}", callback.json().getAsJsonObject("data").get("allowed_mentions").toString());
        assertNull(seen.get(1).authorization());
        assertEquals("{\"parse\":[]}", seen.get(1).json().get("allowed_mentions").toString());
        for (Seen request : seen) assertFalse(request.body().contains(TOKEN));
    }

    @Test
    void webhookSendIsAnonymousAndSuppressesMentions() throws Exception {
        String content = "@everyone " + "x".repeat(2500);
        await(rest.webhook("https://discord.com/api/webhooks/111/abc-DEF_9?thread_id=77", "  Discord\nClyde  ",
                "https://mc-heads.net/head/abc/128", content));
        Seen request = seen.get(0);
        assertNull(request.authorization());
        assertEquals("POST", request.method());
        assertEquals("/api/v10/webhooks/111/abc-DEF_9", request.path());
        assertEquals("wait=true&thread_id=77", request.query());
        JsonObject body = request.json();
        assertEquals("{\"parse\":[]}", body.get("allowed_mentions").toString());
        assertEquals(2000, body.get("content").getAsString().length());
        assertEquals("https://mc-heads.net/head/abc/128", body.get("avatar_url").getAsString());
        String username = body.get("username").getAsString();
        assertFalse(username.toLowerCase().contains("discord"));
        assertFalse(username.toLowerCase().contains("clyde"));
        assertFalse(username.contains("\n"));
        assertFalse(request.body().contains(TOKEN));
    }

    @Test
    void webhookNameRules() {
        assertEquals("", DiscordRest.webhookName(null));
        assertEquals("", DiscordRest.webhookName(" \u0000 "));
        assertEquals(80, DiscordRest.webhookName("a".repeat(200)).length());
        assertEquals("Steve", DiscordRest.webhookName("Steve"));
    }

    @Test
    void rejectsUnsafeWebhookUrlsWithoutSending() {
        List<String> bad = List.of(
                "http://discord.com/api/webhooks/1/abc",
                "https://evil.example/api/webhooks/1/abc",
                "https://discord.com.evil.example/api/webhooks/1/abc",
                "https://user@discord.com/api/webhooks/1/abc",
                "https://discord.com:8443/api/webhooks/1/abc",
                "https://discord.com/api/channels/1/messages",
                "https://discord.com/api/webhooks/1/abc?wait=false",
                "not a url",
                "");
        for (String url : bad) {
            assertInstanceOf(IllegalArgumentException.class, failure(rest.webhook(url, "n", null, "hi")), url);
        }
        assertInstanceOf(IllegalArgumentException.class, failure(rest.webhook("https://discord.com/api/webhooks/1/abc", "n", null, "  ")));
        assertTrue(seen.isEmpty());
    }

    @Test
    void rejectsInvalidPathsAndMethods() {
        for (String path : List.of("channels/1", "//evil.example/x", "/channels/../x", "/a b", "/x\r\nHost: y", "/x#frag")) {
            assertInstanceOf(IllegalArgumentException.class, failure(rest.request("GET", path, null)), path);
        }
        assertInstanceOf(IllegalArgumentException.class, failure(rest.request("TRACE", "/gateway", null)));
        assertTrue(seen.isEmpty());
    }

    @Test
    void missingTokenOnlyBlocksAuthenticatedRoutes() throws Exception {
        try (DiscordRest anonymous = new DiscordRest(" ", api(), 20)) {
            assertInstanceOf(IllegalStateException.class, failure(anonymous.request("GET", "/users/@me", null)));
            await(anonymous.webhook("https://discord.com/api/webhooks/1/abc", null, null, "hi"));
            assertEquals(1, seen.size());
            assertNull(seen.get(0).authorization());
        }
    }

    @Test
    void routeRateLimitRetriesAfterRetryAfter() throws Exception {
        replies.add(new Reply(429, "{\"message\":\"slow\",\"retry_after\":0.3,\"global\":false}", Map.of("Retry-After", "1"), 0));
        replies.add(Reply.ok("{\"ok\":true}"));
        JsonElement result = await(rest.request("GET", "/guilds/5/roles", null));
        assertTrue(result.getAsJsonObject().get("ok").getAsBoolean());
        assertEquals(2, seen.size());
        long gap = TimeUnit.NANOSECONDS.toMillis(seen.get(1).at() - seen.get(0).at());
        assertTrue(gap >= 280 && gap < 900, "gap " + gap);
    }

    @Test
    void exhaustedRemainingWaitsForResetAndBucketHashIsShared() throws Exception {
        replies.add(new Reply(200, "{}", Map.of("X-RateLimit-Bucket", "abc", "X-RateLimit-Remaining", "0", "X-RateLimit-Reset-After", "0.3"), 0));
        await(rest.request("GET", "/channels/9/pins", null));
        replies.add(new Reply(200, "{}", Map.of("X-RateLimit-Bucket", "abc", "X-RateLimit-Remaining", "5", "X-RateLimit-Reset-After", "1"), 0));
        await(rest.request("GET", "/channels/9/pins", null));
        long gap = TimeUnit.NANOSECONDS.toMillis(seen.get(1).at() - seen.get(0).at());
        assertTrue(gap >= 280, "gap " + gap);

        replies.add(new Reply(200, "{}", Map.of("X-RateLimit-Bucket", "shared", "X-RateLimit-Remaining", "5", "X-RateLimit-Reset-After", "1"), 0));
        await(rest.request("GET", "/channels/9/webhooks", null));
        replies.add(new Reply(200, "{}", Map.of("X-RateLimit-Bucket", "shared", "X-RateLimit-Remaining", "0", "X-RateLimit-Reset-After", "0.3"), 0));
        await(rest.request("GET", "/channels/9/invites", null));
        await(rest.request("GET", "/channels/9/webhooks", null));
        long sharedGap = TimeUnit.NANOSECONDS.toMillis(seen.get(4).at() - seen.get(3).at());
        assertTrue(sharedGap >= 280, "routes with one bucket hash share the limit, gap " + sharedGap);

        await(rest.request("GET", "/channels/10/messages/1", null));
        long otherMajor = TimeUnit.NANOSECONDS.toMillis(seen.get(5).at() - seen.get(4).at());
        assertTrue(otherMajor < 250, "other channel must not wait, gap " + otherMajor);
    }

    @Test
    void globalRateLimitPausesOtherAuthenticatedRoutes() throws Exception {
        replies.add(new Reply(429, "{\"message\":\"global\",\"retry_after\":0.4,\"global\":true}", Map.of("X-RateLimit-Global", "true"), 0));
        CountDownLatch applied = new CountDownLatch(1);
        rest.rateLimitApplied = applied::countDown;
        CompletableFuture<JsonElement> first = rest.request("GET", "/guilds/1", null);
        assertTrue(applied.await(5, TimeUnit.SECONDS), "client never applied the global 429");
        CompletableFuture<JsonElement> second = rest.request("GET", "/guilds/2", null);
        CompletableFuture<JsonElement> anonymous = rest.webhook("https://discord.com/api/webhooks/3/tok", "n", null, "hi");
        await(first);
        await(second);
        await(anonymous);
        long start = seen.get(0).at();
        for (Seen request : seen.subList(1, seen.size())) {
            long gap = TimeUnit.NANOSECONDS.toMillis(request.at() - start);
            if (request.authorization() != null) assertTrue(gap >= 380, request.path() + " gap " + gap);
        }
        Seen webhook = seen.stream().filter(request -> request.authorization() == null).findFirst().orElseThrow();
        assertTrue(TimeUnit.NANOSECONDS.toMillis(webhook.at() - start) < 350, "webhooks are not bound by the bot global limit");
    }

    @Test
    void requestsOnOneRouteAreSequentialAndOrdered() throws Exception {
        List<CompletableFuture<JsonElement>> futures = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            replies.add(new Reply(200, "{\"n\":" + i + "}", Map.of(), 30));
            JsonObject body = new JsonObject();
            body.addProperty("content", "m" + i);
            futures.add(rest.request("POST", "/channels/7/messages", body));
        }
        for (int i = 0; i < 5; i++) assertEquals(i, await(futures.get(i)).getAsJsonObject().get("n").getAsInt());
        for (int i = 0; i < 5; i++) assertEquals("m" + i, seen.get(i).json().get("content").getAsString());
    }

    @Test
    void serverErrorsRetryOnlyIdempotentMethods() throws Exception {
        replies.add(new Reply(502, "{}", Map.of(), 0));
        replies.add(new Reply(500, "{}", Map.of(), 0));
        replies.add(Reply.ok("{\"ok\":true}"));
        assertTrue(await(rest.request("GET", "/guilds/1/members/2", null)).getAsJsonObject().get("ok").getAsBoolean());
        assertEquals(3, seen.size());

        replies.add(new Reply(500, "{\"message\":\"boom\",\"code\":0}", Map.of(), 0));
        Throwable error = failure(rest.request("POST", "/channels/1/messages", JsonParser.parseString("{\"content\":\"x\"}")));
        DiscordRest.DiscordRestException http = assertInstanceOf(DiscordRest.DiscordRestException.class, error);
        assertEquals(500, http.status());
        assertEquals(4, seen.size());
    }

    @Test
    void clientErrorsExposeStatusAndCodeWithoutSecrets() {
        replies.add(new Reply(403, "{\"message\":\"Missing Access\",\"code\":50001}", Map.of(), 0));
        Throwable error = failure(rest.request("POST", "/interactions/1/very-secret-interaction/callback", JsonParser.parseString("{\"type\":1}")));
        DiscordRest.DiscordRestException http = assertInstanceOf(DiscordRest.DiscordRestException.class, error);
        assertEquals(403, http.status());
        assertEquals(50001, http.code());
        assertFalse(http.getMessage().contains("very-secret-interaction"));
        assertFalse(http.getMessage().contains(TOKEN));
        assertTrue(http.getMessage().contains("Missing Access"));
    }

    @Test
    void unauthorizedTokenFailsLaterAuthenticatedRequestsFast() throws Exception {
        replies.add(new Reply(401, "{\"message\":\"401: Unauthorized\",\"code\":0}", Map.of(), 0));
        failure(rest.request("GET", "/users/@me", null));
        assertInstanceOf(IllegalStateException.class, failure(rest.request("GET", "/guilds/1", null)));
        await(rest.webhook("https://discord.com/api/webhooks/1/abc", "n", null, "hi"));
        assertEquals(2, seen.size());
    }

    @Test
    void closeFailsQueuedRequestsAndRejectsNewOnes() throws Exception {
        replies.add(new Reply(200, "{}", Map.of(), 300));
        CompletableFuture<JsonElement> inFlight = rest.request("GET", "/channels/1/pins", null);
        CompletableFuture<JsonElement> queued = rest.request("GET", "/channels/1/pins", null);
        waitForRequests(1);
        rest.close();
        assertInstanceOf(IllegalStateException.class, failure(queued));
        assertTrue(inFlight.isCompletedExceptionally());
        assertInstanceOf(IllegalStateException.class, failure(rest.request("GET", "/gateway", null)));
        assertEquals(1, seen.size());
    }

    @Test
    void queueIsBounded() {
        replies.add(new Reply(200, "{}", Map.of(), 500));
        List<CompletableFuture<JsonElement>> futures = new ArrayList<>();
        for (int i = 0; i < 250; i++) futures.add(rest.request("GET", "/channels/1/pins", null));
        long rejected = futures.stream().filter(CompletableFuture::isCompletedExceptionally).count();
        assertEquals(50, rejected);
    }

    private void waitForRequests(int count) throws InterruptedException {
        assertTrue(arrivals.tryAcquire(count, 5, TimeUnit.SECONDS), "server saw " + seen.size() + " requests");
    }
}
