package com.betterdiscordlink.mixin;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.betterdiscordlink.core.AdmissionPolicy;
import org.junit.jupiter.api.Test;

class LoginGateTest {
    @Test
    void privateTextCarriesCodeAndInvite() {
        assertEquals(AdmissionPolicy.VERIFY + "\n\nYour verification code: 482910"
                        + "\nRun /verify 482910 in our Discord server:\nhttps://discord.gg/example",
                LoginGate.privateText(AdmissionPolicy.VERIFY, "482910", " https://discord.gg/example "));
    }

    @Test
    void privateTextWithoutInviteEndsTheSentence() {
        assertEquals(AdmissionPolicy.VERIFY + "\n\nYour verification code: 000123"
                        + "\nRun /verify 000123 in our Discord server.",
                LoginGate.privateText(AdmissionPolicy.VERIFY, "000123", "  "));
    }
}
