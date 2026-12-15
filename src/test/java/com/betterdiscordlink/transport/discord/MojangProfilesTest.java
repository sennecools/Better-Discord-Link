package com.betterdiscordlink.transport.discord;

import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MojangProfilesTest {
    @Test
    void parsesUndashedProfileId() {
        Optional<MojangProfiles.Profile> profile = MojangProfiles.parse(200,
                "{\"id\":\"069a79f444e94726a5befca90e38aaf5\",\"name\":\"Notch\"}");
        assertEquals(UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5"), profile.orElseThrow().uuid());
        assertEquals("Notch", profile.orElseThrow().name());
        assertEquals(UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff"),
                MojangProfiles.undashed("ffffffffffffffffffffffffffffffff"));
    }

    @Test
    void unknownPlayerIsEmpty() {
        assertTrue(MojangProfiles.parse(204, "").isEmpty());
        assertTrue(MojangProfiles.parse(404, "{\"errorMessage\":\"Couldn't find any profile with name Nobody\"}").isEmpty());
    }

    @Test
    void failuresAndMalformedProfilesThrow() {
        assertThrows(IllegalStateException.class, () -> MojangProfiles.parse(429, ""));
        assertThrows(IllegalStateException.class, () -> MojangProfiles.parse(500, "oops"));
        assertThrows(IllegalStateException.class, () -> MojangProfiles.parse(200, "{\"id\":\"nope\",\"name\":\"Notch\"}"));
        assertThrows(IllegalStateException.class, () -> MojangProfiles.parse(200, "{not json"));
    }

    @Test
    void namesAreValidatedBeforeAnyRequest() {
        assertTrue(MojangProfiles.validName("senne1009"));
        assertTrue(MojangProfiles.validName("A_b"));
        assertFalse(MojangProfiles.validName("bad name"));
        assertFalse(MojangProfiles.validName("../../x"));
        assertFalse(MojangProfiles.validName("x".repeat(17)));
        assertFalse(MojangProfiles.validName(null));
        MojangProfiles profiles = new MojangProfiles();
        try {
            assertTrue(profiles.lookup("bad name").join().isEmpty());
        } finally {
            profiles.close();
        }
    }
}
