package com.betterdiscordlink.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

public record IdentitySnapshot(long revision, Map<UUID, Link> links, Set<String> bans) {
    private static final Pattern UUID_PATTERN =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern SNOWFLAKE = Pattern.compile("[0-9]{1,20}");
    private static final IdentitySnapshot EMPTY = new IdentitySnapshot(-1, Map.of(), Set.of());

    public IdentitySnapshot {
        if (revision < -1) {
            throw new IllegalArgumentException("revision must be >= -1");
        }
        links = Map.copyOf(links);
        bans = Set.copyOf(bans);
        for (Map.Entry<UUID, Link> entry : links.entrySet()) {
            if (!entry.getKey().equals(entry.getValue().uuid())) {
                throw new IllegalArgumentException("link key does not match link uuid " + entry.getKey());
            }
        }
        if (revision < 0 && (!links.isEmpty() || !bans.isEmpty())) {
            throw new IllegalArgumentException("uninitialized snapshot must be empty");
        }
    }

    public record Link(UUID uuid, String discordId, String lastName, Set<String> roles, boolean banned) {
        public Link {
            Objects.requireNonNull(uuid, "uuid");
            Objects.requireNonNull(lastName, "lastName");
            if (discordId == null || !SNOWFLAKE.matcher(discordId).matches()) {
                throw new IllegalArgumentException("invalid discordId for " + uuid);
            }
            roles = Set.copyOf(roles);
        }
    }

    public static IdentitySnapshot empty() {
        return EMPTY;
    }

    public boolean initialized() {
        return revision >= 0;
    }

    public boolean banned(Link link) {
        return link.banned() || bans.contains(link.discordId());
    }

    public static IdentitySnapshot fromSnapshot(JsonObject mergedData) {
        Objects.requireNonNull(mergedData, "mergedData");
        long revision = requireLong(mergedData, "revision");
        if (revision < 0) {
            throw new IllegalArgumentException("snapshot revision must be >= 0");
        }
        Map<UUID, Link> links = new HashMap<>();
        for (JsonElement element : requireArray(mergedData, "links")) {
            Link link = parseLink(requireObject(element, "links[]"));
            if (links.putIfAbsent(link.uuid(), link) != null) {
                throw new IllegalArgumentException("duplicate link for " + link.uuid());
            }
        }
        Set<String> bans = new HashSet<>();
        for (JsonElement element : requireArray(mergedData, "bans")) {
            bans.add(requireSnowflake(requireObject(element, "bans[]"), "discordId"));
        }
        return new IdentitySnapshot(revision, links, bans);
    }

    public IdentitySnapshot applyDelta(JsonObject data) {
        Objects.requireNonNull(data, "data");
        if (!initialized()) {
            throw new IllegalStateException("cannot apply delta to an uninitialized snapshot");
        }
        long next = requireLong(data, "revision");
        long prev = requireLong(data, "prevRevision");
        if (next <= prev) {
            throw new IllegalArgumentException("delta revision " + next + " must exceed prevRevision " + prev);
        }
        if (next <= revision) {
            return this;
        }
        if (prev != revision) {
            throw new RevisionGapException(revision, prev);
        }
        String kind = requireString(data, "kind");
        Map<UUID, Link> nextLinks = new HashMap<>(links);
        Set<String> nextBans = new HashSet<>(bans);
        switch (kind) {
            case "link_upsert" -> upsert(data, nextLinks, nextBans);
            case "link_remove" -> remove(data, nextLinks);
            case "roles_update" -> updateRoles(data, nextLinks);
            case "ban_update" -> updateBan(data, nextLinks, nextBans);
            default -> throw new IllegalArgumentException("unknown delta kind " + kind);
        }
        return new IdentitySnapshot(next, nextLinks, nextBans);
    }

    public JsonObject toJson() {
        JsonObject out = new JsonObject();
        out.addProperty("revision", revision);
        JsonArray linkArray = new JsonArray();
        links.values().stream()
                .sorted((a, b) -> a.uuid().toString().compareTo(b.uuid().toString()))
                .forEach(link -> {
                    JsonObject entry = new JsonObject();
                    entry.addProperty("uuid", link.uuid().toString());
                    entry.addProperty("discordId", link.discordId());
                    entry.addProperty("lastName", link.lastName());
                    JsonArray roles = new JsonArray();
                    link.roles().stream().sorted().forEach(roles::add);
                    entry.add("roles", roles);
                    entry.addProperty("banned", link.banned());
                    linkArray.add(entry);
                });
        out.add("links", linkArray);
        JsonArray banArray = new JsonArray();
        bans.stream().sorted().forEach(id -> {
            JsonObject entry = new JsonObject();
            entry.addProperty("discordId", id);
            banArray.add(entry);
        });
        out.add("bans", banArray);
        return out;
    }

    private static void upsert(JsonObject data, Map<UUID, Link> links, Set<String> bans) {
        UUID uuid = requireUuid(data, "uuid");
        String discordId = requireSnowflake(data, "discordId");
        Link existing = links.get(uuid);
        boolean sameAccount = existing != null && existing.discordId().equals(discordId);
        String lastName = optionalString(data, "lastName");
        if (lastName == null) {
            lastName = existing != null ? existing.lastName() : "";
        }
        Set<String> roles = optionalStringSet(data, "roles");
        if (roles == null) {
            roles = sameAccount ? existing.roles() : Set.of();
        }
        Boolean banned = optionalBoolean(data, "banned");
        if (banned == null) {
            banned = sameAccount ? existing.banned() : bans.contains(discordId);
        }
        links.put(uuid, new Link(uuid, discordId, lastName, roles, banned));
    }

    private static void remove(JsonObject data, Map<UUID, Link> links) {
        UUID uuid = optionalUuid(data, "uuid");
        String discordId = requireSnowflake(data, "discordId");
        if (uuid != null) {
            links.remove(uuid);
        } else {
            links.values().removeIf(link -> link.discordId().equals(discordId));
        }
    }

    private static void updateRoles(JsonObject data, Map<UUID, Link> links) {
        String discordId = requireSnowflake(data, "discordId");
        UUID uuid = optionalUuid(data, "uuid");
        Set<String> roles = optionalStringSet(data, "roles");
        if (roles == null) {
            throw new IllegalArgumentException("roles_update requires a roles array");
        }
        links.replaceAll((key, link) -> link.discordId().equals(discordId) && (uuid == null || uuid.equals(key))
                ? new Link(link.uuid(), link.discordId(), link.lastName(), roles, link.banned())
                : link);
    }

    private static void updateBan(JsonObject data, Map<UUID, Link> links, Set<String> bans) {
        String discordId = requireSnowflake(data, "discordId");
        Boolean banned = optionalBoolean(data, "banned");
        if (banned == null) {
            throw new IllegalArgumentException("ban_update requires banned");
        }
        if (banned) {
            bans.add(discordId);
        } else {
            bans.remove(discordId);
        }
        links.replaceAll((key, link) -> link.discordId().equals(discordId)
                ? new Link(link.uuid(), link.discordId(), link.lastName(), link.roles(), banned)
                : link);
    }

    private static Link parseLink(JsonObject object) {
        UUID uuid = requireUuid(object, "uuid");
        String discordId = requireSnowflake(object, "discordId");
        String lastName = optionalString(object, "lastName");
        Set<String> roles = optionalStringSet(object, "roles");
        if (roles == null) {
            throw new IllegalArgumentException("link " + uuid + " is missing roles");
        }
        Boolean banned = optionalBoolean(object, "banned");
        return new Link(uuid, discordId, lastName == null ? "" : lastName, roles, banned != null && banned);
    }

    private static JsonElement field(JsonObject object, String name) {
        JsonElement value = object.get(name);
        return value == null || value.isJsonNull() ? null : value;
    }

    private static JsonObject requireObject(JsonElement element, String name) {
        if (element == null || !element.isJsonObject()) {
            throw new IllegalArgumentException(name + " must be an object");
        }
        return element.getAsJsonObject();
    }

    private static JsonArray requireArray(JsonObject object, String name) {
        JsonElement value = field(object, name);
        if (value == null || !value.isJsonArray()) {
            throw new IllegalArgumentException(name + " must be an array");
        }
        return value.getAsJsonArray();
    }

    private static long requireLong(JsonObject object, String name) {
        JsonElement value = field(object, name);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException(name + " must be an integer");
        }
        try {
            return value.getAsJsonPrimitive().getAsBigDecimal().longValueExact();
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException(name + " must be an integer", e);
        }
    }

    private static String optionalString(JsonObject object, String name) {
        JsonElement value = field(object, name);
        if (value == null) {
            return null;
        }
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException(name + " must be a string");
        }
        return value.getAsString();
    }

    private static String requireString(JsonObject object, String name) {
        String value = optionalString(object, name);
        if (value == null) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value;
    }

    private static String requireSnowflake(JsonObject object, String name) {
        String value = requireString(object, name);
        if (!SNOWFLAKE.matcher(value).matches()) {
            throw new IllegalArgumentException(name + " must be a Discord snowflake");
        }
        return value;
    }

    private static UUID optionalUuid(JsonObject object, String name) {
        String value = optionalString(object, name);
        if (value == null) {
            return null;
        }
        if (!UUID_PATTERN.matcher(value).matches()) {
            throw new IllegalArgumentException(name + " must be a UUID");
        }
        return UUID.fromString(value);
    }

    private static UUID requireUuid(JsonObject object, String name) {
        UUID value = optionalUuid(object, name);
        if (value == null) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value;
    }

    private static Boolean optionalBoolean(JsonObject object, String name) {
        JsonElement value = field(object, name);
        if (value == null) {
            return null;
        }
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException(name + " must be a boolean");
        }
        return value.getAsBoolean();
    }

    private static Set<String> optionalStringSet(JsonObject object, String name) {
        JsonElement value = field(object, name);
        if (value == null) {
            return null;
        }
        if (!value.isJsonArray()) {
            throw new IllegalArgumentException(name + " must be an array");
        }
        Set<String> out = new LinkedHashSet<>();
        for (JsonElement element : value.getAsJsonArray()) {
            if (!(element instanceof JsonPrimitive primitive) || !primitive.isString()) {
                throw new IllegalArgumentException(name + " must contain only strings");
            }
            out.add(primitive.getAsString());
        }
        return out;
    }

    public static final class RevisionGapException extends IllegalStateException {
        private static final long serialVersionUID = 1L;
        private final long currentRevision;
        private final long prevRevision;

        public RevisionGapException(long currentRevision, long prevRevision) {
            super("revision gap: have " + currentRevision + ", delta expects " + prevRevision);
            this.currentRevision = currentRevision;
            this.prevRevision = prevRevision;
        }

        public long currentRevision() {
            return currentRevision;
        }

        public long prevRevision() {
            return prevRevision;
        }
    }
}
