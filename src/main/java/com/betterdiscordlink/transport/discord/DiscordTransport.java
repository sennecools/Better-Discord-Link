package com.betterdiscordlink.transport.discord;

import com.betterdiscordlink.bridge.Bridge;
import com.betterdiscordlink.bridge.Transport;
import com.betterdiscordlink.config.Config;
import com.betterdiscordlink.core.IdentitySnapshot;
import com.betterdiscordlink.core.RankText;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;

public final class DiscordTransport implements Transport {
    private static final int REPLY_TEXT_LIMIT = 256;
    static final int POOL_SIZE = 8;
    static final String SESSION = "discord";
    private static final System.Logger LOG = System.getLogger("betterdiscordlink");
    private static final int EPHEMERAL = 1 << 6;
    private static final int PAGE = 1000;
    private static final Pattern CODE = Pattern.compile("\\d{6}");
    private static final long CLOSE_GRACE_MS = 5_000L;
    private static final int ADMINISTRATOR = 3;
    private static final int MANAGE_GUILD = 5;
    private static final String NIL_UUID = "00000000-0000-0000-0000-000000000000";
    private static final int WEBSITE_POST_HISTORY = 4096;
    private static final Map<Bridge, DiscordTransport> STANDALONE = new ConcurrentHashMap<>();

    interface Host {
        Config config();

        IdentitySnapshot snapshot();

        void receive(String type, JsonObject data);

        void disconnected();
    }

    interface Rest {
        CompletableFuture<JsonElement> request(String method, String path, JsonElement body);

        CompletableFuture<JsonElement> webhook(String url, String username, String avatarUrl, String content);

        void close();
    }

    interface Profiles {
        CompletableFuture<Optional<MojangProfiles.Profile>> lookup(String name);

        void close();
    }

    interface Socket {
        void start();

        void close();
    }

    private record Role(long id, String name, int color, int position) {
        boolean above(Role other) {
            return other == null || position > other.position
                    || position == other.position && Long.compareUnsigned(id, other.id) < 0;
        }
    }

    private final Host host;
    private final Function<BiConsumer<String, JsonObject>, Socket> socketFactory;
    private final Executor worker;
    private final LocalAuthority authority;
    private final Set<CompletableFuture<?>> inflight = ConcurrentHashMap.newKeySet();
    private final Map<String, Role> roles = new HashMap<>();
    private final Map<String, String> channels = new HashMap<>();
    private final Map<UUID, CompletableFuture<String>> websitePosts = new LinkedHashMap<>();

    private final Rest rest;
    private final Profiles profiles;
    private Bridge owner;
    private volatile Socket socket;
    private volatile boolean ready;
    private volatile boolean closed;
    private String applicationId;
    private String botUserId;
    private boolean commandsRegistered;
    private JsonObject status;
    private CompletableFuture<?> consoleTail = CompletableFuture.completedFuture(null);

    public DiscordTransport(Bridge bridge) {
        this(bridge, configured(bridge.config()) ? new DiscordRest(bridge.config().botToken) : null);
    }

    private DiscordTransport(Bridge bridge, DiscordRest client) {
        this(hostOf(bridge),
                () -> restOf(client),
                dispatch -> socketOf(new Gateway(bridge.config().botToken, dispatch, client)),
                Executors.newSingleThreadExecutor(task -> {
                    Thread thread = new Thread(task, "BetterDiscordLink Discord");
                    thread.setDaemon(true);
                    return thread;
                }),
                new SecureRandom(),
                System::currentTimeMillis,
                MojangProfiles::new);
        owner = bridge;
    }

    DiscordTransport(Host host, Supplier<Rest> rest, Function<BiConsumer<String, JsonObject>, Socket> socket,
                     Executor worker, Random random, LongSupplier clock, Supplier<Profiles> profiles) {
        this.host = host;
        this.rest = configured(host.config()) ? rest.get() : null;
        this.profiles = this.rest == null ? null : profiles.get();
        this.socketFactory = socket;
        this.worker = worker;
        this.authority = new LocalAuthority(host::snapshot, host::receive, clock, random);
    }

    @Override
    public void start() {
        if (rest == null) {
            LOG.log(System.Logger.Level.ERROR, "Discord mode needs botToken and guildId; Discord features stay offline");
        } else {
            socket = socketFactory.apply((type, data) -> post(() -> dispatch(type, data)));
        }
        post(this::announce);
        Socket current = socket;
        if (current != null) {
            current.start();
        }
        if (owner != null && rest != null) {
            STANDALONE.put(owner, this);
        }
    }

    @Override
    public boolean send(String type, JsonObject data) {
        if (closed || type == null) {
            return false;
        }
        JsonObject d = data == null ? new JsonObject() : data.deepCopy();
        return switch (type) {
            case "challenge.reserve" -> post(() -> authority.reserve(Json.num(d, "count", POOL_SIZE)));
            case "challenge.bind" -> post(() -> bind(d));
            case "challenge.cancel" -> post(() -> authority.cancel(Json.str(d, "challengeId")));
            case "state.resync" -> post(authority::announce);
            case "ping" -> post(() -> host.receive("pong", pong(d)));
            case "server.status" -> post(() -> status = d);
            case "sync.result", "hello" -> true;
            case "chat.minecraft" -> rest != null && post(() -> relayChat(d));
            case "server.event" -> rest != null && post(() -> relayEvent(d));
            case "console.batch" -> rest != null && post(() -> relayConsole(d));
            default -> false;
        };
    }

    @Override
    public boolean connected() {
        return ready && !closed;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        ready = false;
        if (owner != null) {
            STANDALONE.remove(owner, this);
        }
        long deadline = System.currentTimeMillis() + CLOSE_GRACE_MS;
        if (worker instanceof ExecutorService service) {
            service.shutdown();
            try {
                service.awaitTermination(CLOSE_GRACE_MS, TimeUnit.MILLISECONDS);
                CompletableFuture.allOf(inflight.toArray(CompletableFuture[]::new))
                        .get(Math.max(1, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception ignored) {
                // a failed or slow final message must not block shutdown
            }
        }
        Socket currentSocket = socket;
        if (currentSocket != null) {
            currentSocket.close();
        }
        if (rest != null) {
            rest.close();
        }
        if (profiles != null) {
            profiles.close();
        }
    }

    private boolean post(Runnable task) {
        try {
            worker.execute(() -> {
                try {
                    task.run();
                } catch (RuntimeException e) {
                    LOG.log(System.Logger.Level.WARNING, "Discord transport task failed", e);
                }
            });
            return true;
        } catch (RejectedExecutionException e) {
            return false;
        }
    }

    private void announce() {
        Config config = host.config();
        String serverId = blank(config.serverId) ? SESSION : config.serverId;
        JsonObject welcome = new JsonObject();
        welcome.addProperty("protocolVersion", 1);
        welcome.addProperty("serverId", serverId);
        welcome.addProperty("displayName", blank(config.displayName) ? serverId : config.displayName);
        welcome.addProperty("session", SESSION);
        welcome.addProperty("currentRevision", authority.revision());
        welcome.addProperty("globalChatEnabled", config.globalChat);
        welcome.addProperty("verificationRequired", config.verificationRequired);
        welcome.addProperty("discordInvite", config.discordInvite == null ? "" : config.discordInvite);
        welcome.addProperty("challengePoolSize", POOL_SIZE);
        host.receive("welcome", welcome);
        authority.announce();
    }

    private void bind(JsonObject data) {
        UUID uuid;
        try {
            uuid = UUID.fromString(String.valueOf(Json.str(data, "uuid")));
        } catch (IllegalArgumentException e) {
            return;
        }
        authority.bind(Json.str(data, "challengeId"), uuid, Json.str(data, "username"), Json.num(data, "expiresAt", 0));
    }

    private static JsonObject pong(JsonObject ping) {
        JsonObject pong = new JsonObject();
        pong.addProperty("ts", Json.num(ping, "ts", System.currentTimeMillis()));
        return pong;
    }

    private void dispatch(String type, JsonObject d) {
        if (closed || type == null) {
            return;
        }
        switch (type) {
            case "READY" -> {
                applicationId = Json.str(Json.obj(d, "application"), "id");
                botUserId = Json.str(Json.obj(d, "user"), "id");
                online();
                registerCommands();
            }
            case "RESUMED" -> online();
            case Gateway.DISCONNECTED -> {
                boolean was = ready;
                ready = false;
                if (was) {
                    host.disconnected();
                }
            }
            case "GUILD_CREATE" -> guild(d);
            case "GUILD_ROLE_CREATE", "GUILD_ROLE_UPDATE" -> {
                if (ours(d)) {
                    putRole(Json.obj(d, "role"));
                }
            }
            case "GUILD_ROLE_DELETE" -> {
                if (ours(d)) {
                    roles.remove(Json.str(d, "role_id"));
                }
            }
            case "CHANNEL_CREATE", "CHANNEL_UPDATE" -> {
                if (ours(d)) {
                    putChannel(d);
                }
            }
            case "INTERACTION_CREATE" -> interaction(d);
            case "MESSAGE_CREATE" -> message(d);
            case "GUILD_MEMBER_ADD", "GUILD_MEMBER_UPDATE" -> {
                String id = Json.str(Json.obj(d, "user"), "id");
                if (ours(d) && id != null) {
                    authority.roles(id, Json.strings(Json.arr(d, "roles")));
                    authority.ban(id, false);
                }
            }
            case "GUILD_MEMBER_REMOVE" -> {
                String id = Json.str(Json.obj(d, "user"), "id");
                if (ours(d) && id != null) {
                    authority.roles(id, List.of());
                }
            }
            case "GUILD_BAN_ADD", "GUILD_BAN_REMOVE" -> {
                String id = Json.str(Json.obj(d, "user"), "id");
                if (ours(d) && id != null) {
                    authority.ban(id, type.equals("GUILD_BAN_ADD"));
                }
            }
            default -> {
            }
        }
    }

    private void online() {
        ready = true;
        announce();
        refreshMembers();
    }

    private boolean ours(JsonObject d) {
        return host.config().guildId.equals(Json.str(d, "guild_id"));
    }

    private void guild(JsonObject d) {
        if (!host.config().guildId.equals(Json.str(d, "id"))) {
            return;
        }
        roles.clear();
        for (JsonElement role : Json.arr(d, "roles")) {
            if (role.isJsonObject()) {
                putRole(role.getAsJsonObject());
            }
        }
        for (JsonElement channel : Json.arr(d, "channels")) {
            if (channel.isJsonObject()) {
                putChannel(channel.getAsJsonObject());
            }
        }
    }

    private void putRole(JsonObject role) {
        String id = Json.str(role, "id");
        if (id != null) {
            long legacyColor = Json.num(role, "color", 0);
            int color = (int) Json.num(Json.obj(role, "colors"), "primary_color", legacyColor);
            roles.put(id, new Role(Long.parseUnsignedLong(id), String.valueOf(Json.str(role, "name")), color,
                    (int) Json.num(role, "position", 0)));
        }
    }

    private void putChannel(JsonObject channel) {
        String id = Json.str(channel, "id");
        String name = Json.str(channel, "name");
        if (id != null && name != null) {
            channels.put(id, name);
        }
    }

    private void registerCommands() {
        String guildId = host.config().guildId;
        if (commandsRegistered || applicationId == null) {
            return;
        }
        JsonObject code = new JsonObject();
        code.addProperty("type", 3);
        code.addProperty("name", "code");
        code.addProperty("description", "The 6-digit code shown when you joined the Minecraft server");
        code.addProperty("required", true);
        code.addProperty("min_length", 6);
        code.addProperty("max_length", 6);
        JsonArray options = new JsonArray();
        options.add(code);
        JsonArray commands = new JsonArray();
        commands.add(command("verify", "Link your Minecraft account", options));
        JsonArray unlinkOptions = new JsonArray();
        unlinkOptions.add(option(5, "confirm", "Skip the confirmation prompt", false));
        commands.add(command("unlink", "Unlink your Minecraft account", unlinkOptions));
        commands.add(command("list", "Show who is online on the Minecraft server", null));
        commands.add(command("online", "Show online players and server performance", null));
        JsonArray staffVerify = new JsonArray();
        staffVerify.add(option(3, "minecraft", "Minecraft username", true));
        staffVerify.add(option(6, "user", "Discord member to link", true));
        commands.add(staffOnly(command("staff-verify", "Link a Minecraft account to a Discord member", staffVerify)));
        JsonArray staffUnverify = new JsonArray();
        staffUnverify.add(option(3, "minecraft", "Minecraft username to unlink", false));
        staffUnverify.add(option(6, "user", "Discord member to unlink", false));
        commands.add(staffOnly(command("staff-unverify", "Remove a Minecraft account link", staffUnverify)));
        call("PUT", "/applications/" + applicationId + "/guilds/" + guildId + "/commands", commands, result -> commandsRegistered = true);
    }

    private static JsonObject command(String name, String description, JsonArray options) {
        JsonObject command = new JsonObject();
        command.addProperty("type", 1);
        command.addProperty("name", name);
        command.addProperty("description", description);
        command.addProperty("dm_permission", false);
        if (options != null) {
            command.add("options", options);
        }
        return command;
    }

    private static JsonObject option(int type, String name, String description, boolean required) {
        JsonObject option = new JsonObject();
        option.addProperty("type", type);
        option.addProperty("name", name);
        option.addProperty("description", description);
        option.addProperty("required", required);
        return option;
    }

    /** Hidden from regular members by default unless staff roles are configured, since those need to see it. */
    private JsonObject staffOnly(JsonObject command) {
        if (host.config().staffRoleIds.isEmpty()) {
            command.addProperty("default_member_permissions", String.valueOf(1L << MANAGE_GUILD));
        }
        return command;
    }

    private void refreshMembers() {
        if (authority.linkedDiscordIds().isEmpty()) {
            return;
        }
        String guild = "/guilds/" + host.config().guildId;
        collect(guild + "/members", new HashMap<>(), null, members -> {
            for (String id : authority.linkedDiscordIds()) {
                JsonObject member = members.get(id);
                authority.roles(id, member == null ? List.of() : Json.strings(Json.arr(member, "roles")));
            }
        });
        collect(guild + "/bans", new HashMap<>(), null, bans -> {
            for (String id : authority.linkedDiscordIds()) {
                authority.ban(id, bans.containsKey(id));
            }
        });
    }

    private void collect(String path, Map<String, JsonObject> found, String after, Consumer<Map<String, JsonObject>> done) {
        call("GET", path + "?limit=" + PAGE + (after == null ? "" : "&after=" + after), null, result -> {
            if (result == null || !result.isJsonArray()) {
                LOG.log(System.Logger.Level.WARNING, "Discord returned an unexpected listing for " + path);
                return;
            }
            JsonArray page = result.getAsJsonArray();
            String last = null;
            for (JsonElement element : page) {
                String id = element.isJsonObject() ? Json.str(Json.obj(element.getAsJsonObject(), "user"), "id") : null;
                if (id != null) {
                    found.put(id, element.getAsJsonObject());
                    last = id;
                }
            }
            if (page.size() >= PAGE && last != null) {
                collect(path, found, last, done);
            } else {
                done.accept(found);
            }
        });
    }

    private void interaction(JsonObject d) {
        String id = Json.str(d, "id");
        String token = Json.str(d, "token");
        long kind = Json.num(d, "type", 0);
        if ((kind != 2 && kind != 3) || id == null || token == null) {
            return;
        }
        JsonObject data = Json.obj(d, "data");
        JsonObject member = Json.obj(d, "member");
        String userId = Json.str(Json.obj(member, "user"), "id");
        if (!ours(d) || userId == null) {
            reply(id, token, "This command only works in the server's Discord.", true);
            return;
        }
        if (kind == 3) {
            component(id, token, userId, data);
            return;
        }
        switch (String.valueOf(Json.str(data, "name"))) {
            case "verify" -> verify(id, token, userId, member, data);
            case "unlink" -> selfUnlink(id, token, userId, data);
            case "list" -> reply(id, token, playerList(), false);
            case "online" -> reply(id, token, onlineSummary(), false);
            case "staff-verify", "staff-unverify" -> {
                if (!staff(member)) {
                    reply(id, token, "You need a staff role or the Manage Server permission to use this command.", true);
                } else if ("staff-verify".equals(Json.str(data, "name"))) {
                    staffVerify(id, token, data);
                } else {
                    staffUnverify(id, token, data);
                }
            }
            default -> {
            }
        }
    }

    private void component(String id, String token, String userId, JsonObject data) {
        String customId = Json.str(data, "custom_id");
        if ("bdl:unlink:cancel".equals(customId)) {
            reply(id, token, "Unlink cancelled.", true);
        } else if ("bdl:unlink:confirm".equals(customId)) {
            unlinkAndReply(id, token, authority.unlink(link -> link.discordId().equals(userId)));
        }
    }

    private boolean staff(JsonObject member) {
        String permissions = Json.str(member, "permissions");
        if (permissions != null && permissions.matches("\\d{1,40}")) {
            BigInteger bits = new BigInteger(permissions);
            if (bits.testBit(ADMINISTRATOR) || bits.testBit(MANAGE_GUILD)) {
                return true;
            }
        }
        List<String> roles = Json.strings(Json.arr(member, "roles"));
        return host.config().staffRoleIds.stream().anyMatch(roles::contains);
    }

    private static String optionValue(JsonObject data, String name) {
        for (JsonElement option : Json.arr(data, "options")) {
            if (option.isJsonObject() && name.equals(Json.str(option.getAsJsonObject(), "name"))) {
                String value = Json.str(option.getAsJsonObject(), "value");
                return value == null ? null : value.strip();
            }
        }
        return null;
    }

    private static boolean optionBoolean(JsonObject data, String name) {
        for (JsonElement option : Json.arr(data, "options")) {
            if (option.isJsonObject() && name.equals(Json.str(option.getAsJsonObject(), "name"))) {
                JsonElement value = option.getAsJsonObject().get("value");
                return value instanceof JsonPrimitive primitive && primitive.isBoolean() && primitive.getAsBoolean();
            }
        }
        return false;
    }

    private void staffVerify(String id, String token, JsonObject data) {
        String name = optionValue(data, "minecraft");
        String discordId = optionValue(data, "user");
        JsonObject target = Json.obj(Json.obj(Json.obj(data, "resolved"), "members"), String.valueOf(discordId));
        if (!MojangProfiles.validName(name)) {
            reply(id, token, "That is not a valid Minecraft username.", true);
            return;
        }
        if (discordId == null || target == null) {
            reply(id, token, "That user is not a member of this Discord server.", true);
            return;
        }
        List<String> roles = Json.strings(Json.arr(target, "roles"));
        defer(id, token);
        profiles.lookup(name).whenComplete((profile, error) -> post(() -> {
            if (error != null) {
                LOG.log(System.Logger.Level.WARNING, "Mojang profile lookup failed: " + rootMessage(error));
                followUp(token, "Could not reach Mojang to look up that player. Try again in a moment.");
            } else if (profile.isEmpty()) {
                followUp(token, "No Minecraft account is named **" + DiscordText.escape(name) + "**.");
            } else {
                MojangProfiles.Profile found = profile.get();
                LocalAuthority.Verification result = authority.assign(found.uuid(), found.name(), discordId, roles);
                if (result.outcome() == LocalAuthority.Outcome.LINKED) {
                    followUpWithRole(token, "Linked **" + DiscordText.escape(found.name()) + "** to <@" + discordId + ">.",
                            "PUT", discordId, "Verified role added.");
                } else {
                    followUp(token, switch (result.outcome()) {
                        case ALREADY_LINKED -> "That Minecraft account or Discord member is already linked. Unlink it first.";
                        case BANNED -> "That Discord member is banned.";
                        default -> "Linking is temporarily unavailable. Try again in a moment.";
                    });
                }
            }
        }));
    }

    private void staffUnverify(String id, String token, JsonObject data) {
        String name = optionValue(data, "minecraft");
        String discordId = optionValue(data, "user");
        if (discordId != null) {
            unlinkAndReply(id, token, authority.unlink(link -> link.discordId().equals(discordId)));
            return;
        }
        if (!MojangProfiles.validName(name)) {
            reply(id, token, "Give a Minecraft username or a Discord member to unlink.", true);
            return;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        if (host.snapshot().links().values().stream().anyMatch(link -> link.lastName().toLowerCase(Locale.ROOT).equals(lower))) {
            unlinkAndReply(id, token, authority.unlink(link -> link.lastName().toLowerCase(Locale.ROOT).equals(lower)));
            return;
        }
        defer(id, token);
        profiles.lookup(name).whenComplete((profile, error) -> post(() -> {
            if (error != null) {
                LOG.log(System.Logger.Level.WARNING, "Mojang profile lookup failed: " + rootMessage(error));
                followUp(token, "Could not reach Mojang to look up that player. Try again in a moment.");
                return;
            }
            UUID uuid = profile.map(MojangProfiles.Profile::uuid).orElse(null);
            List<IdentitySnapshot.Link> removed = uuid == null ? List.of() : authority.unlink(link -> link.uuid().equals(uuid));
            followUpUnlinked(token, removed);
        }));
    }

    private void selfUnlink(String id, String token, String userId, JsonObject data) {
        if (optionBoolean(data, "confirm")) {
            unlinkAndReply(id, token, authority.unlink(link -> link.discordId().equals(userId)));
            return;
        }
        List<IdentitySnapshot.Link> links = host.snapshot().links().values().stream()
                .filter(link -> link.discordId().equals(userId))
                .toList();
        if (links.isEmpty()) {
            reply(id, token, "Your Discord account is not linked to a Minecraft account.", true);
            return;
        }
        List<String> names = new ArrayList<>();
        for (IdentitySnapshot.Link link : links) {
            names.add("**" + DiscordText.escape(link.lastName().isEmpty() ? link.uuid().toString() : link.lastName()) + "**");
        }
        JsonArray components = new JsonArray();
        JsonObject row = new JsonObject();
        row.addProperty("type", 1);
        JsonArray buttons = new JsonArray();
        buttons.add(button(4, "bdl:unlink:confirm", "Confirm unlink"));
        buttons.add(button(2, "bdl:unlink:cancel", "Cancel"));
        row.add("components", buttons);
        components.add(row);
        reply(id, token, "Unlink your Discord account from " + String.join(", ", names)
                + "? This also removes your verified role.", true, components);
    }

    private static JsonObject button(int style, String customId, String label) {
        JsonObject button = new JsonObject();
        button.addProperty("type", 2);
        button.addProperty("style", style);
        button.addProperty("label", label);
        button.addProperty("custom_id", customId);
        return button;
    }

    private void unlinkAndReply(String id, String token, List<IdentitySnapshot.Link> removed) {
        if (removed.isEmpty()) {
            reply(id, token, "No linked account matched.", true);
            return;
        }
        String base = unlinkedMessage(removed);
        List<String> removals = roleRemovals(removed);
        if (removals.isEmpty()) {
            reply(id, token, base, true);
            return;
        }
        reply(id, token, base + " Verified role sync is pending.", true);
        for (String target : removals) {
            syncVerifiedRole("DELETE", target, ok -> followUp(token, ok
                    ? base + " Verified role removed from <@" + target + ">."
                    : base + " Verified role sync failed; check the bot's role permissions or remove the role manually."));
        }
    }

    private void followUpUnlinked(String token, List<IdentitySnapshot.Link> removed) {
        if (removed.isEmpty()) {
            followUp(token, "No linked account matched.");
            return;
        }
        String base = unlinkedMessage(removed);
        List<String> removals = roleRemovals(removed);
        if (removals.isEmpty()) {
            followUp(token, base);
            return;
        }
        followUp(token, base + " Verified role sync is pending.");
        for (String target : removals) {
            syncVerifiedRole("DELETE", target, ok -> followUp(token, ok
                    ? base + " Verified role removed from <@" + target + ">."
                    : base + " Verified role sync failed; check the bot's role permissions or remove the role manually."));
        }
    }

    private String unlinkedMessage(List<IdentitySnapshot.Link> removed) {
        List<String> names = new ArrayList<>();
        for (IdentitySnapshot.Link link : removed) {
            names.add("**" + DiscordText.escape(link.lastName().isEmpty() ? link.uuid().toString() : link.lastName()) + "**");
        }
        return "Unlinked " + String.join(", ", names) + ".";
    }

    private List<String> roleRemovals(List<IdentitySnapshot.Link> removed) {
        if (blank(host.config().verifiedRoleId)) {
            return List.of();
        }
        Set<String> stillLinked = authority.linkedDiscordIds();
        List<String> targets = new ArrayList<>();
        for (IdentitySnapshot.Link link : removed) {
            if (!stillLinked.contains(link.discordId()) && !targets.contains(link.discordId())) {
                targets.add(link.discordId());
            }
        }
        return targets;
    }

    private void replyWithRole(String id, String token, String base, String method, String discordId, String success) {
        if (blank(host.config().verifiedRoleId)) {
            reply(id, token, base, true);
            return;
        }
        reply(id, token, base + " Verified role sync is pending.", true);
        syncVerifiedRole(method, discordId, ok -> followUp(token, ok
                ? base + " " + success
                : base + " Verified role sync failed; check the bot's role permissions or update the role manually."));
    }

    private void followUpWithRole(String token, String base, String method, String discordId, String success) {
        if (blank(host.config().verifiedRoleId)) {
            followUp(token, base);
            return;
        }
        followUp(token, base + " Verified role sync is pending.");
        syncVerifiedRole(method, discordId, ok -> followUp(token, ok
                ? base + " " + success
                : base + " Verified role sync failed; check the bot's role permissions or update the role manually."));
    }

    private void syncVerifiedRole(String method, String discordId, Consumer<Boolean> onResult) {
        Config config = host.config();
        if (blank(config.verifiedRoleId) || rest == null) {
            post(() -> onResult.accept(true));
            return;
        }
        String path = "/guilds/" + config.guildId + "/members/" + discordId + "/roles/" + config.verifiedRoleId;
        track(rest.request(method, path, null), method + " verified role")
                .whenComplete((result, error) -> post(() -> onResult.accept(error == null)));
    }

    private void verify(String id, String token, String userId, JsonObject member, JsonObject data) {
        String code = null;
        for (JsonElement option : Json.arr(data, "options")) {
            if (option.isJsonObject() && "code".equals(Json.str(option.getAsJsonObject(), "name"))) {
                code = Json.str(option.getAsJsonObject(), "value");
            }
        }
        code = code == null ? "" : code.strip();
        if (!CODE.matcher(code).matches()) {
            reply(id, token, "Enter the 6-digit code shown when you joined the Minecraft server.", true);
            return;
        }
        LocalAuthority.Verification result = authority.verify(userId, code, Json.strings(Json.arr(member, "roles")));
        String base = switch (result.outcome()) {
            case LINKED -> "Linked to **" + DiscordText.escape(result.name()) + "**. You can join the server now.";
            case INVALID -> "That code is invalid or expired. Join the server again to get a new code.";
            case RATE_LIMITED -> "Too many attempts. Try again in a minute.";
            case ALREADY_LINKED -> "Your Discord account is already linked to another Minecraft account.";
            case BANNED -> "You cannot link an account right now.";
            case UNAVAILABLE -> "Linking is temporarily unavailable. Try again in a moment.";
        };
        if (result.outcome() == LocalAuthority.Outcome.LINKED) {
            replyWithRole(id, token, base, "PUT", userId, "Verified role added.");
        } else {
            reply(id, token, base, true);
        }
    }

    private String playerList() {
        if (status == null) {
            return "The server status is unknown right now.";
        }
        List<String> players = Json.strings(Json.arr(status, "players"));
        long online = Json.num(status, "online", players.size());
        long max = Json.num(status, "max", 0);
        if (players.isEmpty()) {
            return "No players online (" + online + "/" + max + ").";
        }
        List<String> names = new ArrayList<>();
        players.stream().sorted(String.CASE_INSENSITIVE_ORDER).forEach(name -> names.add(DiscordText.escape(name)));
        return DiscordText.clip("**" + online + "/" + max + "** online: " + String.join(", ", names), DiscordText.LIMIT);
    }

    private String onlineSummary() {
        if (status == null) {
            return "The server status is unknown right now.";
        }
        String performance = String.format(Locale.ROOT, "TPS **%.1f** · MSPT **%.1f**",
                Json.dbl(status, "tps", 0), Json.dbl(status, "mspt", 0));
        return DiscordText.clip(playerList() + "\n" + performance, DiscordText.LIMIT);
    }

    private void defer(String id, String token) {
        JsonObject data = new JsonObject();
        data.addProperty("flags", EPHEMERAL);
        JsonObject body = new JsonObject();
        body.addProperty("type", 5);
        body.add("data", data);
        call("POST", "/interactions/" + id + "/" + token + "/callback", body, result -> {
        });
    }

    private void followUp(String token, String content) {
        if (applicationId == null) {
            return;
        }
        call("PATCH", "/webhooks/" + applicationId + "/" + token + "/messages/@original", messageBody(content), result -> {
        });
    }

    private void reply(String id, String token, String content, boolean ephemeral) {
        reply(id, token, content, ephemeral, null);
    }

    private void reply(String id, String token, String content, boolean ephemeral, JsonArray components) {
        JsonObject data = new JsonObject();
        data.addProperty("content", content);
        if (ephemeral) {
            data.addProperty("flags", EPHEMERAL);
        }
        data.add("allowed_mentions", noMentions());
        if (components != null) {
            data.add("components", components);
        }
        JsonObject body = new JsonObject();
        body.addProperty("type", 4);
        body.add("data", data);
        call("POST", "/interactions/" + id + "/" + token + "/callback", body, result -> {
        });
    }

    private void message(JsonObject d) {
        Config config = host.config();
        JsonObject author = Json.obj(d, "author");
        String authorId = Json.str(author, "id");
        if (!ours(d) || !config.channelId.equals(Json.str(d, "channel_id")) || Json.str(d, "webhook_id") != null
                || authorId == null || authorId.equals(botUserId) || Json.bool(author, "bot") || Json.bool(author, "system")) {
            return;
        }
        long kind = Json.num(d, "type", 0);
        if (kind != 0 && kind != 19) {
            return;
        }
        JsonObject member = Json.obj(d, "member");
        Map<String, String> users = new HashMap<>();
        for (JsonElement mention : Json.arr(d, "mentions")) {
            if (mention.isJsonObject()) {
                JsonObject user = mention.getAsJsonObject();
                String id = Json.str(user, "id");
                if (id != null) {
                    users.put(id, displayName(user, Json.obj(user, "member")));
                }
            }
        }
        Map<String, String> roleNames = new HashMap<>();
        roles.forEach((id, role) -> roleNames.put(id, role.name()));
        String text = DiscordText.render(Json.str(d, "content"), users, roleNames, channels);
        JsonArray attachments = new JsonArray();
        JsonArray attachmentLinks = new JsonArray();
        for (JsonElement attachment : Json.arr(d, "attachments")) {
            JsonObject file = attachment.isJsonObject() ? attachment.getAsJsonObject() : null;
            String name = file == null ? null : Json.str(file, "filename");
            if (name == null) {
                continue;
            }
            attachments.add(name);
            String url = Json.str(file, "url");
            if (url != null && (url.startsWith("https://") || url.startsWith("http://"))) {
                JsonObject link = new JsonObject();
                link.addProperty("name", name);
                link.addProperty("url", url);
                attachmentLinks.add(link);
            }
        }
        if (text.isEmpty() && attachments.isEmpty()) {
            return;
        }
        JsonObject out = new JsonObject();
        out.addProperty("messageId", Json.str(d, "id"));
        out.addProperty("discordId", authorId);
        out.addProperty("author", displayName(author, member));
        Role top = null;
        Role colored = null;
        for (String roleId : Json.strings(Json.arr(member, "roles"))) {
            Role role = roles.get(roleId);
            if (role == null) {
                continue;
            }
            if (role.above(top)) {
                top = role;
            }
            if (role.color() != 0 && role.above(colored)) {
                colored = role;
            }
        }
        if (top != null) {
            out.addProperty("roleName", top.name());
        }
        if (colored != null) {
            out.addProperty("roleColor", String.format("#%06x", colored.color() & 0xFFFFFF));
        }
        out.addProperty("text", text);
        out.addProperty("channelName", channels.getOrDefault(config.channelId, ""));
        out.add("attachments", attachments);
        out.add("attachmentLinks", attachmentLinks);
        reply(out, Json.obj(d, "referenced_message"), users, roleNames);
        host.receive("chat.discord", out);
    }

    private void reply(JsonObject out, JsonObject referenced, Map<String, String> users, Map<String, String> roleNames) {
        JsonObject author = Json.obj(referenced, "author");
        if (author == null) {
            return;
        }
        for (JsonElement mention : Json.arr(referenced, "mentions")) {
            if (mention.isJsonObject() && Json.str(mention.getAsJsonObject(), "id") != null) {
                JsonObject user = mention.getAsJsonObject();
                users.putIfAbsent(Json.str(user, "id"), displayName(user, Json.obj(user, "member")));
            }
        }
        out.addProperty("replyToAuthor", displayName(author, Json.obj(referenced, "member")));
        out.addProperty("replyToId", Json.str(referenced, "id"));
        String quoted = DiscordText.render(Json.str(referenced, "content"), users, roleNames, channels);
        if (!quoted.isEmpty()) {
            out.addProperty("replyToText", DiscordText.clip(quoted, REPLY_TEXT_LIMIT));
        }
    }

    private static String displayName(JsonObject user, JsonObject member) {
        String nick = Json.str(member, "nick");
        if (!blank(nick)) {
            return nick;
        }
        String global = Json.str(user, "global_name");
        return blank(global) ? String.valueOf(Json.str(user, "username")) : global;
    }

    public static CompletableFuture<String> sendWebsite(Bridge bridge, UUID id, String name, String text) {
        DiscordTransport transport = STANDALONE.get(bridge);
        return transport == null ? CompletableFuture.completedFuture("game_only") : transport.sendWebsite(id, name, text);
    }

    synchronized CompletableFuture<String> sendWebsite(UUID id, String name, String text) {
        Config config = host.config();
        if (closed || rest == null || !config.discord() || blank(config.channelId)) {
            return CompletableFuture.completedFuture("game_only");
        }
        CompletableFuture<String> existing = websitePosts.get(id);
        if (existing != null) {
            return existing;
        }
        if (websitePosts.size() >= WEBSITE_POST_HISTORY) {
            var oldest = websitePosts.entrySet().iterator();
            if (!oldest.next().getValue().isDone()) {
                return CompletableFuture.completedFuture("partial");
            }
            oldest.remove();
        }
        String content = "[Website] **" + DiscordText.escape(name) + "**: " + DiscordText.escape(text);
        JsonObject body = messageBody(DiscordText.clip(content, DiscordText.LIMIT));
        body.getAsJsonObject("allowed_mentions").addProperty("replied_user", false);
        byte[] nonce = ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
        body.addProperty("nonce", Base64.getUrlEncoder().withoutPadding().encodeToString(nonce));
        body.addProperty("enforce_nonce", true);
        String path = "/channels/" + config.channelId + "/messages";
        CompletableFuture<String> result = track(rest.request("POST", path, body), "website chat")
                .handle((message, error) -> websiteStatus(error));
        websitePosts.put(id, result);
        return result;
    }

    private static String websiteStatus(Throwable error) {
        if (error == null) {
            return "sent";
        }
        Throwable cause = error instanceof CompletionException ? error.getCause() : error;
        if (cause instanceof DiscordRest.DiscordRestException restError && restError.status() < 500) {
            return "partial";
        }
        return "ambiguous";
    }

    private void relayChat(JsonObject d) {
        if (d.get("global") instanceof JsonPrimitive flag && flag.isBoolean() && !flag.getAsBoolean()) {
            return;
        }
        String text = DiscordText.plain(Json.str(d, "text")).strip();
        if (text.isEmpty()) {
            return;
        }
        String name = Json.str(d, "displayName");
        name = DiscordText.plain(blank(name) ? Json.str(d, "name") : name).strip();
        String rank = RankText.label(Json.str(d, "rank"));
        name = RankText.withoutRank(name, rank);
        if (name.isEmpty()) {
            name = RankText.plain(Json.str(d, "name"));
        }
        String content = DiscordText.clip(DiscordText.escape(text), DiscordText.LIMIT);
        Config config = host.config();
        if (!blank(config.webhookUrl)) {
            track(rest.webhook(config.webhookUrl, rank.isEmpty() ? name : rank + " " + name,
                    avatarUrl(Json.str(d, "uuid"), config.avatarStyle), content), "webhook chat");
        } else if (!blank(config.channelId)) {
            String prefix = (rank.isEmpty() ? "" : "[" + DiscordText.escape(rank.substring(1, rank.length() - 1)) + "] ") + "**" + DiscordText.escape(name) + "**: ";
            postMessage(config.channelId, DiscordText.clip(prefix + DiscordText.escape(text), DiscordText.LIMIT));
        }
    }

    private void relayEvent(JsonObject d) {
        Config config = host.config();
        String content = DiscordText.event(d, config.joinLeaveMessages.enabled);
        if (content == null || content.isBlank()) {
            return;
        }
        content = DiscordText.clip(content, DiscordText.LIMIT);
        if (!blank(config.channelId)) {
            postMessage(config.channelId, content);
        } else if (!blank(config.webhookUrl)) {
            track(rest.webhook(config.webhookUrl, blank(config.displayName) ? "Server" : config.displayName, null, content),
                    "webhook event");
        }
    }

    private void relayConsole(JsonObject d) {
        Config config = host.config();
        if (!config.console || blank(config.consoleChannelId)) {
            return;
        }
        for (String block : DiscordText.codeBlocks(Json.strings(Json.arr(d, "lines")))) {
            JsonObject body = messageBody(block);
            String path = "/channels/" + config.consoleChannelId + "/messages";
            consoleTail = track(consoleTail.handle((ok, error) -> null)
                    .thenCompose(ignored -> rest.request("POST", path, body)), "console");
        }
    }

    /** Null for the console sender or a malformed UUID, so Discord keeps the webhook's own avatar. */
    static String avatarUrl(String uuid, String style) {
        if (uuid == null || NIL_UUID.equals(uuid)) {
            return null;
        }
        try {
            String id = UUID.fromString(uuid).toString().replace("-", "");
            return (Config.AVATAR_2D.equals(style) ? "https://mc-heads.net/avatar/" : "https://mc-heads.net/head/") + id + "/128";
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private void postMessage(String channelId, String content) {
        call("POST", "/channels/" + channelId + "/messages", messageBody(content), result -> {
        });
    }

    private static JsonObject messageBody(String content) {
        JsonObject body = new JsonObject();
        body.addProperty("content", content);
        body.add("allowed_mentions", noMentions());
        return body;
    }

    private static JsonObject noMentions() {
        JsonObject mentions = new JsonObject();
        mentions.add("parse", new JsonArray());
        return mentions;
    }

    private void call(String method, String path, JsonElement body, Consumer<JsonElement> onSuccess) {
        if (rest == null) {
            return;
        }
        String label = method + " " + (path.startsWith("/interactions/") ? "/interactions/{id}/callback"
                : path.startsWith("/webhooks/") ? "/webhooks/{id}/{token}/messages/@original" : path.replaceFirst("\\?.*", ""));
        track(rest.request(method, path, body), label).thenAccept(result -> post(() -> onSuccess.accept(result)));
    }

    private <T> CompletableFuture<T> track(CompletableFuture<T> future, String label) {
        inflight.add(future);
        future.whenComplete((result, error) -> {
            inflight.remove(future);
            if (error != null && !closed) {
                LOG.log(System.Logger.Level.WARNING, "Discord " + label + " failed: " + rootMessage(error));
            }
        });
        return future;
    }

    private static String rootMessage(Throwable error) {
        Throwable root = error;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return String.valueOf(root.getMessage());
    }

    private static boolean configured(Config config) {
        return !blank(config.botToken) && !blank(config.guildId);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static Host hostOf(Bridge bridge) {
        return new Host() {
            @Override
            public Config config() {
                return bridge.config();
            }

            @Override
            public IdentitySnapshot snapshot() {
                return bridge.snapshot();
            }

            @Override
            public void receive(String type, JsonObject data) {
                bridge.receive(type, data);
            }

            @Override
            public void disconnected() {
                bridge.disconnected();
            }
        };
    }

    private static Rest restOf(DiscordRest client) {
        return new Rest() {
            @Override
            public CompletableFuture<JsonElement> request(String method, String path, JsonElement body) {
                return client.request(method, path, body);
            }

            @Override
            public CompletableFuture<JsonElement> webhook(String url, String username, String avatarUrl, String content) {
                return client.webhook(url, username, avatarUrl, content);
            }

            @Override
            public void close() {
                client.close();
            }
        };
    }

    private static Socket socketOf(Gateway gateway) {
        return new Socket() {
            @Override
            public void start() {
                gateway.start();
            }

            @Override
            public void close() {
                gateway.close();
            }
        };
    }
}
