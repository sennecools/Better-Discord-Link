package com.betterdiscordlink.integration;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** Hides players listed in hiddenPlayers or vanished by a supported vanish mod from Discord events and status. */
public final class VanishAdapter {
    static final Map<String, String> APIS = Map.of(
            "me.drex.vanish.api.VanishAPI", "Vanish",
            "redstonedubstep.mods.vanishmod.VanishUtil", "VanishMod");

    private record Check(String label, Class<?> parameter, MethodHandle handle, AtomicBoolean failureLogged) {
    }

    private final Set<UUID> hidden;
    private final List<Check> checks;

    private VanishAdapter(Set<UUID> hidden, List<Check> checks) {
        this.hidden = Set.copyOf(hidden);
        this.checks = List.copyOf(checks);
    }

    public static VanishAdapter load(Collection<String> hiddenPlayers) {
        return load(Reflect.Classes.of(VanishAdapter.class.getClassLoader()), hiddenPlayers);
    }

    static VanishAdapter load(Reflect.Classes classes, Collection<String> hiddenPlayers) {
        Set<UUID> hidden = new HashSet<>();
        for (String id : hiddenPlayers) {
            hidden.add(UUID.fromString(id));
        }
        List<Check> checks = new ArrayList<>();
        APIS.forEach((api, label) -> {
            Check check = Reflect.load(label, classes, found -> check(label, found.find(api)));
            if (check != null) {
                checks.add(check);
            }
        });
        return new VanishAdapter(hidden, checks);
    }

    /** Any public static boolean isVanished(single player-like argument). */
    private static Check check(String label, Class<?> owner) throws ReflectiveOperationException {
        for (Method method : owner.getMethods()) {
            if (method.getName().equals("isVanished") && Modifier.isStatic(method.getModifiers())
                    && method.getParameterCount() == 1 && method.getReturnType() == boolean.class) {
                return new Check(label, method.getParameterTypes()[0], MethodHandles.publicLookup().unreflect(method),
                        new AtomicBoolean());
            }
        }
        throw new NoSuchMethodException(owner.getName() + ".isVanished");
    }

    public boolean hidden(UUID uuid, Object player) {
        if (hidden.contains(uuid)) {
            return true;
        }
        for (Check check : checks) {
            if (player == null || !check.parameter().isInstance(player)) {
                continue;
            }
            try {
                if ((boolean) check.handle().invoke(player)) {
                    return true;
                }
            } catch (Throwable t) {
                Reflect.warnOnce(check.failureLogged(), check.label() + " vanish check failed; treating player as visible", t);
            }
        }
        return false;
    }
}
