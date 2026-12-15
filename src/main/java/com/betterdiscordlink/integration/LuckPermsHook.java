package com.betterdiscordlink.integration;

import java.lang.invoke.MethodHandle;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** LuckPerms API; user edits go through {@code modifyUser}, which loads offline users and saves asynchronously. */
final class LuckPermsHook {
    static final String PROVIDER = "net.luckperms.api.LuckPermsProvider";
    static final String INHERITANCE_NODE = "net.luckperms.api.node.types.InheritanceNode";

    private final MethodHandle api;
    private final MethodHandle userManager;
    private final MethodHandle groupManager;
    private final MethodHandle loadGroup;
    private final MethodHandle modifyUser;
    private final MethodHandle getUser;
    private final MethodHandle primaryGroup;
    private final MethodHandle data;
    private final MethodHandle builder;
    private final MethodHandle build;
    private final MethodHandle add;
    private final MethodHandle remove;
    private final MethodHandle successful;
    private final AtomicBoolean failureLogged = new AtomicBoolean();

    private LuckPermsHook(MethodHandle api, MethodHandle userManager, MethodHandle groupManager,
                          MethodHandle loadGroup, MethodHandle modifyUser, MethodHandle getUser,
                          MethodHandle primaryGroup, MethodHandle data, MethodHandle builder, MethodHandle build,
                          MethodHandle add, MethodHandle remove, MethodHandle successful) {
        this.api = api;
        this.userManager = userManager;
        this.groupManager = groupManager;
        this.loadGroup = loadGroup;
        this.modifyUser = modifyUser;
        this.getUser = getUser;
        this.primaryGroup = primaryGroup;
        this.data = data;
        this.builder = builder;
        this.build = build;
        this.add = add;
        this.remove = remove;
        this.successful = successful;
    }

    static LuckPermsHook load(Reflect.Classes classes) {
        return Reflect.load("LuckPerms", classes, found -> {
            MethodHandle api = Reflect.method(found.find(PROVIDER), "get");
            Class<?> luckPerms = api.type().returnType();
            MethodHandle userManager = Reflect.method(luckPerms, "getUserManager");
            MethodHandle groupManager = Reflect.method(luckPerms, "getGroupManager");
            Class<?> users = userManager.type().returnType();
            MethodHandle getUser = Reflect.method(users, "getUser", UUID.class);
            Class<?> user = getUser.type().returnType();
            MethodHandle data = Reflect.method(user, "data");
            Class<?> nodeMap = data.type().returnType();
            MethodHandle builder = Reflect.method(found.find(INHERITANCE_NODE), "builder", String.class);
            MethodHandle add = Reflect.method(nodeMap, "add", 1);
            return new LuckPermsHook(api, userManager, groupManager,
                    Reflect.method(groupManager.type().returnType(), "loadGroup", String.class),
                    Reflect.method(users, "modifyUser", UUID.class, Consumer.class),
                    getUser,
                    Reflect.method(user, "getPrimaryGroup"),
                    data,
                    builder,
                    Reflect.method(builder.type().returnType(), "build"),
                    add,
                    Reflect.method(nodeMap, "remove", 1),
                    Reflect.method(add.type().returnType(), "wasSuccessful"));
        });
    }

    /** True when the direct group node changed; false when it already matched (a manual grant when adding). */
    CompletableFuture<Boolean> change(UUID uuid, String group, boolean grant) {
        try {
            Object luckPerms = api.invoke();
            Object users = userManager.invoke(luckPerms);
            if (!grant) {
                return modify(users, uuid, group, false);
            }
            CompletableFuture<?> known = (CompletableFuture<?>) loadGroup.invoke(groupManager.invoke(luckPerms), group);
            return known.thenCompose(result -> {
                if (!(result instanceof Optional<?> optional) || optional.isEmpty()) {
                    throw new IllegalArgumentException("Unknown LuckPerms group " + group);
                }
                return modify(users, uuid, group, true);
            });
        } catch (Throwable t) {
            return CompletableFuture.failedFuture(Reflect.unchecked(t));
        }
    }

    private CompletableFuture<Boolean> modify(Object users, UUID uuid, String group, boolean grant) {
        AtomicBoolean changed = new AtomicBoolean();
        Consumer<Object> edit = user -> changed.set(edit(user, group, grant));
        try {
            return ((CompletableFuture<?>) modifyUser.invoke(users, uuid, edit)).thenApply(done -> changed.get());
        } catch (Throwable t) {
            throw Reflect.unchecked(t);
        }
    }

    /** Primary group of a loaded (online) user without touching storage, or null. */
    String primaryGroup(UUID uuid) {
        try {
            Object user = getUser.invoke(userManager.invoke(api.invoke()), uuid);
            return user == null ? null : (String) primaryGroup.invoke(user);
        } catch (IllegalStateException notLoaded) {
            return null;
        } catch (Throwable t) {
            Reflect.warnOnce(failureLogged, "LuckPerms API call failed; chat rank stays empty", t);
            return null;
        }
    }

    private boolean edit(Object user, String group, boolean grant) {
        try {
            Object node = build.invoke(builder.invoke(group));
            Object nodes = data.invoke(user);
            Object result = grant ? add.invoke(nodes, node) : remove.invoke(nodes, node);
            return (boolean) successful.invoke(result);
        } catch (Throwable t) {
            throw Reflect.unchecked(t);
        }
    }
}
