package com.betterdiscordlink.core;

import java.util.Collection;
import java.util.Collections;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public final class AdmissionPolicy {
    public static final String UNAVAILABLE = "Discord verification is temporarily unavailable. Please try again shortly.";
    public static final String BANNED = "You are not allowed to join this server.";
    public static final String VERIFY = "This server requires Discord verification.";
    public static final String ROLE_DENIED = "One of your Discord roles is not allowed to join this server.";
    public static final String ROLE_REQUIRED = "You need a required Discord role to join this server.";

    private final Set<String> requiredRoles;
    private final Set<String> deniedRoles;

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

    public AdmissionPolicy() {
        this(Set.of(), Set.of());
    }

    public AdmissionPolicy(Collection<String> requiredRoles, Collection<String> deniedRoles) {
        this.requiredRoles = Set.copyOf(requiredRoles);
        this.deniedRoles = Set.copyOf(deniedRoles);
    }

    /** A required-role list implies verification: an unlinked player has no roles to check. */
    public Decision decide(boolean vanillaAllowed, UUID uuid, String name, IdentitySnapshot snapshot,
                           boolean required, ChallengePool pool) {
        Objects.requireNonNull(uuid, "uuid");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(pool, "pool");
        if (!vanillaAllowed) {
            return Decision.vanillaDenied();
        }
        boolean mustLink = required || !requiredRoles.isEmpty();
        if (!snapshot.initialized()) {
            return mustLink ? Decision.deny(UNAVAILABLE) : Decision.allow();
        }
        IdentitySnapshot.Link link = snapshot.links().get(uuid);
        if (link != null) {
            if (snapshot.banned(link)) {
                return Decision.deny(BANNED);
            }
            if (!Collections.disjoint(link.roles(), deniedRoles)) {
                return Decision.deny(ROLE_DENIED);
            }
            if (!requiredRoles.isEmpty() && Collections.disjoint(link.roles(), requiredRoles)) {
                return Decision.deny(ROLE_REQUIRED);
            }
            pool.cancel(uuid);
            return Decision.allow();
        }
        if (!mustLink) {
            return Decision.allow();
        }
        String code = pool.bind(uuid, name);
        return code == null ? Decision.deny(UNAVAILABLE) : Decision.challenge(code, VERIFY);
    }
}
