package com.betterdiscordlink.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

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
import java.util.stream.Stream;

public final class Config {
    public static final String FILE_NAME = "config.json";
    public static final String MODE_DISABLED = "disabled";
    public static final String MODE_HUB = "hub";
    public static final String MODE_DISCORD = "discord";
    public static final String AVATAR_3D = "3d";
    public static final String AVATAR_2D = "2d";
    public static final List<String> DEFAULT_REMOTE_PREFIXES = List.of("list", "tps", "say", "whitelist", "kick", "bdl");
    public static final String DEFAULT_MAINTENANCE_MESSAGE = "Server is currently in maintenance mode. Please check Discord for updates!";
    public static final String DEFAULT_VERIFICATION_MESSAGE = """
            &r
            &f&lOne step left!&r


            {big_code}


            <#DDDDDD>1.  Join our Discord:  <#5CE1FF>{invite}

            <#DDDDDD>2.  Type there:  <#6DFF7A>/verify {code}


            <#999999>Then join again. You only do this once.""";
    /** Default up to 1.1.1: still shown for codes that cannot be drawn large. */
    public static final String PREVIOUS_VERIFICATION_MESSAGE = """
            &6&lThis server is whitelisted!

            &f1. Join our Discord
            &b&n{invite}

            &f2. Run this command on Discord
            &a&l/verify {code}""";

    private static final int MAX_VERIFICATION_MESSAGE = 1024;
    private static final int MAX_JOIN_LEAVE_MESSAGE = 256;
    private static final Set<String> MODES = Set.of(MODE_DISABLED, MODE_HUB, MODE_DISCORD);
    private static final Pattern SNOWFLAKE = Pattern.compile("\\d{17,20}");
    private static final Pattern SERVER_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern UUID_TEXT = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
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
    public String verificationMessage = DEFAULT_VERIFICATION_MESSAGE;
    public JoinLeaveMessages joinLeaveMessages = new JoinLeaveMessages();
    public boolean globalChat = true;
    public boolean visibleAdvancementsOnly = false;
    public boolean console = false;
    public Map<String, List<String>> roleMappings = new LinkedHashMap<>();
    public List<String> requiredRoleIds = new ArrayList<>();
    public List<String> deniedRoleIds = new ArrayList<>();
    public List<String> hiddenPlayers = new ArrayList<>();
    public List<String> staffRoleIds = new ArrayList<>();
    public String verifiedRoleId = "";
    public String avatarStyle = AVATAR_3D;
    public RemoteCommands remoteCommands = new RemoteCommands();
    public volatile boolean maintenanceMode = false;
    public String maintenanceMessage = DEFAULT_MAINTENANCE_MESSAGE;
    public boolean allowOpsDuringMaintenance = true;

    public static final class JoinLeaveMessages {
        public static final String DEFAULT_JOIN = "&a+ &f{player} &7joined";
        public static final String DEFAULT_LEAVE = "&c- &f{player} &7left";
        public static final String DEFAULT_DISCORD_JOIN = "{player} joined the server";
        public static final String DEFAULT_DISCORD_LEAVE = "{player} left the server";

        public boolean enabled = true;
        public String join = DEFAULT_JOIN;
        public String leave = DEFAULT_LEAVE;
        public String discordJoin = DEFAULT_DISCORD_JOIN;
        public String discordLeave = DEFAULT_DISCORD_LEAVE;

        private void normalize() {
            join = cleanOr(join, DEFAULT_JOIN);
            leave = cleanOr(leave, DEFAULT_LEAVE);
            discordJoin = cleanOr(discordJoin, DEFAULT_DISCORD_JOIN);
            discordLeave = cleanOr(discordLeave, DEFAULT_DISCORD_LEAVE);
        }
    }

    public static final class RemoteCommands {
        public boolean enabled = false;
        public List<String> allowedPrefixes = new ArrayList<>(DEFAULT_REMOTE_PREFIXES);
    }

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

    public void setMaintenanceMode(Path directory, boolean enabled) throws IOException {
        Path file = directory.resolve(FILE_NAME);
        JsonObject json;
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            JsonElement parsed = JsonParser.parseReader(reader);
            if (parsed == null || !parsed.isJsonObject()) {
                throw new IOException(FILE_NAME + " must contain a JSON object");
            }
            json = parsed.getAsJsonObject();
        } catch (JsonParseException e) {
            throw new IOException(FILE_NAME + " is not valid JSON: " + e.getMessage());
        }
        json.addProperty("maintenanceMode", enabled);
        writeAtomically(file, GSON.toJson(json));
        this.maintenanceMode = enabled;
    }

    /** The name players see for this server. */
    public String label() {
        return cleanOr(displayName, cleanOr(serverId, "Server"));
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
        verifiedRoleId = clean(verifiedRoleId);
        avatarStyle = clean(avatarStyle).toLowerCase(Locale.ROOT);
        if (avatarStyle.isEmpty()) {
            avatarStyle = AVATAR_3D;
        }
        maintenanceMessage = cleanOr(maintenanceMessage, DEFAULT_MAINTENANCE_MESSAGE);
        verificationMessage = cleanOr(verificationMessage, DEFAULT_VERIFICATION_MESSAGE);
        if (verificationMessage.equals(PREVIOUS_VERIFICATION_MESSAGE)) {
            verificationMessage = DEFAULT_VERIFICATION_MESSAGE;
        }
        if (joinLeaveMessages == null) {
            joinLeaveMessages = new JoinLeaveMessages();
        }
        joinLeaveMessages.normalize();
        requiredRoleIds = cleanList(requiredRoleIds, false);
        deniedRoleIds = cleanList(deniedRoleIds, false);
        hiddenPlayers = cleanList(hiddenPlayers, true);
        staffRoleIds = cleanList(staffRoleIds, false);
        if (remoteCommands == null) {
            remoteCommands = new RemoteCommands();
        }
        List<String> prefixes = new ArrayList<>();
        for (String prefix : remoteCommands.allowedPrefixes == null ? List.<String>of() : remoteCommands.allowedPrefixes) {
            String cleaned = clean(prefix).replaceFirst("^/+", "").replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
            if (!cleaned.isEmpty() && !prefixes.contains(cleaned)) {
                prefixes.add(cleaned);
            }
        }
        remoteCommands.allowedPrefixes = List.copyOf(prefixes);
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
        if (!verificationMessage.contains("{code}") && !verificationMessage.contains("{big_code}")) {
            problems.add("verificationMessage must contain {code} or {big_code}");
        }
        if (verificationMessage.length() > MAX_VERIFICATION_MESSAGE) {
            problems.add("verificationMessage must be at most " + MAX_VERIFICATION_MESSAGE + " characters");
        }
        if (Stream.of(joinLeaveMessages.join, joinLeaveMessages.leave, joinLeaveMessages.discordJoin,
                joinLeaveMessages.discordLeave).anyMatch(message -> message.length() > MAX_JOIN_LEAVE_MESSAGE)) {
            problems.add("joinLeaveMessages must be at most " + MAX_JOIN_LEAVE_MESSAGE + " characters each");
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
            if (!verifiedRoleId.isEmpty()) {
                requireSnowflake(problems, "verifiedRoleId", verifiedRoleId);
            }
        }
        if (!AVATAR_3D.equals(avatarStyle) && !AVATAR_2D.equals(avatarStyle)) {
            problems.add("avatarStyle must be \"3d\" or \"2d\"");
        }
        requireSnowflakes(problems, "requiredRoleIds", requiredRoleIds);
        requireSnowflakes(problems, "deniedRoleIds", deniedRoleIds);
        requireSnowflakes(problems, "staffRoleIds", staffRoleIds);
        if (!hiddenPlayers.stream().allMatch(id -> UUID_TEXT.matcher(id).matches())) {
            problems.add("hiddenPlayers must be a list of player UUIDs");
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
                + ", requiredRoleIds=" + requiredRoleIds.size() + ", deniedRoleIds=" + deniedRoleIds.size()
                + ", hiddenPlayers=" + hiddenPlayers.size() + ", remoteCommands=" + remoteCommands.enabled
                + ", secrets=<redacted>]";
    }

    private static void requireSnowflake(List<String> problems, String field, String value) {
        if (!SNOWFLAKE.matcher(value).matches()) {
            problems.add(field + " must be a Discord snowflake ID");
        }
    }

    private static void requireSnowflakes(List<String> problems, String field, List<String> values) {
        if (!values.stream().allMatch(value -> SNOWFLAKE.matcher(value).matches())) {
            problems.add(field + " must be a list of Discord role IDs");
        }
    }

    private static List<String> cleanList(List<String> values, boolean lowerCase) {
        List<String> cleaned = new ArrayList<>();
        if (values != null) {
            for (String value : values) {
                String item = lowerCase ? clean(value).toLowerCase(Locale.ROOT) : clean(value);
                if (!item.isEmpty() && !cleaned.contains(item)) {
                    cleaned.add(item);
                }
            }
        }
        return List.copyOf(cleaned);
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

    private static String cleanOr(String value, String fallback) {
        String cleaned = clean(value);
        return cleaned.isEmpty() ? fallback : cleaned;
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
