package com.betterdiscordlink.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.io.Reader;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public final class Config {
    public static final String FILE_NAME = "config.json";
    public static final String MODE_DISABLED = "disabled";
    public static final String MODE_HUB = "hub";
    public static final String MODE_DISCORD = "discord";

    private static final Set<String> MODES = Set.of(MODE_DISABLED, MODE_HUB, MODE_DISCORD);
    private static final Pattern SNOWFLAKE = Pattern.compile("\\d{17,20}");
    private static final Pattern SERVER_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern ROLE_TARGET = Pattern.compile("(ftbranks|luckperms):[^\\s:]+");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public String mode = MODE_DISABLED;
    public String hubUrl = "";
    public String hubToken = "";
    public String serverId = "";
    public String displayName = "";
    public String discordInvite = "";
    public String botToken = "";
    public String guildId = "";
    public String channelId = "";
    public String webhookUrl = "";
    public String consoleChannelId = "";
    public boolean verificationRequired = true;
    public boolean globalChat = true;
    public boolean console = false;
    public Map<String, List<String>> roleMappings = new LinkedHashMap<>();

    public static Config load(Path directory) throws IOException {
        Path file = directory.resolve(FILE_NAME);
        Config config;
        if (Files.notExists(file)) {
            config = new Config();
            Files.createDirectories(directory);
            writeAtomically(file, GSON.toJson(config));
        } else {
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                config = GSON.fromJson(reader, Config.class);
            } catch (JsonParseException e) {
                throw new IOException(FILE_NAME + " is not valid JSON: " + e.getMessage());
            }
            if (config == null) {
                throw new IOException(FILE_NAME + " is empty");
            }
        }
        config.normalize();
        List<String> problems = config.validate();
        if (!problems.isEmpty()) {
            throw new IOException("Invalid " + FILE_NAME + ": " + String.join("; ", problems));
        }
        return config;
    }

    public boolean hub() {
        return MODE_HUB.equals(mode);
    }

    public boolean discord() {
        return MODE_DISCORD.equals(mode);
    }

    public boolean disabled() {
        return !hub() && !discord();
    }

    void normalize() {
        mode = clean(mode).toLowerCase(Locale.ROOT);
        if (mode.isEmpty()) {
            mode = MODE_DISABLED;
        }
        hubUrl = clean(hubUrl);
        hubToken = clean(hubToken);
        serverId = clean(serverId);
        displayName = clean(displayName);
        discordInvite = clean(discordInvite);
        botToken = clean(botToken);
        guildId = clean(guildId);
        channelId = clean(channelId);
        webhookUrl = clean(webhookUrl);
        consoleChannelId = clean(consoleChannelId);
        Map<String, List<String>> mappings = new LinkedHashMap<>();
        if (roleMappings != null) {
            roleMappings.forEach((role, targets) -> {
                List<String> cleaned = new ArrayList<>();
                if (targets != null) {
                    for (String target : targets) {
                        cleaned.add(clean(target));
                    }
                }
                mappings.put(clean(role), List.copyOf(cleaned));
            });
        }
        roleMappings = mappings;
    }

    List<String> validate() {
        List<String> problems = new ArrayList<>();
        if (!MODES.contains(mode)) {
            problems.add("mode must be one of disabled, hub, discord");
            return problems;
        }
        if (displayName.length() > 64) {
            problems.add("displayName must be at most 64 characters");
        }
        if (!discordInvite.isEmpty() && !isUrl(discordInvite, Set.of("https"))) {
            problems.add("discordInvite must be an https URL");
        }
        if (hub()) {
            if (!isUrl(hubUrl, Set.of("ws", "wss"))) {
                problems.add("hubUrl must be a ws:// or wss:// URL");
            }
            if (hubToken.isEmpty()) {
                problems.add("hubToken is required in hub mode");
            }
            if (!SERVER_ID.matcher(serverId).matches()) {
                problems.add("serverId is required in hub mode (letters, digits, '_' or '-', max 64)");
            }
        }
        if (discord()) {
            if (botToken.isEmpty()) {
                problems.add("botToken is required in discord mode");
            }
            requireSnowflake(problems, "guildId", guildId);
            requireSnowflake(problems, "channelId", channelId);
            if (!webhookUrl.isEmpty() && !isUrl(webhookUrl, Set.of("https"))) {
                problems.add("webhookUrl must be an https URL");
            }
            if (console) {
                requireSnowflake(problems, "consoleChannelId", consoleChannelId);
            }
        }
        roleMappings.forEach((role, targets) -> {
            if (!SNOWFLAKE.matcher(role).matches()) {
                problems.add("roleMappings keys must be Discord role IDs");
            }
            if (targets.isEmpty() || !targets.stream().allMatch(t -> ROLE_TARGET.matcher(t).matches())) {
                problems.add("roleMappings values must be non-empty lists of \"ftbranks:<rank>\" or \"luckperms:<group>\"");
            }
        });
        return problems.stream().distinct().toList();
    }

    @Override
    public String toString() {
        return "Config[mode=" + mode + ", serverId=" + serverId + ", guildId=" + guildId
                + ", channelId=" + channelId + ", verificationRequired=" + verificationRequired
                + ", globalChat=" + globalChat + ", console=" + console + ", roleMappings=" + roleMappings.size()
                + ", secrets=<redacted>]";
    }

    private static void requireSnowflake(List<String> problems, String field, String value) {
        if (!SNOWFLAKE.matcher(value).matches()) {
            problems.add(field + " must be a Discord snowflake ID");
        }
    }

    private static boolean isUrl(String value, Set<String> schemes) {
        try {
            URI uri = new URI(value);
            return uri.getScheme() != null && schemes.contains(uri.getScheme().toLowerCase(Locale.ROOT))
                    && uri.getHost() != null && !uri.getHost().isEmpty();
        } catch (URISyntaxException e) {
            return false;
        }
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    private static void writeAtomically(Path file, String content) throws IOException {
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(temp, content, StandardCharsets.UTF_8);
        try {
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
