package com.betterdiscordlink.console;

import com.betterdiscordlink.config.Config;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RedactorTest {
    final Redactor redactor = new Redactor(List.of());

    @Test
    void masksIpv4WithPort() {
        assertEquals("Steve[/[redacted-ip]:51234] logged in", redactor.redact("Steve[/203.0.113.7:51234] logged in"));
        assertEquals("[redacted-ip]", redactor.redact("255.255.255.255"));
    }

    @Test
    void keepsVersionsAndNonAddresses() {
        assertEquals("Starting minecraft 1.21.1 with neoforge 21.1.172", redactor.redact("Starting minecraft 1.21.1 with neoforge 21.1.172"));
        assertEquals("999.1.1.1", redactor.redact("999.1.1.1"));
    }

    @Test
    void masksIpv6Forms() {
        assertEquals("from [redacted-ip]", redactor.redact("from 2001:db8:85a3:0:0:8a2e:370:7334"));
        assertEquals("from [redacted-ip]", redactor.redact("from 2001:db8::1"));
        assertEquals("from [redacted-ip]", redactor.redact("from ::1"));
        assertEquals("[[redacted-ip]]:25565", redactor.redact("[fe80::1ff:fe23:4567:890a]:25565"));
        assertEquals("from [redacted-ip]", redactor.redact("from ::ffff:192.0.2.128"));
        assertEquals("from [redacted-ip]: refused", redactor.redact("from 2001:db8::1: refused"));
        assertEquals("peer [redacted-ip]", redactor.redact("peer fe80::1%eth0"));
    }

    @Test
    void keepsTimesAndMethodReferences() {
        assertEquals("[12:00:00 INFO] Done", redactor.redact("[12:00:00 INFO] Done"));
        assertEquals("Foo::bar called", redactor.redact("Foo::bar called"));
        assertEquals("aa:bb:cc:dd:ee:ff", redactor.redact("aa:bb:cc:dd:ee:ff"));
    }

    @Test
    void masksBearerTokensCaseInsensitively() {
        assertEquals("Authorization: Bearer [redacted]", redactor.redact("Authorization: Bearer abc.DEF-123_xyz=="));
        assertEquals("bearer [redacted] sent", redactor.redact("bearer s3cr3t-value sent"));
    }

    @Test
    void masksDiscordWebhookUrls() {
        String url = "https://discord.com/api/webhooks/123456789012345678/AbCd-ef_GhIjKlMnOpQrStUvWxYz0123456789";
        assertEquals("posting to [redacted]", redactor.redact("posting to " + url));
        assertEquals("[redacted]", redactor.redact("https://discordapp.com/api/v10/webhooks/123456789012345678/abc_DEF-1?wait=true"));
        assertEquals("[redacted]", redactor.redact("HTTPS://canary.discord.com/api/webhooks/1/x"));
    }

    @Test
    void masksDiscordBotTokenShape() {
        String token = String.join(".", "MTA0NzE5MjY1MDU2ODA0NjQ2NA", "GabcDE", "abcdefghijklmnopqrstuvwxyz0123456789");
        assertFalse(redactor.redact("login " + token).contains("MTA0NzE5"));
    }

    @Test
    void masksSixDigitCodesOnly() {
        assertEquals("code [redacted] expired", redactor.redact("code 482910 expired"));
        assertEquals("id 12345 and 1234567", redactor.redact("id 12345 and 1234567"));
        assertEquals("snowflake 123456789012345678", redactor.redact("snowflake 123456789012345678"));
    }

    @Test
    void masksSensitiveCommandArguments() {
        assertEquals("Steve issued server command: /verify [redacted]", redactor.redact("Steve issued server command: /verify abc"));
        assertEquals("Steve issued server command: /login [redacted]", redactor.redact("Steve issued server command: /login hunter2"));
        assertEquals("Steve issued server command: /register [redacted]", redactor.redact("Steve issued server command: /register hunter2 hunter2"));
        assertEquals("Steve issued server command: /discord [redacted]", redactor.redact("Steve issued server command: /discord link xyz"));
        assertEquals("ran /LOGIN [redacted]", redactor.redact("ran /LOGIN pw"));
        assertEquals("Steve issued server command: /list", redactor.redact("Steve issued server command: /list"));
        assertEquals("/home/l/x", redactor.redact("/home/l/x"));
    }

    @Test
    void masksKeyValueSecrets() {
        assertEquals("token=[redacted] ok", redactor.redact("token=abcdef123 ok"));
        assertEquals("{\"password\": \"[redacted]\"}", redactor.redact("{\"password\": \"hunter2\"}"));
        assertEquals("api_key: [redacted]", redactor.redact("api_key: sk-live-1"));
    }

    @Test
    void masksConfiguredSecretsLongestFirst() {
        Redactor withSecrets = new Redactor(List.of("topsecret", "topsecretplus", "ab", "  ", ""));
        assertEquals("a [redacted] b [redacted] ab", withSecrets.redact("a topsecretplus b topsecret ab"));
    }

    @Test
    void masksSecretsContainingRegexMetacharacters() {
        Redactor withSecrets = new Redactor(List.of("p$a.*(x)"));
        assertEquals("pw=[redacted]!", withSecrets.redact("pw=p$a.*(x)!"));
    }

    @Test
    void forConfigCoversTokensAndWebhookSecret() {
        Config config = new Config();
        config.hubToken = "hub-token-value-1";
        config.botToken = "bot-token-value-2";
        config.webhookUrl = "https://example.invalid/hooks/12345/webhook-secret-3?x=1";
        Redactor configured = Redactor.forConfig(config);
        String out = configured.redact("a hub-token-value-1 b bot-token-value-2 c webhook-secret-3 d");
        assertEquals("a [redacted] b [redacted] c [redacted] d", out);
        assertEquals("", Redactor.forConfig(new Config()).redact(null));
    }

    @Test
    void redactsLiteralSecretBeforePatterns() {
        Redactor withSecrets = new Redactor(List.of("203.0.113.9"));
        assertTrue(withSecrets.redact("host 203.0.113.9").contains("[redacted]"));
    }

    @Test
    void handlesLargeAdversarialInputQuickly() {
        String input = ":".repeat(20_000) + "1".repeat(20_000) + "a:".repeat(10_000);
        long start = System.nanoTime();
        redactor.redact(input);
        assertTrue((System.nanoTime() - start) / 1_000_000 < 2_000);
    }
}
