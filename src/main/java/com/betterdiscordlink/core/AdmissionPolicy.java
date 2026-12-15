package com.betterdiscordlink.core;

import java.util.Objects;
import java.util.UUID;

public final class AdmissionPolicy {
    public static final String UNAVAILABLE = "Discord verification is temporarily unavailable. Please try again shortly.";
    public static final String BANNED = "You are not allowed to join this server.";
    public static final String VERIFY = "This server requires Discord verification.";

    public record Decision(boolean allowed, String code, String reason) {
        private static final Decision ALLOW = new Decision(true, null, null);

        public Decision {
            if (allowed && (code != null || reason != null)) {
                throw new IllegalArgumentException("an allowed decision carries no code or reason");
            }
            if (code != null && reason == null) {
                throw new IllegalArgumentException("a challenge needs a reason");
            }
        }

        public static Decision allow() {
            return ALLOW;
        }

        public static Decision deny(String reason) {
            return new Decision(false, null, Objects.requireNonNull(reason, "reason"));
        }

        public static Decision challenge(String code, String reason) {
            return new Decision(false, Objects.requireNonNull(code, "code"), reason);
        }

        public static Decision vanillaDenied() {
            return new Decision(false, null, null);
        }
    }

    public Decision decide(boolean vanillaAllowed, UUID uuid, String name, IdentitySnapshot snapshot,
                           boolean required, ChallengePool pool) {
        Objects.requireNonNull(uuid, "uuid");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(pool, "pool");
        if (!vanillaAllowed) {
            return Decision.vanillaDenied();
        }
        if (!snapshot.initialized()) {
            return required ? Decision.deny(UNAVAILABLE) : Decision.allow();
        }
        IdentitySnapshot.Link link = snapshot.links().get(uuid);
        if (link != null) {
            if (snapshot.banned(link)) {
                return Decision.deny(BANNED);
            }
            pool.cancel(uuid);
            return Decision.allow();
        }
        if (!required) {
            return Decision.allow();
        }
        String code = pool.bind(uuid, name);
        return code == null ? Decision.deny(UNAVAILABLE) : Decision.challenge(code, VERIFY);
    }
}
