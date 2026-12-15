package com.betterdiscordlink.transport.discord;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocalAuthorityTest {
    private static final String ALICE = "111111111111111111";
    private static final String BOB = "222222222222222222";
    private static final UUID STEVE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID ALEX = UUID.fromString("00000000-0000-0000-0000-000000000002");

    private final AtomicLong now = new AtomicLong(1_000_000L);
    private FakeHost host;
    private LocalAuthority authority;

    @BeforeEach
    void setUp() {
        host = new FakeHost();
        authority = new LocalAuthority(host::snapshot, host::receive, now::get, new Random(7));
    }

    @Test
    void freshInstallAnnouncesEmptyRevisionZeroSnapshot() {
        authority.announce();
        JsonObject snapshot = host.last("state.snapshot");
        assertEquals(0, snapshot.get("revision").getAsLong());
        assertEquals(0, snapshot.getAsJsonArray("links").size());
        assertEquals(1, snapshot.get("chunkCount").getAsInt());
        assertTrue(host.snapshot.initialized());
    }

    @Test
    void reserveIssuesUniqueSixDigitCodes() {
        authority.reserve(40);
        var challenges = host.last("challenge.reserved").getAsJsonArray("challenges");
        assertEquals(40, challenges.size());
        Set<String> codes = new HashSet<>();
        for (var element : challenges) {
            String code = element.getAsJsonObject().get("code").getAsString();
            assertTrue(code.matches("\\d{6}"));
            assertTrue(codes.add(code));
            assertEquals(now.get() + LocalAuthority.POOL_TTL_MS, element.getAsJsonObject().get("expiresAt").getAsLong());
        }
        authority.reserve(100);
        assertEquals(LocalAuthority.MAX_LIVE - 40, host.last("challenge.reserved").getAsJsonArray("challenges").size());
    }

    @Test
    void unboundCodeCannotVerify() {
        String[] challenge = reserveOne();
        assertEquals(LocalAuthority.Outcome.INVALID, authority.verify(ALICE, challenge[1], List.of()).outcome());
        assertTrue(host.of("state.delta").isEmpty());
    }

    @Test
    void boundCodeLinksWithRolesExactlyOnce() {
        authority.announce();
        String[] challenge = reserveOne();
        assertTrue(authority.bind(challenge[0], STEVE, "Steve", now.get() + 60_000));
        var result = authority.verify(ALICE, challenge[1], List.of("9", "8"));
        assertEquals(LocalAuthority.Outcome.LINKED, result.outcome());
        assertEquals(STEVE, result.uuid());
        var link = host.snapshot.links().get(STEVE);
        assertEquals(ALICE, link.discordId());
        assertEquals("Steve", link.lastName());
        assertEquals(Set.of("8", "9"), link.roles());
        assertEquals(1, host.snapshot.revision());
        assertEquals(LocalAuthority.Outcome.INVALID, authority.verify(ALICE, challenge[1], List.of()).outcome());
    }

    @Test
    void unpersistedLinkIsNotReportedAndCodeStaysUsable() {
        authority.announce();
        String[] challenge = reserveOne();
        authority.bind(challenge[0], STEVE, "Steve", 0);
        host.rejectState = true;
        assertEquals(LocalAuthority.Outcome.UNAVAILABLE, authority.verify(ALICE, challenge[1], List.of()).outcome());
        assertNull(host.snapshot.links().get(STEVE));
        host.rejectState = false;
        assertEquals(LocalAuthority.Outcome.LINKED, authority.verify(ALICE, challenge[1], List.of()).outcome());
        assertEquals(1, host.snapshot.revision());
    }

    @Test
    void linkingBeforeAnySnapshotInitializesFirst() {
        String[] challenge = reserveOne();
        authority.bind(challenge[0], STEVE, "Steve", 0);
        assertEquals(LocalAuthority.Outcome.LINKED, authority.verify(ALICE, challenge[1], List.of()).outcome());
        assertEquals(1, host.snapshot.revision());
        assertEquals(1, host.of("state.snapshot").size());
    }

    @Test
    void expiredBindingIsRejected() {
        String[] challenge = reserveOne();
        authority.bind(challenge[0], STEVE, "Steve", now.get() + 1_000);
        now.addAndGet(1_000);
        assertEquals(LocalAuthority.Outcome.INVALID, authority.verify(ALICE, challenge[1], List.of()).outcome());
    }

    @Test
    void cancelledAndRebindingInvalidateOldCodes() {
        String[] first = reserveOne();
        String[] second = reserveOne();
        authority.bind(first[0], STEVE, "Steve", 0);
        authority.bind(second[0], STEVE, "Steve", 0);
        assertEquals(LocalAuthority.Outcome.INVALID, authority.verify(ALICE, first[1], List.of()).outcome());
        authority.cancel(second[0]);
        assertEquals(LocalAuthority.Outcome.INVALID, authority.verify(ALICE, second[1], List.of()).outcome());
        assertFalse(authority.bind(first[0], ALEX, "Alex", 0));
    }

    @Test
    void bindCannotStealAnotherPlayersChallenge() {
        String[] challenge = reserveOne();
        assertTrue(authority.bind(challenge[0], STEVE, "Steve", 0));
        assertFalse(authority.bind(challenge[0], ALEX, "Alex", 0));
        assertEquals(STEVE, authority.verify(ALICE, challenge[1], List.of()).uuid());
    }

    @Test
    void bruteForceIsRateLimitedPerDiscordUser() {
        String[] challenge = reserveOne();
        authority.bind(challenge[0], STEVE, "Steve", 0);
        String wrong = challenge[1].equals("000000") ? "000001" : "000000";
        for (int i = 0; i < LocalAuthority.MAX_ATTEMPTS; i++) {
            assertEquals(LocalAuthority.Outcome.INVALID, authority.verify(ALICE, wrong, List.of()).outcome());
        }
        assertEquals(LocalAuthority.Outcome.RATE_LIMITED, authority.verify(ALICE, challenge[1], List.of()).outcome());
        assertEquals(LocalAuthority.Outcome.INVALID, authority.verify(BOB, wrong, List.of()).outcome());
        now.addAndGet(LocalAuthority.ATTEMPT_WINDOW_MS);
        assertEquals(LocalAuthority.Outcome.LINKED, authority.verify(ALICE, challenge[1], List.of()).outcome());
    }

    @Test
    void discordAccountCannotLinkASecondPlayer() {
        link(STEVE, ALICE);
        String[] challenge = reserveOne();
        authority.bind(challenge[0], ALEX, "Alex", 0);
        assertEquals(LocalAuthority.Outcome.ALREADY_LINKED, authority.verify(ALICE, challenge[1], List.of()).outcome());
        assertNull(host.snapshot.links().get(ALEX));
    }

    @Test
    void roleUpdatesOnlyEmitOnChange() {
        link(STEVE, ALICE);
        long revision = host.snapshot.revision();
        authority.roles(ALICE, List.of("1"));
        assertEquals(revision, host.snapshot.revision());
        authority.roles(ALICE, List.of("1", "2"));
        assertEquals(Set.of("1", "2"), host.snapshot.links().get(STEVE).roles());
        authority.roles(BOB, List.of("3"));
        assertEquals(revision + 1, host.snapshot.revision());
    }

    @Test
    void bansTrackLinkedUsersOnly() {
        link(STEVE, ALICE);
        authority.ban(BOB, true);
        assertFalse(host.snapshot.bans().contains(BOB));
        authority.ban(ALICE, true);
        assertTrue(host.snapshot.bans().contains(ALICE));
        assertTrue(host.snapshot.links().get(STEVE).banned());
        long revision = host.snapshot.revision();
        authority.ban(ALICE, true);
        assertEquals(revision, host.snapshot.revision());
        authority.ban(ALICE, false);
        assertFalse(host.snapshot.bans().contains(ALICE));
        assertFalse(host.snapshot.links().get(STEVE).banned());
    }

    private void link(UUID uuid, String discordId) {
        authority.announce();
        authority.link(uuid, discordId, "Steve", List.of("1"));
    }

    private String[] reserveOne() {
        authority.reserve(1);
        var challenge = host.last("challenge.reserved").getAsJsonArray("challenges").get(0).getAsJsonObject();
        return new String[]{challenge.get("challengeId").getAsString(), challenge.get("code").getAsString()};
    }
}
