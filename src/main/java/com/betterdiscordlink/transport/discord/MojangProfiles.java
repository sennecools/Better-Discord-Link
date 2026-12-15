package com.betterdiscordlink.transport.discord;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

/** Resolves a Minecraft username to its UUID through the public Mojang profile API. */
final class MojangProfiles implements DiscordTransport.Profiles {
    static final URI API = URI.create("https://api.mojang.com/users/profiles/minecraft/");
    static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{1,16}");
    private static final Pattern HEX_ID = Pattern.compile("[0-9a-fA-F]{32}");

    record Profile(UUID uuid, String name) {
    }

    private final HttpClient http;
    private final URI api;

    MojangProfiles() {
        this(API);
    }

    MojangProfiles(URI api) {
        this.api = api;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    static boolean validName(String name) {
        return name != null && NAME.matcher(name).matches();
    }

    @Override
    public CompletableFuture<Optional<Profile>> lookup(String name) {
        if (!validName(name)) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        HttpRequest request = HttpRequest.newBuilder(api.resolve(name))
                .timeout(Duration.ofSeconds(10))
                .header("Accept", "application/json")
                .GET()
                .build();
        return http.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                .thenApply(response -> parse(response.statusCode(), response.body()));
    }

    @Override
    public void close() {
        http.shutdownNow();
    }

    /** 204 and 404 mean no such player; any other non-200 status is a lookup failure. */
    static Optional<Profile> parse(int status, String body) {
        if (status == 204 || status == 404) {
            return Optional.empty();
        }
        if (status != 200) {
            throw new IllegalStateException(new IOException("Mojang profile lookup failed with HTTP " + status));
        }
        JsonElement root;
        try {
            root = JsonParser.parseString(body == null ? "" : body);
        } catch (JsonParseException e) {
            throw new IllegalStateException("Mojang returned an unreadable profile", e);
        }
        if (!(root instanceof JsonObject object)) {
            return Optional.empty();
        }
        String id = Json.str(object, "id");
        String name = Json.str(object, "name");
        if (id == null || !HEX_ID.matcher(id).matches() || !validName(name)) {
            throw new IllegalStateException("Mojang returned a malformed profile");
        }
        return Optional.of(new Profile(undashed(id), name));
    }

    static UUID undashed(String hex) {
        return new UUID(Long.parseUnsignedLong(hex.substring(0, 16), 16), Long.parseUnsignedLong(hex.substring(16), 16));
    }
}
