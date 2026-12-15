package com.betterdiscordlink.bridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

final class GlobalOptOuts {
    private static final Logger LOGGER = LoggerFactory.getLogger("BetterDiscordLink");

    private final Path file;
    private final Set<UUID> optedOut = new HashSet<>();

    GlobalOptOuts(Path file) throws IOException {
        this.file = file;
        if (Files.notExists(file)) {
            return;
        }
        String text = Files.readString(file, StandardCharsets.UTF_8);
        try {
            JsonElement root = JsonParser.parseString(text);
            if (!root.isJsonArray()) {
                throw new IllegalArgumentException("root must be an array");
            }
            for (JsonElement element : root.getAsJsonArray()) {
                optedOut.add(UUID.fromString(element.getAsString()));
            }
        } catch (JsonParseException | IllegalArgumentException | IllegalStateException | UnsupportedOperationException e) {
            optedOut.clear();
            Path quarantine = file.resolveSibling(file.getFileName() + ".corrupt");
            Files.move(file, quarantine, StandardCopyOption.REPLACE_EXISTING);
            LOGGER.warn("Global chat preferences were malformed and moved to {}; everyone starts opted in",
                    quarantine.getFileName());
        }
    }

    synchronized boolean contains(UUID uuid) {
        return optedOut.contains(uuid);
    }

    synchronized boolean toggle(UUID uuid) throws IOException {
        boolean nowOptedOut = optedOut.add(uuid);
        if (!nowOptedOut) {
            optedOut.remove(uuid);
        }
        try {
            save();
        } catch (IOException e) {
            if (nowOptedOut) {
                optedOut.remove(uuid);
            } else {
                optedOut.add(uuid);
            }
            throw e;
        }
        return nowOptedOut;
    }

    private void save() throws IOException {
        JsonArray array = new JsonArray();
        new TreeSet<>(optedOut).forEach(uuid -> array.add(uuid.toString()));
        Files.createDirectories(file.toAbsolutePath().getParent());
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(temp, array.toString(), StandardCharsets.UTF_8);
        try {
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
