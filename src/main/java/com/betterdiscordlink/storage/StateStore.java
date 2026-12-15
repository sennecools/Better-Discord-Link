package com.betterdiscordlink.storage;

import com.betterdiscordlink.core.IdentitySnapshot;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

public final class StateStore {
    static final int FORMAT = 1;
    private static final System.Logger LOGGER = System.getLogger(StateStore.class.getName());
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final Path file;

    public StateStore(Path file) {
        this.file = Objects.requireNonNull(file, "file").toAbsolutePath();
    }

    public IdentitySnapshot load() {
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (NoSuchFileException e) {
            return IdentitySnapshot.empty();
        } catch (IOException e) {
            LOGGER.log(System.Logger.Level.WARNING, "Cannot read identity state " + file + ", failing closed", e);
            return IdentitySnapshot.empty();
        }
        try {
            return decode(text);
        } catch (RuntimeException e) {
            LOGGER.log(System.Logger.Level.WARNING, "Corrupt identity state " + file + ", failing closed", e);
            quarantine();
            return IdentitySnapshot.empty();
        }
    }

    public void save(IdentitySnapshot snapshot) throws IOException {
        Objects.requireNonNull(snapshot, "snapshot");
        if (!snapshot.initialized()) {
            throw new IllegalArgumentException("refusing to persist an uninitialized snapshot");
        }
        JsonObject payload = snapshot.toJson();
        JsonObject root = new JsonObject();
        root.addProperty("format", FORMAT);
        root.addProperty("sha256", sha256(GSON.toJson(payload)));
        root.add("snapshot", payload);
        byte[] bytes = GSON.toJson(root).getBytes(StandardCharsets.UTF_8);
        Path dir = file.getParent();
        Files.createDirectories(dir);
        Path temp = Files.createTempFile(dir, file.getFileName().toString(), ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static IdentitySnapshot decode(String text) {
        JsonElement parsed = JsonParser.parseString(text);
        if (!parsed.isJsonObject()) {
            throw new IllegalArgumentException("state root must be an object");
        }
        JsonObject root = parsed.getAsJsonObject();
        JsonElement format = root.get("format");
        if (format == null || !format.isJsonPrimitive() || !format.getAsJsonPrimitive().isNumber()
                || format.getAsBigDecimal().compareTo(BigDecimal.valueOf(FORMAT)) != 0) {
            throw new IllegalArgumentException("unsupported state format " + format);
        }
        JsonElement checksum = root.get("sha256");
        JsonElement snapshot = root.get("snapshot");
        if (checksum == null || !checksum.isJsonPrimitive() || snapshot == null || !snapshot.isJsonObject()) {
            throw new IllegalArgumentException("state is missing checksum or snapshot");
        }
        if (!sha256(GSON.toJson(snapshot)).equals(checksum.getAsString())) {
            throw new IllegalArgumentException("state checksum mismatch");
        }
        return IdentitySnapshot.fromSnapshot(snapshot.getAsJsonObject());
    }

    private void quarantine() {
        try {
            Files.move(file, file.resolveSibling(file.getFileName() + ".corrupt"), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            LOGGER.log(System.Logger.Level.WARNING, "Cannot quarantine corrupt identity state " + file, e);
        }
    }

    private static String sha256(String body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
