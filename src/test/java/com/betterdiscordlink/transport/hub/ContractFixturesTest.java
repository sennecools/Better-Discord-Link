package com.betterdiscordlink.transport.hub;

import com.betterdiscordlink.core.IdentitySnapshot;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import static java.util.Map.entry;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContractFixturesTest {
    private enum Kind { STRING, INTEGER, NUMBER, BOOLEAN, ARRAY, OBJECT, STRING_OR_NULL }

    private record Shape(String type, boolean fromHub, Map<String, Kind> required) {
    }

    private static final Set<String> CONTROL_FROM_CLIENT = Set.of("hello", "ping", "ack", "error");

    private static final Map<String, Shape> SHAPES = Map.ofEntries(
            entry("hello", new Shape("hello", false, Map.of("protocolVersion", Kind.INTEGER, "modVersion", Kind.STRING,
                    "mcVersion", Kind.STRING, "loader", Kind.STRING, "bootId", Kind.STRING,
                    "lastRevision", Kind.INTEGER, "capabilities", Kind.ARRAY))),
            entry("welcome", new Shape("welcome", true, Map.of("protocolVersion", Kind.INTEGER, "serverId", Kind.STRING,
                    "displayName", Kind.STRING, "session", Kind.STRING, "currentRevision", Kind.INTEGER,
                    "globalChatEnabled", Kind.BOOLEAN, "verificationRequired", Kind.BOOLEAN,
                    "discordInvite", Kind.STRING, "challengePoolSize", Kind.INTEGER))),
            entry("ping", new Shape("ping", false, Map.of("ts", Kind.INTEGER))),
            entry("pong", new Shape("pong", true, Map.of("ts", Kind.INTEGER))),
            entry("ack", new Shape("ack", true, Map.of("refId", Kind.STRING, "ok", Kind.BOOLEAN,
                    "error", Kind.STRING_OR_NULL))),
            entry("error", new Shape("error", true, Map.of("refId", Kind.STRING_OR_NULL, "code", Kind.STRING,
                    "message", Kind.STRING))),
            entry("state.resync", new Shape("state.resync", false, Map.of("fromRevision", Kind.INTEGER))),
            entry("state.snapshot", new Shape("state.snapshot", true, Map.of("snapshotId", Kind.STRING,
                    "revision", Kind.INTEGER, "chunkIndex", Kind.INTEGER, "chunkCount", Kind.INTEGER,
                    "links", Kind.ARRAY, "bans", Kind.ARRAY))),
            entry("state.delta", delta()),
            entry("state.delta.roles_update", delta()),
            entry("state.delta.ban_update", delta()),
            entry("state.delta.link_remove", delta()),
            entry("challenge.reserve", new Shape("challenge.reserve", false, Map.of("count", Kind.INTEGER))),
            entry("challenge.reserved", new Shape("challenge.reserved", true, Map.of("challenges", Kind.ARRAY))),
            entry("challenge.bind", new Shape("challenge.bind", false, Map.of("challengeId", Kind.STRING,
                    "uuid", Kind.STRING, "username", Kind.STRING, "expiresAt", Kind.INTEGER))),
            entry("challenge.cancel", new Shape("challenge.cancel", false, Map.of("challengeId", Kind.STRING))),
            entry("chat.minecraft", new Shape("chat.minecraft", false, Map.of("uuid", Kind.STRING, "name", Kind.STRING,
                    "displayName", Kind.STRING, "level", Kind.INTEGER, "starIcon", Kind.STRING, "rank", Kind.STRING,
                    "text", Kind.STRING, "global", Kind.BOOLEAN, "kind", Kind.STRING))),
            entry("chat.discord", new Shape("chat.discord", true, Map.of("discordId", Kind.STRING, "author", Kind.STRING,
                    "roleName", Kind.STRING, "roleColor", Kind.STRING, "text", Kind.STRING,
                    "channelName", Kind.STRING, "attachments", Kind.ARRAY))),
            entry("chat.edit", new Shape("chat.edit", true, Map.of("discordMessageId", Kind.STRING,
                    "newContent", Kind.STRING))),
            entry("chat.reactions", new Shape("chat.reactions", true, Map.of("discordMessageId", Kind.STRING,
                    "reactions", Kind.ARRAY))),
            entry("chat.linked", new Shape("chat.linked", true, Map.of("localMessageId", Kind.STRING,
                    "discordMessageId", Kind.STRING))),
            entry("chat.remote", new Shape("chat.remote", true, Map.of("sourceServer", Kind.STRING,
                    "sourceLabel", Kind.STRING, "uuid", Kind.STRING, "name", Kind.STRING, "level", Kind.INTEGER,
                    "starIcon", Kind.STRING, "rank", Kind.STRING, "text", Kind.STRING))),
            entry("server.event", new Shape("server.event", false, Map.of("event", Kind.STRING, "bootId", Kind.STRING,
                    "text", Kind.STRING))),
            entry("player.profile", new Shape("player.profile", false, Map.of("uuid", Kind.STRING,
                    "name", Kind.STRING, "sampledAt", Kind.INTEGER, "playtimeTicks", Kind.INTEGER,
                    "advancements", Kind.ARRAY, "atmStar", Kind.BOOLEAN, "truncated", Kind.BOOLEAN))),
            entry("server.status", new Shape("server.status", false, Map.of("online", Kind.INTEGER, "max", Kind.INTEGER,
                    "players", Kind.ARRAY, "tps", Kind.NUMBER, "mspt", Kind.NUMBER))),
            entry("server.command", new Shape("server.command", true, Map.of("command", Kind.STRING,
                    "actor", Kind.STRING))),
            entry("server.command.result", new Shape("server.command.result", false, Map.of("refId", Kind.STRING,
                    "ok", Kind.BOOLEAN, "output", Kind.STRING, "error", Kind.STRING_OR_NULL))),
            entry("console.batch", new Shape("console.batch", false, Map.of("lines", Kind.ARRAY))),
            entry("sync.result", new Shape("sync.result", false, Map.of("uuid", Kind.STRING, "provider", Kind.STRING,
                    "appliedRevision", Kind.INTEGER, "ok", Kind.BOOLEAN, "error", Kind.STRING_OR_NULL))));

    private static Shape delta() {
        return new Shape("state.delta", true, Map.of("revision", Kind.INTEGER, "prevRevision", Kind.INTEGER,
                "kind", Kind.STRING, "discordId", Kind.STRING));
    }

    private static String resource(String name) throws IOException {
        try (InputStream in = ContractFixturesTest.class.getResourceAsStream("/contracts/v1/" + name)) {
            assertNotNull(in, "missing classpath fixture /contracts/v1/" + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static Envelope fixture(String name) throws Exception {
        return Envelope.parse(resource(name + ".json"));
    }

    @Test
    void indexListsExactlyTheCoveredFixtures() throws IOException {
        Set<String> index = new TreeSet<>();
        for (JsonElement element : JsonParser.parseString(resource("index.json")).getAsJsonArray()) {
            index.add(element.getAsString());
        }
        assertEquals(new TreeSet<>(SHAPES.keySet()), index);
    }

    @Test
    void everyWireTypeHasAFixture() {
        Set<String> covered = new TreeSet<>();
        SHAPES.values().forEach(shape -> covered.add(shape.type()));
        Set<String> wire = new TreeSet<>(HubTransport.FORWARDED);
        wire.addAll(CONTROL_FROM_CLIENT);
        wire.add("pong");
        for (String type : List.of("state.resync", "challenge.reserve", "challenge.bind", "challenge.cancel",
                "chat.minecraft", "server.event", "server.status", "player.profile", "console.batch", "sync.result",
                "server.command.result")) {
            wire.add(type);
            assertNotNull(OutboundQueue.policy(type), type + " must be sendable");
        }
        assertEquals(wire, covered);
    }

    @Test
    void fixturesAreValidEnvelopesWithTheDocumentedShape() throws Exception {
        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, Shape> entry : SHAPES.entrySet()) {
            Shape shape = entry.getValue();
            Envelope envelope = fixture(entry.getKey());
            if (!envelope.type().equals(shape.type())) {
                problems.add(entry.getKey() + ": type " + envelope.type());
            }
            if (shape.fromHub() != Envelope.HUB_ORIGIN.equals(envelope.origin())) {
                problems.add(entry.getKey() + ": origin " + envelope.origin());
            }
            if (shape.fromHub() && !Set.of("pong", "ack", "error").contains(shape.type())
                    && !HubTransport.FORWARDED.contains(shape.type())) {
                problems.add(entry.getKey() + ": hub type is not forwarded to the bridge");
            }
            shape.required().forEach((field, kind) -> {
                if (!matches(envelope.data().get(field), kind)) {
                    problems.add(entry.getKey() + ": data." + field + " is not " + kind);
                }
            });
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    @Test
    void helloIsTheOnlyFrameWithoutSession() throws Exception {
        for (String name : SHAPES.keySet()) {
            assertEquals(name.equals("hello"), fixture(name).session().isEmpty(), name);
        }
    }

    @Test
    void welcomeEnvelopeCarriesTheAssignedSession() throws Exception {
        Envelope welcome = fixture("welcome");
        assertEquals(welcome.session(), welcome.data().get("session").getAsString());
    }

    @Test
    void stateFixturesApplyCleanlyToAnIdentitySnapshot() throws Exception {
        IdentitySnapshot snapshot = IdentitySnapshot.fromSnapshot(fixture("state.snapshot").data());
        assertEquals(42, snapshot.revision());
        UUID senne = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
        UUID alex = UUID.fromString("853c80ef-3c37-49fd-aa49-938b674adae6");

        snapshot = snapshot.applyDelta(fixture("state.delta").data());
        assertTrue(snapshot.links().containsKey(alex));
        snapshot = snapshot.applyDelta(fixture("state.delta.roles_update").data());
        assertEquals(2, snapshot.links().get(senne).roles().size());
        snapshot = snapshot.applyDelta(fixture("state.delta.ban_update").data());
        assertTrue(snapshot.banned(snapshot.links().get(senne)));
        snapshot = snapshot.applyDelta(fixture("state.delta.link_remove").data());
        assertFalse(snapshot.links().containsKey(senne));
        assertEquals(46, snapshot.revision());
    }

    @Test
    void reservedChallengesAreWellFormed() throws Exception {
        JsonArray challenges = fixture("challenge.reserved").data().getAsJsonArray("challenges");
        assertFalse(challenges.isEmpty());
        for (JsonElement element : challenges) {
            JsonObject challenge = element.getAsJsonObject();
            assertTrue(challenge.get("code").getAsString().matches("[0-9]{6}"));
            assertTrue(matches(challenge.get("challengeId"), Kind.STRING));
            assertTrue(matches(challenge.get("expiresAt"), Kind.INTEGER));
        }
    }

    @Test
    void chatLinkedPairsTheLocalMessageIdWithADiscordSnowflake() throws Exception {
        String localMessageId = fixture("chat.minecraft").data().get("localMessageId").getAsString();
        assertTrue(localMessageId.matches("[A-Za-z0-9_-]{1,64}"));
        JsonObject linked = fixture("chat.linked").data();
        assertEquals(Set.of("localMessageId", "discordMessageId"), linked.keySet());
        assertEquals(localMessageId, linked.get("localMessageId").getAsString());
        assertTrue(linked.get("discordMessageId").getAsString().matches("[0-9]{17,20}"));
    }

    private static boolean matches(JsonElement value, Kind kind) {
        if (value == null) {
            return false;
        }
        return switch (kind) {
            case STRING -> value.isJsonPrimitive() && value.getAsJsonPrimitive().isString();
            case STRING_OR_NULL -> value.isJsonNull() || matches(value, Kind.STRING);
            case BOOLEAN -> value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean();
            case NUMBER -> value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber();
            case INTEGER -> {
                if (!matches(value, Kind.NUMBER)) {
                    yield false;
                }
                try {
                    value.getAsBigDecimal().longValueExact();
                    yield true;
                } catch (ArithmeticException e) {
                    yield false;
                }
            }
            case ARRAY -> value.isJsonArray();
            case OBJECT -> value.isJsonObject();
        };
    }
}
