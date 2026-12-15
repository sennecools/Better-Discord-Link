package com.betterdiscordlink.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Durable record of the provider grants this mod applied; anything absent here is never revoked. */
public final class GrantLedger {
    private static final int VERSION = 1;

    private final Path file;
    private final Map<UUID, Entry> players = new HashMap<>();

    private record Entry(String name, Set<String> grants) {}

    public GrantLedger(Path file) throws IOException {
        this.file = file.toAbsolutePath();
        if (Files.exists(this.file)) {
            load();
        }
    }

    public synchronized boolean owns(UUID uuid, String grant) {
        Entry entry = players.get(uuid);
        return entry != null && entry.grants().contains(grant);
    }

    public synchronized Map<UUID, Set<String>> owned() {
        Map<UUID, Set<String>> copy = new HashMap<>();
        players.forEach((uuid, entry) -> copy.put(uuid, Set.copyOf(entry.grants())));
        return copy;
    }

    public synchronized String name(UUID uuid) {
        Entry entry = players.get(uuid);
        return entry == null ? null : entry.name();
    }

    public synchronized void add(UUID uuid, String name, String grant) throws IOException {
        Entry previous = players.get(uuid);
        Set<String> grants = new LinkedHashSet<>(previous == null ? Set.of() : previous.grants());
        grants.add(grant);
        String keptName = name != null ? name : previous == null ? null : previous.name();
        replace(uuid, previous, new Entry(keptName, grants));
    }

    public synchronized void remove(UUID uuid, String grant) throws IOException {
        Entry previous = players.get(uuid);
        if (previous == null || !previous.grants().contains(grant)) {
            return;
        }
        Set<String> grants = new LinkedHashSet<>(previous.grants());
        grants.remove(grant);
        replace(uuid, previous, grants.isEmpty() ? null : new Entry(previous.name(), grants));
    }

    private void replace(UUID uuid, Entry previous, Entry next) throws IOException {
        put(uuid, next);
        try {
            save();
        } catch (IOException | RuntimeException e) {
            put(uuid, previous);
            throw e;
        }
    }

    private void put(UUID uuid, Entry entry) {
        if (entry == null) {
            players.remove(uuid);
        } else {
            players.put(uuid, entry);
        }
    }

    private void load() throws IOException {
        try {
            JsonObject root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            int version = root.get("version").getAsInt();
            if (version != VERSION) {
                throw new IOException("Unsupported grant ledger version " + version + " in " + file);
            }
            for (Map.Entry<String, JsonElement> player : root.getAsJsonObject("players").entrySet()) {
                JsonObject value = player.getValue().getAsJsonObject();
                Set<String> grants = new LinkedHashSet<>();
                value.getAsJsonArray("grants").forEach(grant -> grants.add(grant.getAsString()));
                JsonElement name = value.get("name");
                if (!grants.isEmpty()) {
                    players.put(UUID.fromString(player.getKey()),
                            new Entry(name == null || name.isJsonNull() ? null : name.getAsString(), grants));
                }
            }
        } catch (JsonParseException | IllegalStateException | IllegalArgumentException | NullPointerException
                | UnsupportedOperationException e) {
            throw new IOException("Corrupt grant ledger " + file, e);
        }
    }

    private void save() throws IOException {
        JsonObject playersJson = new JsonObject();
        players.forEach((uuid, entry) -> {
            JsonObject value = new JsonObject();
            value.addProperty("name", entry.name());
            JsonArray grants = new JsonArray();
            entry.grants().forEach(grants::add);
            value.add("grants", grants);
            playersJson.add(uuid.toString(), value);
        });
        JsonObject root = new JsonObject();
        root.addProperty("version", VERSION);
        root.add("players", playersJson);

        Path directory = file.getParent();
        Files.createDirectories(directory);
        Path temp = directory.resolve(file.getFileName() + ".tmp");
        try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING)) {
            OutputStream out = Channels.newOutputStream(channel);
            out.write(root.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();
            channel.force(true);
        }
        Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
}
