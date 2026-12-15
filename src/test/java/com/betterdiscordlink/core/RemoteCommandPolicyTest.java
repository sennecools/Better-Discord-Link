package com.betterdiscordlink.core;

import com.betterdiscordlink.config.Config;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RemoteCommandPolicyTest {
    private static final List<String> DEFAULTS = Config.DEFAULT_REMOTE_PREFIXES;

    @Test
    void disabledRejectsEverything() {
        RemoteCommandPolicy.Verdict verdict = RemoteCommandPolicy.check(false, DEFAULTS, "list");
        assertFalse(verdict.allowed());
        assertTrue(verdict.error().contains("disabled"));
    }

    @Test
    void acceptsAllowlistedBaseCommandsWithArguments() {
        assertEquals("list", RemoteCommandPolicy.check(true, DEFAULTS, "list").command());
        assertEquals("say hello there", RemoteCommandPolicy.check(true, DEFAULTS, "/say hello there").command());
        assertEquals("WHITELIST add Steve", RemoteCommandPolicy.check(true, DEFAULTS, "  WHITELIST add Steve ").command());
        assertTrue(RemoteCommandPolicy.check(true, DEFAULTS, "kick Steve griefing").allowed());
    }

    @Test
    void rejectsCommandsOutsideTheAllowlist() {
        for (String command : List.of("op Steve", "stop", "deop senne1009", "listen", "execute run op Steve", "saying")) {
            RemoteCommandPolicy.Verdict verdict = RemoteCommandPolicy.check(true, DEFAULTS, command);
            assertFalse(verdict.allowed(), command);
            assertTrue(verdict.error().contains("allowedPrefixes"), command);
        }
    }

    @Test
    void multiWordPrefixesOnlyAllowThatSubcommand() {
        List<String> prefixes = List.of("whitelist add");
        assertTrue(RemoteCommandPolicy.check(true, prefixes, "whitelist  add Steve").allowed());
        assertFalse(RemoteCommandPolicy.check(true, prefixes, "whitelist remove Steve").allowed());
        assertFalse(RemoteCommandPolicy.check(true, prefixes, "whitelist").allowed());
    }

    @Test
    void wildcardMustBeConfiguredExplicitly() {
        assertTrue(RemoteCommandPolicy.check(true, List.of("*"), "stop").allowed());
        assertFalse(RemoteCommandPolicy.check(true, Collections.emptyList(), "list").allowed());
    }

    @Test
    void rejectsEmptyOversizedAndMultilineCommands() {
        assertFalse(RemoteCommandPolicy.check(true, DEFAULTS, null).allowed());
        assertFalse(RemoteCommandPolicy.check(true, DEFAULTS, " / ").allowed());
        assertFalse(RemoteCommandPolicy.check(true, DEFAULTS, "say " + "x".repeat(RemoteCommandPolicy.MAX_COMMAND)).allowed());
        assertFalse(RemoteCommandPolicy.check(true, DEFAULTS, "say hi\nop Steve").allowed());
    }

    @Test
    void outputIsJoinedAndCapped() {
        assertEquals("a\nb", RemoteCommandPolicy.output(List.of("a", "b")));
        String capped = RemoteCommandPolicy.output(List.of("x".repeat(RemoteCommandPolicy.MAX_OUTPUT + 10)));
        assertEquals(RemoteCommandPolicy.MAX_OUTPUT, capped.length());
        assertTrue(capped.endsWith("…"));
    }
}
