package com.betterdiscordlink.core;

import com.betterdiscordlink.core.AdmissionPolicy.Decision;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.betterdiscordlink.core.IdentitySnapshotTest.ALEX;
import static com.betterdiscordlink.core.IdentitySnapshotTest.STEVE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdmissionPolicyTest {
    final AdmissionPolicy policy = new AdmissionPolicy();
    final List<String> sent = new ArrayList<>();
    final ChallengePool pool = new ChallengePool((type, data) -> sent.add(type), () -> 0L);

    void stock() {
        pool.accept(JsonParser.parseString(
                "{\"challenges\":[{\"challengeId\":\"c1\",\"code\":\"482910\",\"expiresAt\":300000}]}").getAsJsonObject());
    }

    @Test
    void preservesVanillaDenial() {
        Decision decision = policy.decide(false, STEVE, "Steve", IdentitySnapshotTest.base(), true, pool);
        assertEquals(new Decision(false, null, null), decision);
        assertTrue(sent.isEmpty());
    }

    @Test
    void failsClosedWhenUninitializedAndRequired() {
        Decision decision = policy.decide(true, STEVE, "Steve", IdentitySnapshot.empty(), true, pool);
        assertFalse(decision.allowed());
        assertNull(decision.code());
        assertEquals(AdmissionPolicy.UNAVAILABLE, decision.reason());
        assertTrue(policy.decide(true, STEVE, "Steve", IdentitySnapshot.empty(), false, pool).allowed());
    }

    @Test
    void allowsCachedVerifiedPlayer() {
        assertEquals(Decision.allow(), policy.decide(true, STEVE, "Steve", IdentitySnapshotTest.base(), true, pool));
    }

    @Test
    void deniesBannedEvenWhenNotRequired() {
        IdentitySnapshot banned = IdentitySnapshotTest.base().applyDelta(IdentitySnapshotTest.json(
                "{\"revision\":43,\"prevRevision\":42,\"kind\":\"ban_update\",\"discordId\":\"222\",\"banned\":true}"));
        for (boolean required : new boolean[]{true, false}) {
            Decision decision = policy.decide(true, ALEX, "Alex", banned, required, pool);
            assertFalse(decision.allowed());
            assertNull(decision.code());
            assertEquals(AdmissionPolicy.BANNED, decision.reason());
        }
    }

    @Test
    void challengesUnlinkedPlayer() {
        stock();
        UUID stranger = UUID.randomUUID();
        Decision decision = policy.decide(true, stranger, "New", IdentitySnapshotTest.base(), true, pool);
        assertEquals(new Decision(false, "482910", AdmissionPolicy.VERIFY), decision);
        assertEquals(decision, policy.decide(true, stranger, "New", IdentitySnapshotTest.base(), true, pool));
        assertEquals(List.of("challenge.bind"), sent);
    }

    @Test
    void deniesGenericallyWhenPoolEmpty() {
        Decision decision = policy.decide(true, UUID.randomUUID(), "New", IdentitySnapshotTest.base(), true, pool);
        assertEquals(Decision.deny(AdmissionPolicy.UNAVAILABLE), decision);
    }

    @Test
    void allowsUnlinkedWhenNotRequired() {
        assertTrue(policy.decide(true, UUID.randomUUID(), "New", IdentitySnapshotTest.base(), false, pool).allowed());
    }

    @Test
    void verifiedPlayerReleasesBoundChallenge() {
        stock();
        IdentitySnapshot base = IdentitySnapshotTest.base();
        UUID player = UUID.randomUUID();
        policy.decide(true, player, "New", base, true, pool);
        IdentitySnapshot linked = base.applyDelta(IdentitySnapshotTest.json(
                "{\"revision\":43,\"prevRevision\":42,\"kind\":\"link_upsert\",\"uuid\":\"%s\",\"discordId\":\"333\",\"roles\":[]}".formatted(player)));
        assertTrue(policy.decide(true, player, "New", linked, true, pool).allowed());
        assertEquals(List.of("challenge.bind", "challenge.cancel"), sent);
    }

    @Test
    void decisionInvariants() {
        assertThrows(IllegalArgumentException.class, () -> new Decision(true, "123456", null));
        assertThrows(IllegalArgumentException.class, () -> new Decision(false, "123456", null));
    }
}
