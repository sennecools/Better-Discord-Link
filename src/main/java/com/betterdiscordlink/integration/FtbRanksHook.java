package com.betterdiscordlink.integration;

import com.mojang.authlib.GameProfile;
import java.lang.invoke.MethodHandle;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.server.level.ServerPlayer;

/** FTB Ranks API; every call must run on the server thread because FTB Ranks state is not thread-safe. */
final class FtbRanksHook {
    static final String API = "dev.ftb.mods.ftbranks.api.FTBRanksAPI";
    static final String RANK = "dev.ftb.mods.ftbranks.api.Rank";

    private final MethodHandle manager;
    private final MethodHandle rankById;
    private final MethodHandle ranksOf;
    private final MethodHandle name;
    private final MethodHandle add;
    private final MethodHandle remove;
    private final AtomicBoolean failureLogged = new AtomicBoolean();

    private FtbRanksHook(MethodHandle manager, MethodHandle rankById, MethodHandle ranksOf, MethodHandle name,
                         MethodHandle add, MethodHandle remove) {
        this.manager = manager;
        this.rankById = rankById;
        this.ranksOf = ranksOf;
        this.name = name;
        this.add = add;
        this.remove = remove;
    }

    static FtbRanksHook load(Reflect.Classes classes) {
        return Reflect.load("FTB Ranks", classes, found -> {
            Class<?> api = found.find(API);
            Class<?> rank = found.find(RANK);
            MethodHandle manager = Reflect.method(api, "manager");
            Class<?> managerType = manager.type().returnType();
            return new FtbRanksHook(manager,
                    Reflect.method(managerType, "getRank", String.class),
                    Reflect.method(managerType, "getRanks", ServerPlayer.class),
                    Reflect.method(rank, "getName"),
                    Reflect.method(rank, "add", GameProfile.class),
                    Reflect.method(rank, "remove", GameProfile.class));
        });
    }

    /** True when FTB Ranks changed membership, false when it already matched; throws when unknown or unavailable. */
    boolean change(GameProfile profile, String rankId, boolean grant) {
        Object rank;
        try {
            Optional<?> found = (Optional<?>) rankById.invoke(manager(), rankId);
            rank = found.orElseThrow(() -> new IllegalArgumentException("Unknown FTB Ranks rank " + rankId));
            return grant ? (boolean) add.invoke(rank, profile) : (boolean) remove.invoke(rank, profile);
        } catch (Throwable t) {
            throw Reflect.unchecked(t);
        }
    }

    /** Highest-priority rank name of an online player, or null. */
    String rank(Object player) {
        try {
            List<?> ranks = (List<?>) ranksOf.invoke(manager(), player);
            if (ranks == null || ranks.isEmpty()) {
                return null;
            }
            return (String) name.invoke(ranks.getFirst());
        } catch (Throwable t) {
            Reflect.warnOnce(failureLogged, "FTB Ranks API call failed; chat rank stays empty", t);
            return null;
        }
    }

    private Object manager() throws Throwable {
        Object current = manager.invoke();
        if (current == null) {
            throw new IllegalStateException("FTB Ranks is not ready");
        }
        return current;
    }
}
