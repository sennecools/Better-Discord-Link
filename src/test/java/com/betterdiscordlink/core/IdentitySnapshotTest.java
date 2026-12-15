package com.betterdiscordlink.core;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IdentitySnapshotTest {
    static final UUID STEVE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    static final UUID ALEX = UUID.fromString("00000000-0000-0000-0000-000000000002");

    static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    static IdentitySnapshot base() {
        return IdentitySnapshot.fromSnapshot(json("""
                {"revision":42,"links":[
                  {"uuid":"%s","discordId":"111","lastName":"Steve","roles":["r1","r2"],"banned":false},
                  {"uuid":"%s","discordId":"222","lastName":"Alex","roles":[],"banned":false}],
                 "bans":[{"discordId":"999","reason":"x"}]}
                """.formatted(STEVE, ALEX)));
    }

    @Test
    void emptyIsUninitialized() {
        assertFalse(IdentitySnapshot.empty().initialized());
        assertEquals(-1, IdentitySnapshot.empty().revision());
        assertThrows(IllegalStateException.class, () -> IdentitySnapshot.empty().applyDelta(json(
                "{\"revision\":1,\"prevRevision\":0,\"kind\":\"ban_update\",\"discordId\":\"1\",\"banned\":true}")));
    }

    @Test
    void parsesSnapshot() {
        IdentitySnapshot snapshot = base();
        assertTrue(snapshot.initialized());
        assertEquals(42, snapshot.revision());
        assertEquals(Set.of("r1", "r2"), snapshot.links().get(STEVE).roles());
        assertEquals(Set.of("999"), snapshot.bans());
        assertEquals(snapshot, IdentitySnapshot.fromSnapshot(snapshot.toJson()));
    }

    @Test
    void rejectsBadSnapshots() {
        assertThrows(IllegalArgumentException.class, () -> IdentitySnapshot.fromSnapshot(json("{\"links\":[],\"bans\":[]}")));
        assertThrows(IllegalArgumentException.class, () -> IdentitySnapshot.fromSnapshot(json("{\"revision\":-1,\"links\":[],\"bans\":[]}")));
        assertThrows(IllegalArgumentException.class, () -> IdentitySnapshot.fromSnapshot(json("{\"revision\":1.5,\"links\":[],\"bans\":[]}")));
        assertThrows(IllegalArgumentException.class, () -> IdentitySnapshot.fromSnapshot(json(
                "{\"revision\":1,\"links\":[{\"uuid\":\"nope\",\"discordId\":\"1\",\"roles\":[]}],\"bans\":[]}")));
        assertThrows(IllegalArgumentException.class, () -> IdentitySnapshot.fromSnapshot(json(
                "{\"revision\":1,\"links\":[{\"uuid\":\"%s\",\"discordId\":\"abc\",\"roles\":[]}],\"bans\":[]}".formatted(STEVE))));
        assertThrows(IllegalArgumentException.class, () -> IdentitySnapshot.fromSnapshot(json(
                "{\"revision\":1,\"links\":[{\"uuid\":\"%s\",\"discordId\":\"1\"}],\"bans\":[]}".formatted(STEVE))));
        assertThrows(IllegalArgumentException.class, () -> IdentitySnapshot.fromSnapshot(json(
                "{\"revision\":1,\"links\":[{\"uuid\":\"%s\",\"discordId\":\"1\",\"roles\":[1]}],\"bans\":[]}".formatted(STEVE))));
        assertThrows(IllegalArgumentException.class, () -> IdentitySnapshot.fromSnapshot(json(
                "{\"revision\":1,\"links\":[{\"uuid\":\"%1$s\",\"discordId\":\"1\",\"roles\":[]},{\"uuid\":\"%1$s\",\"discordId\":\"2\",\"roles\":[]}],\"bans\":[]}".formatted(STEVE))));
    }

    @Test
    void appliesLinkUpsertKeepingRolesWhenAbsent() {
        IdentitySnapshot next = base().applyDelta(json(
                "{\"revision\":43,\"prevRevision\":42,\"kind\":\"link_upsert\",\"uuid\":\"%s\",\"discordId\":\"111\",\"lastName\":\"Steve2\"}".formatted(STEVE)));
        assertEquals(43, next.revision());
        assertEquals("Steve2", next.links().get(STEVE).lastName());
        assertEquals(Set.of("r1", "r2"), next.links().get(STEVE).roles());
    }

    @Test
    void upsertNewLinkInheritsBan() {
        UUID other = UUID.randomUUID();
        IdentitySnapshot next = base().applyDelta(json(
                "{\"revision\":43,\"prevRevision\":42,\"kind\":\"link_upsert\",\"uuid\":\"%s\",\"discordId\":\"999\"}".formatted(other)));
        assertTrue(next.links().get(other).banned());
        assertEquals("", next.links().get(other).lastName());
    }

    @Test
    void rolesUpdateRequiresRolesAndNeverWipesOnMissing() {
        IdentitySnapshot base = base();
        assertThrows(IllegalArgumentException.class, () -> base.applyDelta(json(
                "{\"revision\":43,\"prevRevision\":42,\"kind\":\"roles_update\",\"discordId\":\"111\"}")));
        assertThrows(IllegalArgumentException.class, () -> base.applyDelta(json(
                "{\"revision\":43,\"prevRevision\":42,\"kind\":\"roles_update\",\"discordId\":\"111\",\"roles\":null}")));
        assertThrows(IllegalArgumentException.class, () -> base.applyDelta(json(
                "{\"revision\":43,\"prevRevision\":42,\"kind\":\"roles_update\",\"discordId\":\"111\",\"roles\":[\"ok\",{}]}")));
        assertEquals(Set.of("r1", "r2"), base.links().get(STEVE).roles());
        IdentitySnapshot next = base.applyDelta(json(
                "{\"revision\":43,\"prevRevision\":42,\"kind\":\"roles_update\",\"discordId\":\"111\",\"roles\":[\"r3\"]}"));
        assertEquals(Set.of("r3"), next.links().get(STEVE).roles());
        assertEquals(Set.of(), next.links().get(ALEX).roles());
    }

    @Test
    void removesLinks() {
        IdentitySnapshot byUuid = base().applyDelta(json(
                "{\"revision\":43,\"prevRevision\":42,\"kind\":\"link_remove\",\"uuid\":\"%s\",\"discordId\":\"111\"}".formatted(STEVE)));
        assertFalse(byUuid.links().containsKey(STEVE));
        assertTrue(byUuid.links().containsKey(ALEX));
        IdentitySnapshot byDiscord = base().applyDelta(json(
                "{\"revision\":43,\"prevRevision\":42,\"kind\":\"link_remove\",\"discordId\":\"222\"}"));
        assertFalse(byDiscord.links().containsKey(ALEX));
    }

    @Test
    void banUpdateTogglesBanAndLinks() {
        IdentitySnapshot banned = base().applyDelta(json(
                "{\"revision\":43,\"prevRevision\":42,\"kind\":\"ban_update\",\"discordId\":\"111\",\"banned\":true}"));
        assertTrue(banned.bans().contains("111"));
        assertTrue(banned.banned(banned.links().get(STEVE)));
        IdentitySnapshot unbanned = banned.applyDelta(json(
                "{\"revision\":44,\"prevRevision\":43,\"kind\":\"ban_update\",\"discordId\":\"111\",\"banned\":false}"));
        assertFalse(unbanned.banned(unbanned.links().get(STEVE)));
        assertThrows(IllegalArgumentException.class, () -> base().applyDelta(json(
                "{\"revision\":43,\"prevRevision\":42,\"kind\":\"ban_update\",\"discordId\":\"111\"}")));
    }

    @Test
    void detectsGapsAndIgnoresStaleDeltas() {
        IdentitySnapshot base = base();
        IdentitySnapshot.RevisionGapException gap = assertThrows(IdentitySnapshot.RevisionGapException.class, () -> base.applyDelta(json(
                "{\"revision\":45,\"prevRevision\":44,\"kind\":\"ban_update\",\"discordId\":\"1\",\"banned\":true}")));
        assertEquals(42, gap.currentRevision());
        assertSame(base, base.applyDelta(json(
                "{\"revision\":42,\"prevRevision\":41,\"kind\":\"ban_update\",\"discordId\":\"1\",\"banned\":true}")));
        assertThrows(IllegalArgumentException.class, () -> base.applyDelta(json(
                "{\"revision\":43,\"prevRevision\":43,\"kind\":\"ban_update\",\"discordId\":\"1\",\"banned\":true}")));
        assertThrows(IllegalArgumentException.class, () -> base.applyDelta(json(
                "{\"revision\":43,\"prevRevision\":42,\"kind\":\"mystery\",\"discordId\":\"1\"}")));
    }

    @Test
    void snapshotIsImmutable() {
        IdentitySnapshot snapshot = base();
        assertThrows(UnsupportedOperationException.class, () -> snapshot.links().clear());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.links().get(STEVE).roles().clear());
    }
}
