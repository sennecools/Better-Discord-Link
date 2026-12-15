package com.betterdiscordlink.mixin;

import com.betterdiscordlink.bridge.Bridge;
import com.betterdiscordlink.core.AdmissionPolicy;
import com.betterdiscordlink.minecraft.RuntimeBridge;
import java.time.Duration;
import java.util.UUID;
import net.minecraft.network.chat.Component;

public final class LoginGate {
    private static final PrivateDenials<Component> DENIALS = new PrivateDenials<>(System::nanoTime, Duration.ofSeconds(30));

    private LoginGate() {
    }

    public static Component admit(UUID uuid, String name) {
        if (RuntimeBridge.admissionBlocked()) {
            return Component.literal(AdmissionPolicy.UNAVAILABLE);
        }
        Bridge bridge = RuntimeBridge.bridge();
        if (bridge == null) {
            return null;
        }
        AdmissionPolicy.Decision decision = bridge.admit(uuid, name);
        if (decision.allowed()) {
            return null;
        }
        // Vanilla logs this component, so it must never carry the challenge code.
        Component shown = Component.literal(decision.reason());
        if (decision.code() != null) {
            DENIALS.put(shown, Component.literal(privateText(decision.reason(), decision.code(), bridge.invite())));
        }
        return shown;
    }

    public static Component outgoing(Component reason) {
        return DENIALS.take(reason);
    }

    static String privateText(String reason, String code, String invite) {
        StringBuilder text = new StringBuilder(reason)
                .append("\n\nYour verification code: ").append(code)
                .append("\nRun /verify ").append(code).append(" in our Discord server");
        if (invite != null && !invite.isBlank()) {
            text.append(":\n").append(invite.strip());
        } else {
            text.append('.');
        }
        return text.toString();
    }
}
