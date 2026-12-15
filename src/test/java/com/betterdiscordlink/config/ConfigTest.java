package com.betterdiscordlink.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigTest {
    private static final String GUILD = "123456789012345678";
    private static final String CHANNEL = "223456789012345678";

    @TempDir
    Path dir;

    @Test
    void missingFileWritesDisabledDefaults() throws IOException {
        Config config = Config.load(dir);
        assertEquals("disabled", config.mode);
        assertTrue(config.disabled());
        assertTrue(config.verificationRequired);
        assertTrue(config.globalChat);
        assertFalse(config.console);
        assertTrue(Files.exists(dir.resolve(Config.FILE_NAME)));
        assertEquals("disabled", Config.load(dir).mode);
    }

    @Test
    void validHubConfigIsNormalized() throws IOException {
        write("""
                {"mode": " HUB ", "hubUrl": "wss://hub.example/mc-link/ws", "hubToken": " tok ", "serverId": "atm10",
                 "roleMappings": {"%s": ["ftbranks:vip", "luckperms:donor"]}}
                """.formatted(GUILD));
        Config config = Config.load(dir);
        assertTrue(config.hub());
        assertEquals("tok", config.hubToken);
        assertEquals(List.of("ftbranks:vip", "luckperms:donor"), config.roleMappings.get(GUILD));
    }

    @Test
    void hubModeRequiresUrlTokenAndServerIdWithoutLeakingValues() {
        write("""
                {"mode": "hub", "hubUrl": "http://supersecret.example", "hubToken": "", "serverId": "bad id!"}
                """);
        IOException error = assertThrows(IOException.class, () -> Config.load(dir));
        assertTrue(error.getMessage().contains("hubUrl"));
        assertTrue(error.getMessage().contains("hubToken"));
        assertTrue(error.getMessage().contains("serverId"));
        assertFalse(error.getMessage().contains("supersecret"));
    }

    @Test
    void discordModeValidatesSnowflakesAndConsoleChannel() {
        write("""
                {"mode": "discord", "botToken": "abc", "guildId": "12", "channelId": "%s", "console": true}
                """.formatted(CHANNEL));
        IOException error = assertThrows(IOException.class, () -> Config.load(dir));
        assertTrue(error.getMessage().contains("guildId"));
        assertTrue(error.getMessage().contains("consoleChannelId"));
        assertFalse(error.getMessage().contains("channelId must"));
    }

    @Test
    void validDiscordConfigLoads() throws IOException {
        write("""
                {"mode": "discord", "botToken": "abc", "guildId": "%s", "channelId": "%s",
                 "webhookUrl": "https://discord.com/api/webhooks/1/x"}
                """.formatted(GUILD, CHANNEL));
        assertTrue(Config.load(dir).discord());
    }

    @Test
    void rejectsUnknownModeAndBadRoleMappings() {
        write("{\"mode\": \"both\"}");
        assertThrows(IOException.class, () -> Config.load(dir));
        write("""
                {"roleMappings": {"%s": ["essentials:vip"]}}
                """.formatted(GUILD));
        IOException error = assertThrows(IOException.class, () -> Config.load(dir));
        assertTrue(error.getMessage().contains("roleMappings"));
    }

    @Test
    void rejectsMalformedJsonAndNonHttpsInvite() {
        write("{\"mode\": ");
        assertThrows(IOException.class, () -> Config.load(dir));
        write("{\"discordInvite\": \"http://discord.gg/x\"}");
        assertThrows(IOException.class, () -> Config.load(dir));
    }

    @Test
    void explicitNullsBecomeDefaults() throws IOException {
        write("{\"mode\": null, \"hubToken\": null, \"roleMappings\": null}");
        Config config = Config.load(dir);
        assertEquals("disabled", config.mode);
        assertEquals("", config.hubToken);
        assertTrue(config.roleMappings.isEmpty());
    }

    @Test
    void newOptionsDefaultSafely() throws IOException {
        Config config = Config.load(dir);
        assertTrue(config.requiredRoleIds.isEmpty());
        assertTrue(config.deniedRoleIds.isEmpty());
        assertTrue(config.hiddenPlayers.isEmpty());
        assertTrue(config.staffRoleIds.isEmpty());
        assertEquals("", config.verifiedRoleId);
        assertEquals("3d", config.avatarStyle);
        assertFalse(config.remoteCommands.enabled);
        assertEquals(Config.DEFAULT_REMOTE_PREFIXES, config.remoteCommands.allowedPrefixes);
        String written = Files.readString(dir.resolve(Config.FILE_NAME));
        assertTrue(written.contains("\"remoteCommands\""));
        assertTrue(written.contains("\"requiredRoleIds\""));
    }

    @Test
    void newOptionsAreNormalizedAndValidated() throws IOException {
        write("""
                {"requiredRoleIds": [" %s ", "%s"], "hiddenPlayers": ["069A79F4-44E9-4726-A5BE-FCA90E38AAF5"],
                 "avatarStyle": " 2D ", "remoteCommands": {"enabled": true, "allowedPrefixes": ["/List", " whitelist   add ", ""]}}
                """.formatted(GUILD, GUILD));
        Config config = Config.load(dir);
        assertEquals(List.of(GUILD), config.requiredRoleIds);
        assertEquals(List.of("069a79f4-44e9-4726-a5be-fca90e38aaf5"), config.hiddenPlayers);
        assertEquals("2d", config.avatarStyle);
        assertEquals(List.of("list", "whitelist add"), config.remoteCommands.allowedPrefixes);

        write("""
                {"deniedRoleIds": ["admins"], "hiddenPlayers": ["Steve"], "avatarStyle": "3D-ish",
                 "mode": "discord", "botToken": "abc", "guildId": "%s", "channelId": "%s", "verifiedRoleId": "x",
                 "staffRoleIds": ["mods"]}
                """.formatted(GUILD, CHANNEL));
        IOException error = assertThrows(IOException.class, () -> Config.load(dir));
        for (String field : List.of("deniedRoleIds", "hiddenPlayers", "avatarStyle", "verifiedRoleId", "staffRoleIds")) {
            assertTrue(error.getMessage().contains(field), field);
        }
    }

    @Test
    void toStringRedactsSecrets() {
        Config config = new Config();
        config.hubToken = "hub-secret";
        config.botToken = "bot-secret";
        config.webhookUrl = "https://discord.com/api/webhooks/1/hook-secret";
        String text = config.toString();
        assertFalse(text.contains("hub-secret"));
        assertFalse(text.contains("bot-secret"));
        assertFalse(text.contains("hook-secret"));
    }

    private void write(String json) {
        try {
            Files.writeString(dir.resolve(Config.FILE_NAME), json);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }
}
