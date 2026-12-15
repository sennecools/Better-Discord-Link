package com.betterdiscordlink.transport.discord;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiscordTransportTest {
    private static final String GUILD = "100000000000000001";
    private static final String CHANNEL = "100000000000000002";
    private static final String CONSOLE = "100000000000000003";
    private static final String APP = "100000000000000004";
    private static final String BOT = "100000000000000005";
    private static final String ALICE = "111111111111111111";
    private static final UUID STEVE = UUID.fromString("00000000-0000-0000-0000-000000000001");

    record Call(String method, String path, JsonElement body) {
    }

    static final class FakeRest implements DiscordTransport.Rest {
        final List<Call> calls = new ArrayList<>();
        final List<String[]> webhooks = new ArrayList<>();
        final Map<String, JsonElement> responses = new HashMap<>();
        final Set<String> failing = new java.util.HashSet<>();
        boolean closed;

        @Override
        public CompletableFuture<JsonElement> request(String method, String path, JsonElement body) {
            calls.add(new Call(method, path, body));
            if (failing.contains(path)) {
                return CompletableFuture.failedFuture(new IllegalStateException("HTTP 403"));
            }
            return CompletableFuture.completedFuture(responses.getOrDefault(path, JsonNull.INSTANCE));
        }

        @Override
        public CompletableFuture<JsonElement> webhook(String url, String username, String content) {
            webhooks.add(new String[]{url, username, content});
            return CompletableFuture.completedFuture(JsonNull.INSTANCE);
        }

        @Override
        public void close() {
            closed = true;
        }

        List<Call> to(String prefix) {
            return calls.stream().filter(c -> c.path().startsWith(prefix)).toList();
        }
    }

    static final class FakeSocket implements DiscordTransport.Socket {
        BiConsumer<String, JsonObject> dispatch;
        boolean started;
        boolean closed;

        @Override
        public void start() {
            started = true;
        }

        @Override
        public void close() {
            closed = true;
        }

        void fire(String type, String json) {
            dispatch.accept(type, JsonParser.parseString(json).getAsJsonObject());
        }
    }

    private FakeHost host;
    private FakeRest rest;
    private FakeSocket socket;
    private DiscordTransport transport;

    @BeforeEach
    void setUp() {
        host = new FakeHost();
        host.config.mode = "discord";
        host.config.botToken = "token";
        host.config.guildId = GUILD;
        host.config.channelId = CHANNEL;
        host.config.consoleChannelId = CONSOLE;
        host.config.serverId = "atm10";
        host.config.displayName = "ATM10";
        rest = new FakeRest();
        socket = new FakeSocket();
        transport = create();
    }

    private DiscordTransport create() {
        return new DiscordTransport(host, () -> rest, dispatch -> {
            socket.dispatch = dispatch;
            return socket;
        }, Runnable::run, new Random(3), System::currentTimeMillis);
    }

    @Test
    void startAnnouncesWelcomeAndEmptySnapshotOnFreshInstall() {
        transport.start();
        assertTrue(socket.started);
        JsonObject welcome = host.last("welcome");
        assertEquals("atm10", welcome.get("serverId").getAsString());
        assertEquals(DiscordTransport.SESSION, welcome.get("session").getAsString());
        assertEquals(0, welcome.get("currentRevision").getAsLong());
        assertEquals(0, host.last("state.snapshot").get("revision").getAsLong());
        assertEquals(0, host.snapshot.revision());
        assertFalse(transport.connected());
    }

    @Test
    void missingTokenStaysLocalButStillServesIdentity() {
        host.config.botToken = "";
        transport = create();
        transport.start();
        assertNull(socket.dispatch);
        assertNotNull(host.last("welcome"));
        assertFalse(transport.send("chat.minecraft", chat("hi")));
        assertTrue(transport.send("challenge.reserve", count(2)));
        assertEquals(2, host.last("challenge.reserved").getAsJsonArray("challenges").size());
    }

    @Test
    void readyRegistersGuildCommandsOnceAndDisconnectNotifiesBridge() {
        transport.start();
        ready();
        assertTrue(transport.connected());
        List<Call> registrations = rest.to("/applications/" + APP + "/guilds/" + GUILD + "/commands");
        assertEquals(1, registrations.size());
        assertEquals("PUT", registrations.get(0).method());
        JsonArray commands = registrations.get(0).body().getAsJsonArray();
        assertEquals("verify", commands.get(0).getAsJsonObject().get("name").getAsString());
        assertEquals("list", commands.get(1).getAsJsonObject().get("name").getAsString());
        socket.fire(Gateway.DISCONNECTED, "{}");
        assertFalse(transport.connected());
        assertEquals(1, host.disconnects);
        socket.fire(Gateway.DISCONNECTED, "{}");
        assertEquals(1, host.disconnects);
        int welcomes = host.of("welcome").size();
        ready();
        assertEquals(welcomes + 1, host.of("welcome").size());
        assertEquals(1, rest.to("/applications/").size());
    }

    @Test
    void verifyLinksBoundChallengeAndRepliesEphemerally() {
        transport.start();
        ready();
        transport.send("challenge.reserve", count(1));
        JsonObject challenge = host.last("challenge.reserved").getAsJsonArray("challenges").get(0).getAsJsonObject();
        JsonObject bind = new JsonObject();
        bind.addProperty("challengeId", challenge.get("challengeId").getAsString());
        bind.addProperty("uuid", STEVE.toString());
        bind.addProperty("username", "Steve");
        bind.addProperty("expiresAt", challenge.get("expiresAt").getAsLong());
        transport.send("challenge.bind", bind);

        socket.fire("INTERACTION_CREATE", interaction("verify", challenge.get("code").getAsString()));

        var link = host.snapshot.links().get(STEVE);
        assertNotNull(link);
        assertEquals(ALICE, link.discordId());
        assertEquals(Set.of("42"), link.roles());
        Call reply = rest.to("/interactions/").get(0);
        assertEquals("/interactions/900/tok/callback", reply.path());
        JsonObject data = reply.body().getAsJsonObject().getAsJsonObject("data");
        assertEquals(64, data.get("flags").getAsInt());
        assertEquals(0, data.getAsJsonObject("allowed_mentions").getAsJsonArray("parse").size());
        assertTrue(data.get("content").getAsString().contains("Steve"));
    }

    @Test
    void verifyRejectsMalformedAndForeignGuildCommands() {
        transport.start();
        ready();
        socket.fire("INTERACTION_CREATE", interaction("verify", "12ab"));
        socket.fire("INTERACTION_CREATE", interaction("verify", "123456").replace(GUILD, "999"));
        assertEquals(2, rest.to("/interactions/").size());
        assertTrue(host.of("state.delta").isEmpty());
    }

    @Test
    void listShowsLatestStatus() {
        transport.start();
        ready();
        socket.fire("INTERACTION_CREATE", interaction("list", null));
        assertTrue(content(rest.to("/interactions/").get(0)).contains("unknown"));
        JsonObject status = JsonParser.parseString("{\"online\":2,\"max\":20,\"players\":[\"zed\",\"_amy_\"]}").getAsJsonObject();
        transport.send("server.status", status);
        socket.fire("INTERACTION_CREATE", interaction("list", null));
        assertEquals("**2/20** online: \\_amy\\_, zed", content(rest.to("/interactions/").get(1)));
    }

    @Test
    void discordChatIsRelayedWithoutEchoes() {
        transport.start();
        ready();
        socket.fire("GUILD_CREATE", "{\"id\":\"" + GUILD + "\",\"roles\":[{\"id\":\"42\",\"name\":\"Admin\",\"color\":16733525,\"position\":5},"
                + "{\"id\":\"43\",\"name\":\"Top\",\"color\":0,\"position\":9}],\"channels\":[{\"id\":\"" + CHANNEL + "\",\"name\":\"mc-chat\"}]}");
        socket.fire("MESSAGE_CREATE", message("hello <@" + BOT + ">", "\"author\":{\"id\":\"" + ALICE + "\",\"username\":\"alice\"}",
                ",\"mentions\":[{\"id\":\"" + BOT + "\",\"username\":\"Bridge\"}]"));
        JsonObject chat = host.last("chat.discord");
        assertEquals(ALICE, chat.get("discordId").getAsString());
        assertEquals("Ally", chat.get("author").getAsString());
        assertEquals("Top", chat.get("roleName").getAsString());
        assertEquals("#ff5555", chat.get("roleColor").getAsString());
        assertEquals("hello @Bridge", chat.get("text").getAsString());
        assertEquals("mc-chat", chat.get("channelName").getAsString());

        socket.fire("MESSAGE_CREATE", message("echo", "\"webhook_id\":\"7\",\"author\":{\"id\":\"7\",\"username\":\"hook\"}", ""));
        socket.fire("MESSAGE_CREATE", message("bot", "\"author\":{\"id\":\"8\",\"username\":\"b\",\"bot\":true}", ""));
        socket.fire("MESSAGE_CREATE", message("self", "\"author\":{\"id\":\"" + BOT + "\",\"username\":\"me\"}", ""));
        socket.fire("MESSAGE_CREATE", message("elsewhere", "\"author\":{\"id\":\"" + ALICE + "\",\"username\":\"alice\"}", "").replace(CHANNEL, "5"));
        assertEquals(1, host.of("chat.discord").size());
    }

    @Test
    void discordRepliesCarryTheReferencedAuthorAndText() {
        transport.start();
        ready();
        socket.fire("GUILD_CREATE", "{\"id\":\"" + GUILD + "\",\"roles\":[],\"channels\":[{\"id\":\"" + CHANNEL + "\",\"name\":\"mc-chat\"}]}");
        socket.fire("MESSAGE_CREATE", message("yes!", "\"author\":{\"id\":\"" + ALICE + "\",\"username\":\"alice\"}",
                ",\"referenced_message\":{\"id\":\"0\",\"content\":\"is **this** fixed <@" + ALICE + ">?\","
                        + "\"author\":{\"id\":\"8\",\"username\":\"senne1009\",\"global_name\":\"Senne\"},"
                        + "\"mentions\":[{\"id\":\"" + ALICE + "\",\"username\":\"alice\"}]}"));
        JsonObject reply = host.last("chat.discord");
        assertEquals("Senne", reply.get("replyToAuthor").getAsString());
        assertEquals("is **this** fixed @alice?", reply.get("replyToText").getAsString());

        socket.fire("MESSAGE_CREATE", message("plain", "\"author\":{\"id\":\"" + ALICE + "\",\"username\":\"alice\"}",
                ",\"referenced_message\":null"));
        JsonObject plain = host.last("chat.discord");
        assertFalse(plain.has("replyToAuthor"));
        assertFalse(plain.has("replyToText"));
    }

    @Test
    void minecraftChatUsesWebhookWhenConfiguredOtherwiseBotMessage() {
        transport.start();
        assertTrue(transport.send("chat.minecraft", chat("@everyone **hi**")));
        Call post = rest.to("/channels/" + CHANNEL + "/messages").get(0);
        assertEquals("[Owner] **Steve**: @everyone \\*\\*hi\\*\\*", content(post));
        assertEquals(0, post.body().getAsJsonObject().getAsJsonObject("allowed_mentions").getAsJsonArray("parse").size());

        host.config.webhookUrl = "https://discord.com/api/webhooks/1/abc";
        transport.send("chat.minecraft", chat("yo"));
        assertEquals(1, rest.webhooks.size());
        assertEquals("[Owner] Steve", rest.webhooks.get(0)[1]);
        assertEquals("yo", rest.webhooks.get(0)[2]);
    }

    @Test
    void relaysColouredRankAndFtbDisplayNameWithoutDuplicates() {
        transport.start();
        JsonObject data = chat("yo");
        data.addProperty("rank", "&c[Owner]");
        data.addProperty("displayName", "[Owner] Steve");
        host.config.webhookUrl = "https://discord.com/api/webhooks/1/abc";
        transport.send("chat.minecraft", data);
        assertEquals("[Owner] Steve", rest.webhooks.get(0)[1]);

        data.addProperty("rank", "§cOwner");
        data.addProperty("displayName", "&7Steve");
        transport.send("chat.minecraft", data);
        assertEquals("[Owner] Steve", rest.webhooks.get(1)[1]);

        data.addProperty("rank", "&#ff8800[Owner]");
        transport.send("chat.minecraft", data);
        assertEquals("[Owner] Steve", rest.webhooks.get(2)[1]);
    }

    @Test
    void channelRelayNeverShowsRawCodesOrDoubleBrackets() {
        JsonObject data = chat("yo");
        data.addProperty("rank", "&c[Owner]");
        data.addProperty("displayName", "[Owner] Steve");
        transport.start();
        transport.send("chat.minecraft", data);
        assertEquals("[Owner] **Steve**: yo", content(rest.to("/channels/" + CHANNEL + "/messages").get(0)));
    }

    @Test
    void lifecycleEventsGoOutBeforeGatewayIsReady() {
        JsonObject starting = new JsonObject();
        starting.addProperty("event", "starting");
        assertTrue(transport.send("server.event", starting));
        assertEquals("🟡 Server is starting", content(rest.to("/channels/" + CHANNEL + "/messages").get(0)));
    }

    @Test
    void consoleOnlyWhenEnabled() {
        transport.start();
        JsonObject batch = JsonParser.parseString("{\"lines\":[\"[INFO] a\",\"[INFO] b\"]}").getAsJsonObject();
        transport.send("console.batch", batch);
        assertTrue(rest.to("/channels/" + CONSOLE).isEmpty());
        host.config.console = true;
        transport.send("console.batch", batch);
        assertEquals("```\n[INFO] a\n[INFO] b\n```", content(rest.to("/channels/" + CONSOLE + "/messages").get(0)));
    }

    @Test
    void memberRolesAndBansSyncForLinkedUsers() {
        transport.start();
        linkSteve();
        socket.fire("GUILD_MEMBER_UPDATE", "{\"guild_id\":\"" + GUILD + "\",\"user\":{\"id\":\"" + ALICE + "\"},\"roles\":[\"1\",\"2\"]}");
        assertEquals(Set.of("1", "2"), host.snapshot.links().get(STEVE).roles());
        socket.fire("GUILD_BAN_ADD", "{\"guild_id\":\"" + GUILD + "\",\"user\":{\"id\":\"" + ALICE + "\"}}");
        assertTrue(host.snapshot.bans().contains(ALICE));
        socket.fire("GUILD_MEMBER_REMOVE", "{\"guild_id\":\"" + GUILD + "\",\"user\":{\"id\":\"" + ALICE + "\"}}");
        assertTrue(host.snapshot.links().get(STEVE).roles().isEmpty());
        socket.fire("GUILD_BAN_REMOVE", "{\"guild_id\":\"999\",\"user\":{\"id\":\"" + ALICE + "\"}}");
        assertTrue(host.snapshot.bans().contains(ALICE));
    }

    @Test
    void readyRefreshAppliesCompleteListingsAndIgnoresFailedOnes() {
        transport.start();
        linkSteve();
        rest.responses.put("/guilds/" + GUILD + "/members?limit=1000", JsonParser.parseString(
                "[{\"user\":{\"id\":\"" + ALICE + "\"},\"roles\":[\"7\"]}]"));
        rest.failing.add("/guilds/" + GUILD + "/bans?limit=1000");
        ready();
        assertEquals(Set.of("7"), host.snapshot.links().get(STEVE).roles());
        assertFalse(host.snapshot.bans().contains(ALICE));

        rest.failing.clear();
        rest.responses.put("/guilds/" + GUILD + "/members?limit=1000", JsonParser.parseString("[]"));
        rest.responses.put("/guilds/" + GUILD + "/bans?limit=1000", JsonParser.parseString(
                "[{\"user\":{\"id\":\"" + ALICE + "\"},\"reason\":null}]"));
        socket.fire("RESUMED", "{}");
        assertTrue(host.snapshot.links().get(STEVE).roles().isEmpty());
        assertTrue(host.snapshot.bans().contains(ALICE));
    }

    @Test
    void resyncResendsSnapshotAndCloseShutsDownResources() {
        transport.start();
        int snapshots = host.of("state.snapshot").size();
        assertTrue(transport.send("state.resync", new JsonObject()));
        assertEquals(snapshots + 1, host.of("state.snapshot").size());
        assertFalse(transport.send("bogus", new JsonObject()));
        transport.close();
        assertTrue(socket.closed);
        assertTrue(rest.closed);
        assertFalse(transport.send("state.resync", new JsonObject()));
    }

    private void linkSteve() {
        transport.send("challenge.reserve", count(1));
        JsonObject challenge = host.last("challenge.reserved").getAsJsonArray("challenges").get(0).getAsJsonObject();
        JsonObject bind = new JsonObject();
        bind.addProperty("challengeId", challenge.get("challengeId").getAsString());
        bind.addProperty("uuid", STEVE.toString());
        bind.addProperty("username", "Steve");
        transport.send("challenge.bind", bind);
        socket.fire("INTERACTION_CREATE", interaction("verify", challenge.get("code").getAsString()));
        assertNotNull(host.snapshot.links().get(STEVE));
    }

    private void ready() {
        socket.fire("READY", "{\"session_id\":\"s\",\"application\":{\"id\":\"" + APP + "\"},\"user\":{\"id\":\"" + BOT + "\"}}");
    }

    private static String interaction(String name, String code) {
        String options = code == null ? "" : ",\"options\":[{\"name\":\"code\",\"type\":3,\"value\":\"" + code + "\"}]";
        return "{\"id\":\"900\",\"token\":\"tok\",\"type\":2,\"guild_id\":\"" + GUILD + "\",\"member\":{\"roles\":[\"42\"],"
                + "\"user\":{\"id\":\"" + ALICE + "\",\"username\":\"alice\"}},\"data\":{\"name\":\"" + name + "\"" + options + "}}";
    }

    private static String message(String content, String author, String extra) {
        return "{\"id\":\"1\",\"type\":0,\"guild_id\":\"" + GUILD + "\",\"channel_id\":\"" + CHANNEL + "\",\"content\":\"" + content + "\","
                + author + ",\"member\":{\"nick\":\"Ally\",\"roles\":[\"42\",\"43\"]}" + extra + "}";
    }

    private static JsonObject chat(String text) {
        JsonObject data = new JsonObject();
        data.addProperty("uuid", STEVE.toString());
        data.addProperty("name", "Steve");
        data.addProperty("rank", "Owner");
        data.addProperty("text", text);
        data.addProperty("global", true);
        data.addProperty("kind", "chat");
        return data;
    }

    private static JsonObject count(int n) {
        JsonObject data = new JsonObject();
        data.addProperty("count", n);
        return data;
    }

    private static String content(Call call) {
        JsonObject body = call.body().getAsJsonObject();
        JsonObject data = body.has("data") ? body.getAsJsonObject("data") : body;
        return data.get("content").getAsString();
    }
}
