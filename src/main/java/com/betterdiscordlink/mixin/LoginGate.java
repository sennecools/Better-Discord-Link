package com.betterdiscordlink.mixin;

import com.betterdiscordlink.bridge.Bridge;
import com.betterdiscordlink.config.Config;
import com.betterdiscordlink.core.AdmissionPolicy;
import com.betterdiscordlink.minecraft.BigDigits;
import com.betterdiscordlink.minecraft.RuntimeBridge;
import com.betterdiscordlink.minecraft.StyledText;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import net.minecraft.network.chat.Component;

public final class LoginGate {
    private static final PrivateDenials<Component> DENIALS = new PrivateDenials<>(System::nanoTime, Duration.ofSeconds(30));

    private LoginGate() {
    }

    public static Component admit(UUID uuid, String name) {
        return admit(uuid, name, false);
    }

    public static Component admit(UUID uuid, String name, boolean operator) {
        Bridge bridge = RuntimeBridge.bridge();
        if (bridge == null) {
            return admit(operator, RuntimeBridge.admissionBlocked(), RuntimeBridge.maintenanceConfig(), null, null);
        }
        return admit(operator, RuntimeBridge.admissionBlocked(), RuntimeBridge.maintenanceConfig(),
                () -> bridge.admit(uuid, name), bridge.invite());
    }

    static Component admit(boolean operator, boolean admissionBlocked, Config maintenance,
                           Supplier<AdmissionPolicy.Decision> downstream, String invite) {
        if (admissionBlocked) {
            return Component.literal(AdmissionPolicy.UNAVAILABLE);
        }
        if (maintenance != null && maintenance.maintenanceMode
                && !(operator && maintenance.allowOpsDuringMaintenance)) {
            String message = maintenance.maintenanceMessage;
            return Component.literal(message == null || message.isBlank()
                    ? Config.DEFAULT_MAINTENANCE_MESSAGE : message);
        }
        if (downstream == null) {
            return null;
        }
        AdmissionPolicy.Decision decision = downstream.get();
        if (decision.allowed()) {
            return null;
        }
        // Vanilla logs this component, so it must never carry the challenge code.
        Component shown = Component.literal(decision.reason());
        if (decision.code() != null) {
            DENIALS.put(shown, verification(maintenance.verificationMessage, decision.code(), invite));
        }
        return shown;
    }

    public static Component outgoing(Component reason) {
        return DENIALS.take(reason);
    }

    /** Without an invite, lines that only exist to show it are left out. */
    static Component verification(String template, String code, String invite) {
        String link = invite == null ? "" : invite.strip().replaceFirst("^https?://", "");
        boolean digits = code.matches("[0-9]+");
        String shown = template;
        if (!digits && shown.equals(Config.DEFAULT_VERIFICATION_MESSAGE)) {
            shown = Config.PREVIOUS_VERIFICATION_MESSAGE;
        }
        if (link.isEmpty()) {
            // The new default keeps step 1, so that step 2 does not stand alone.
            if (shown.equals(Config.DEFAULT_VERIFICATION_MESSAGE)) {
                shown = shown.replace(":  <#5CE1FF>{invite}", "");
            }
            shown = shown.lines()
                    .filter(line -> !line.contains("{invite}") || line.contains("{code}") || line.contains("{big_code}"))
                    .collect(Collectors.joining("\n"));
        }
        return StyledText.render(shown, Map.of("code", Component.literal(code),
                "big_code", digits ? BigDigits.render(code) : Component.literal(code),
                "invite", Component.literal(link)));
    }
}
