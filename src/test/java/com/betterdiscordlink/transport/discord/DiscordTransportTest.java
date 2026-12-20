package com.betterdiscordlink.transport.discord;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
    private static final String BOB = "222222222222222222";
    private static final String VERIFIED = "100000000000000006";
    private static final UUID STEVE = UUID.fromString("00000000-0000-0000-0000-000000000001");

    record Call(String method, String path, JsonElement body) {
    }

    static final class FakeRest implements DiscordTransport.Rest {
        final List<Call> calls = new ArrayList<>();
        final List<String[]> webhooks = new ArrayList<>();
        final Map<String, JsonElement> responses = new HashMap<>();
        final Map<String, Throwable> failures = new HashMap<>();
        final Set<String> failing = new java.util.HashSet<>();
        boolean closed;

        @Override
        public CompletableFuture<JsonElement> request(String method, String path, JsonElement body) {
            calls.add(new Call(method, path, body));
            if (failures.containsKey(path)) {
                return CompletableFuture.failedFuture(failures.get(path));
            }
            if (failing.contains(path)) {
                return CompletableFuture.failedFuture(new IllegalStateException("HTTP 403"));
            }
            return CompletableFuture.completedFuture(responses.getOrDefault(path, JsonNull.INSTANCE));
        }

        @Override
        public CompletableFuture<JsonElement> webhook(String url, String username, String avatarUrl, String content) {
            webhooks.add(new String[]{url, username, content, avatarUrl});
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

    static final class FakeProfiles implements DiscordTransport.Profiles {
        final Map<String, MojangProfiles.Profile> known = new HashMap<>();
        final List<String> lookups = new ArrayList<>();
        boolean failing;
        boolean closed;

        @Override
        public CompletableFuture<Optional<MojangProfiles.Profile>> lookup(String name) {
            lookups.add(name);
            if (failing) {
                return CompletableFuture.failedFuture(new IOException("offline"));
            }
            return CompletableFuture.completedFuture(Optional.ofNullable(known.get(name.toLowerCase())));
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    private FakeHost host;
    private FakeProfiles profiles;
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
        profiles = new FakeProfiles();
        socket = new FakeSocket();
        transport = create();
    }

    private DiscordTransport create() {
        return new DiscordTransport(host, () -> rest, dispatch -> {
            socket.dispatch = dispatch;
            return socket;
        }, Runnable::run, new Random(3), System::currentTimeMillis, () -> profiles);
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
        assertEquals("unlink", commands.get(1).getAsJsonObject().get("name").getAsString());
        assertEquals("list", commands.get(2).getAsJsonObject().get("name").getAsString());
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
        assertEquals("1", chat.get("messageId").getAsString());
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
        assertEquals("0", reply.get("replyToId").getAsString());
        assertEquals("Senne", reply.get("replyToAuthor").getAsString());
        assertEquals("is **this** fixed @alice?", reply.get("replyToText").getAsString());

        socket.fire("MESSAGE_CREATE", message("plain", "\"author\":{\"id\":\"" + ALICE + "\",\"username\":\"alice\"}",
                ",\"referenced_message\":null"));
        JsonObject plain = host.last("chat.discord");
        assertFalse(plain.has("replyToAuthor"));
        assertFalse(plain.has("replyToText"));
    }

    @Test
    void discordAttachmentsCarryClickableLinksOnlyForHttpUrls() {
        transport.start();
        ready();
        socket.fire("GUILD_CREATE", "{\"id\":\"" + GUILD + "\",\"roles\":[],\"channels\":[{\"id\":\"" + CHANNEL + "\",\"name\":\"mc-chat\"}]}");
        socket.fire("MESSAGE_CREATE", message("pic", "\"author\":{\"id\":\"" + ALICE + "\",\"username\":\"alice\"}",
                ",\"attachments\":[{\"filename\":\"a.png\",\"url\":\"https://cdn.discordapp.com/a.png\"},"
                        + "{\"filename\":\"b.png\",\"url\":\"ftp://x/b.png\"},{\"filename\":\"c.png\"}]"));
        JsonObject chat = host.last("chat.discord");
        assertEquals(3, chat.getAsJsonArray("attachments").size());
        var links = chat.getAsJsonArray("attachmentLinks");
        assertEquals(1, links.size());
        assertEquals("a.png", links.get(0).getAsJsonObject().get("name").getAsString());
        assertEquals("https://cdn.discordapp.com/a.png", links.get(0).getAsJsonObject().get("url").getAsString());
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
        assertEquals("https://mc-heads.net/head/00000000000000000000000000000001/128", rest.webhooks.get(0)[3]);
    }

    @Test
    void websiteChatPostsOnceThroughTheBotWithoutMentionsOrEcho() {
        host.config.webhookUrl = "https://discord.com/api/webhooks/1/abc";
        transport.start();
        ready();
        UUID id = UUID.fromString("e49d5617-cdfe-4fd8-a1bd-e40cd535590a");
        assertEquals("sent", transport.sendWebsite(id, "Ally", "@everyone <@" + ALICE + ">").join());
        assertEquals("sent", transport.sendWebsite(id, "Ally", "duplicate").join());
        List<Call> posts = rest.to("/channels/" + CHANNEL + "/messages");
        assertEquals(1, posts.size());
        JsonObject body = posts.getFirst().body().getAsJsonObject();
        assertTrue(body.get("content").getAsString().startsWith("[Website] **Ally**: @everyone "));
        assertTrue(body.get("enforce_nonce").getAsBoolean());
        assertEquals(22, body.get("nonce").getAsString().length());
        JsonObject mentions = body.getAsJsonObject("allowed_mentions");
        assertTrue(mentions.getAsJsonArray("parse").isEmpty());
        assertFalse(mentions.get("replied_user").getAsBoolean());
        assertTrue(rest.webhooks.isEmpty());

        socket.fire("MESSAGE_CREATE", message("website echo", "\"author\":{\"id\":\"" + BOT + "\",\"username\":\"Bridge\"}", ""));
        assertTrue(host.of("chat.discord").isEmpty());
    }

    @Test
    void websiteChatDistinguishesUnsupportedRejectedAndUncertainDiscordDelivery() {
        host.config.channelId = "";
        assertEquals("game_only", transport.sendWebsite(UUID.randomUUID(), "Ally", "hello").join());
        assertTrue(rest.calls.isEmpty());

        host.config.channelId = CHANNEL;
        String path = "/channels/" + CHANNEL + "/messages";
        rest.failures.put(path, new DiscordRest.DiscordRestException(path, 403, JsonNull.INSTANCE));
        assertEquals("partial", transport.sendWebsite(UUID.randomUUID(), "Ally", "hello").join());
        rest.failures.put(path, new IOException("connection ended before Discord replied"));
        assertEquals("ambiguous", transport.sendWebsite(UUID.randomUUID(), "Ally", "hello").join());
        assertEquals(2, rest.calls.size());
    }

    @Test
    void discordPrimaryRoleColorUsesHierarchyAndSnowflakeOrder() {
        transport.start();
        socket.fire("GUILD_CREATE", "{\"id\":\"" + GUILD + "\",\"roles\":["
                + "{\"id\":\"43\",\"name\":\"Newer\",\"color\":16777215,\"position\":5},"
                + "{\"id\":\"42\",\"name\":\"Older\",\"colors\":{\"primary_color\":1193046},\"position\":5}]}");
        socket.fire("MESSAGE_CREATE", message("hello", "\"author\":{\"id\":\"" + ALICE + "\",\"username\":\"alice\"}",
                "").replace("[\"42\",\"43\"]", "[\"43\",\"42\"]"));
        JsonObject chat = host.last("chat.discord");
        assertEquals("Older", chat.get("roleName").getAsString());
        assertEquals("#123456", chat.get("roleColor").getAsString());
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

    @Test
    void avatarStyleSelectsIsometricHeadOrFlatFace() {
        String uuid = STEVE.toString();
        assertEquals("https://mc-heads.net/head/00000000000000000000000000000001/128", DiscordTransport.avatarUrl(uuid, "3d"));
        assertEquals("https://mc-heads.net/avatar/00000000000000000000000000000001/128", DiscordTransport.avatarUrl(uuid, "2d"));
        assertNull(DiscordTransport.avatarUrl("00000000-0000-0000-0000-000000000000", "3d"));
        assertNull(DiscordTransport.avatarUrl("not-a-uuid", "3d"));

        host.config.webhookUrl = "https://discord.com/api/webhooks/1/abc";
        host.config.avatarStyle = "2d";
        transport.start();
        transport.send("chat.minecraft", chat("yo"));
        assertEquals("https://mc-heads.net/avatar/00000000000000000000000000000001/128", rest.webhooks.get(0)[3]);
    }

    @Test
    void registersOnlineAndStaffCommands() {
        transport.start();
        ready();
        JsonArray commands = rest.to("/applications/").get(0).body().getAsJsonArray();
        List<String> names = new ArrayList<>();
        commands.forEach(c -> names.add(c.getAsJsonObject().get("name").getAsString()));
        assertEquals(List.of("verify", "unlink", "list", "online", "staff-verify", "staff-unverify"), names);
        assertEquals("32", commands.get(4).getAsJsonObject().get("default_member_permissions").getAsString());
    }

    @Test
    void onlineShowsPlayersAndPerformance() {
        transport.start();
        ready();
        JsonObject status = JsonParser.parseString(
                "{\"online\":2,\"max\":20,\"players\":[\"Steve\",\"alex\"],\"tps\":19.8,\"mspt\":12.3}").getAsJsonObject();
        transport.send("server.status", status);
        socket.fire("INTERACTION_CREATE", interaction("online", null));
        String text = content(rest.to("/interactions/").get(0));
        assertTrue(text.contains("**2/20** online: alex, Steve"), text);
        assertTrue(text.contains("TPS **19.8**") && text.contains("MSPT **12.3**"), text);
    }

    @Test
    void verifyGrantsConfiguredVerifiedRole() {
        host.config.verifiedRoleId = VERIFIED;
        transport.start();
        ready();
        linkSteve();
        Call grant = rest.to("/guilds/" + GUILD + "/members/" + ALICE + "/roles/").get(0);
        assertEquals("PUT", grant.method());
        assertEquals("/guilds/" + GUILD + "/members/" + ALICE + "/roles/" + VERIFIED, grant.path());
    }

    @Test
    void verifiedRoleFailureIsReportedAfterPendingStatus() {
        host.config.verifiedRoleId = VERIFIED;
        rest.failures.put("/guilds/" + GUILD + "/members/" + ALICE + "/roles/" + VERIFIED,
                new IllegalStateException("HTTP 403"));
        transport.start();
        ready();
        linkSteve();
        Call reply = rest.to("/interactions/").get(0);
        assertTrue(content(reply).contains("pending"), content(reply));
        Call update = rest.to("/webhooks/").get(0);
        assertTrue(content(update).contains("failed"), content(update));
    }

    @Test
    void chatWithGlobalDisabledIsNotRelayedToDiscord() {
        transport.start();
        host.config.webhookUrl = "https://discord.com/api/webhooks/1/abc";
        JsonObject data = chat("hidden");
        data.addProperty("global", false);
        assertTrue(transport.send("chat.minecraft", data));
        assertTrue(rest.to("/channels/" + CHANNEL + "/messages").isEmpty());
        assertTrue(rest.webhooks.isEmpty());
        host.config.webhookUrl = "";
        assertTrue(transport.send("chat.minecraft", data));
        assertTrue(rest.to("/channels/" + CHANNEL + "/messages").isEmpty());
    }

    @Test
    void selfUnlinkRequiresConfirmationAndRemovesVerifiedRole() {
        host.config.verifiedRoleId = VERIFIED;
        transport.start();
        ready();
        linkSteve();
        socket.fire("INTERACTION_CREATE", interaction("unlink", null));
        assertNotNull(host.snapshot.links().get(STEVE));
        Call prompt = rest.to("/interactions/").get(rest.to("/interactions/").size() - 1);
        JsonObject data = prompt.body().getAsJsonObject().getAsJsonObject("data");
        assertTrue(content(prompt).contains("Unlink your Discord account from **Steve**"), content(prompt));
        JsonArray buttons = data.getAsJsonArray("components").get(0).getAsJsonObject().getAsJsonArray("components");
        assertEquals("bdl:unlink:confirm", buttons.get(0).getAsJsonObject().get("custom_id").getAsString());
        assertEquals("bdl:unlink:cancel", buttons.get(1).getAsJsonObject().get("custom_id").getAsString());

        socket.fire("INTERACTION_CREATE", componentInteraction("bdl:unlink:cancel"));
        assertNotNull(host.snapshot.links().get(STEVE));

        socket.fire("INTERACTION_CREATE", componentInteraction("bdl:unlink:confirm"));
        assertNull(host.snapshot.links().get(STEVE));
        List<Call> role = rest.to("/guilds/" + GUILD + "/members/" + ALICE + "/roles/" + VERIFIED);
        assertEquals(List.of("PUT", "DELETE"), role.stream().map(Call::method).toList());
    }

    @Test
    void staffCommandsRejectRegularMembers() {
        transport.start();
        ready();
        socket.fire("INTERACTION_CREATE", staffInteraction("staff-verify", "0", "[]", "Steve", BOB));
        assertTrue(content(rest.to("/interactions/").get(0)).contains("staff"));
        assertTrue(profiles.lookups.isEmpty());
        assertTrue(host.of("state.delta").isEmpty());
    }

    @Test
    void staffVerifyResolvesMojangProfileLinksAndGrantsRole() {
        host.config.verifiedRoleId = VERIFIED;
        host.config.staffRoleIds = List.of("77");
        profiles.known.put("steve", new MojangProfiles.Profile(STEVE, "Steve"));
        transport.start();
        ready();
        socket.fire("INTERACTION_CREATE", staffInteraction("staff-verify", "0", "[\"77\"]", "steve", BOB));

        Call deferred = rest.to("/interactions/").get(0);
        assertEquals(5, deferred.body().getAsJsonObject().get("type").getAsInt());
        assertEquals(List.of("steve"), profiles.lookups);
        var link = host.snapshot.links().get(STEVE);
        assertNotNull(link);
        assertEquals(BOB, link.discordId());
        assertEquals("Steve", link.lastName());
        assertEquals(Set.of("5"), link.roles());
        Call followUp = rest.to("/webhooks/").get(0);
        assertEquals("PATCH", followUp.method());
        assertEquals("/webhooks/" + APP + "/tok/messages/@original", followUp.path());
        assertTrue(content(followUp).contains("Linked **Steve**"));
        assertEquals("PUT", rest.to("/guilds/" + GUILD + "/members/" + BOB + "/roles/" + VERIFIED).get(0).method());
    }

    @Test
    void staffVerifyReportsUnknownPlayerAndMojangOutage() {
        transport.start();
        ready();
        socket.fire("INTERACTION_CREATE", staffInteraction("staff-verify", "8", "[]", "Nobody", BOB));
        assertTrue(content(rest.to("/webhooks/").get(0)).contains("No Minecraft account"));
        profiles.failing = true;
        socket.fire("INTERACTION_CREATE", staffInteraction("staff-verify", "8", "[]", "Steve", BOB));
        assertTrue(content(rest.to("/webhooks/").get(1)).contains("Could not reach Mojang"));
        socket.fire("INTERACTION_CREATE", staffInteraction("staff-verify", "8", "[]", "bad name!", BOB));
        assertEquals(2, profiles.lookups.size());
        assertTrue(host.snapshot.links().isEmpty());
    }

    @Test
    void staffUnverifyRemovesLinkAndVerifiedRole() {
        host.config.verifiedRoleId = VERIFIED;
        transport.start();
        ready();
        linkSteve();
        socket.fire("INTERACTION_CREATE", staffInteraction("staff-unverify", "32", "[]", "steve", null));
        assertNull(host.snapshot.links().get(STEVE));
        assertEquals("link_remove", host.last("state.delta").get("kind").getAsString());
        assertTrue(content(rest.to("/interactions/").get(rest.to("/interactions/").size() - 1)).contains("Unlinked **Steve**"));
        List<Call> role = rest.to("/guilds/" + GUILD + "/members/" + ALICE + "/roles/" + VERIFIED);
        assertEquals(List.of("PUT", "DELETE"), role.stream().map(Call::method).toList());
        assertTrue(profiles.lookups.isEmpty());
    }

    @Test
    void closeStopsProfileLookups() {
        transport.start();
        transport.close();
        assertTrue(profiles.closed);
    }

    private static String staffInteraction(String name, String permissions, String roles, String minecraft, String user) {
        List<String> options = new ArrayList<>();
        if (minecraft != null) {
            options.add("{\"name\":\"minecraft\",\"type\":3,\"value\":\"" + minecraft + "\"}");
        }
        if (user != null) {
            options.add("{\"name\":\"user\",\"type\":6,\"value\":\"" + user + "\"}");
        }
        String resolved = user == null ? "" : ",\"resolved\":{\"members\":{\"" + user + "\":{\"roles\":[\"5\"]}}}";
        return "{\"id\":\"901\",\"token\":\"tok\",\"type\":2,\"guild_id\":\"" + GUILD + "\",\"member\":{\"permissions\":\""
                + permissions + "\",\"roles\":" + roles + ",\"user\":{\"id\":\"" + ALICE + "\",\"username\":\"alice\"}},"
                + "\"data\":{\"name\":\"" + name + "\",\"options\":[" + String.join(",", options) + "]" + resolved + "}}";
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

    private static String componentInteraction(String customId) {
        return "{\"id\":\"902\",\"token\":\"tok2\",\"type\":3,\"guild_id\":\"" + GUILD + "\",\"member\":{\"roles\":[\"42\"],"
                + "\"user\":{\"id\":\"" + ALICE + "\",\"username\":\"alice\"}},\"data\":{\"custom_id\":\""
                + customId + "\",\"component_type\":2}}";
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
