package com.betterdiscordlink.integration;

import com.mojang.authlib.GameProfile;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.minecraft.server.level.ServerPlayer;

/** API-shaped stand-ins for the optional mods, resolved by their real class names through {@link Reflect.Classes}. */
public final class Stubs {
    private Stubs() {
    }

    static Reflect.Classes classes(Map<String, Class<?>> known) {
        return name -> {
            Class<?> found = known.get(name);
            if (found == null) {
                throw new ClassNotFoundException(name);
            }
            return found;
        };
    }

    static final Reflect.Classes NONE = classes(Map.of());

    public static final class VanishApi {
        static final Set<Object> VANISHED = new HashSet<>();

        public static boolean isVanished(Object player) {
            if ("boom".equals(player)) {
                throw new IllegalStateException("vanish mod broke");
            }
            return VANISHED.contains(player);
        }
    }

    public static final class LevelingApi {
        static final Map<UUID, Object> VIEWS = new HashMap<>();
        static RuntimeException failure;

        public static Optional<?> getProgressionView(UUID player) {
            if (failure != null) {
                throw failure;
            }
            return Optional.ofNullable(VIEWS.get(player));
        }

        static Reflect.Classes classes() {
            return Stubs.classes(Map.of(LevelingHook.API, LevelingApi.class, LevelingHook.VIEW, View.class));
        }
    }

    public record View(int level, String starIcon) {
    }

    public static final class RanksApi {
        static RankManager manager;

        public static RankManager manager() {
            return manager;
        }

        static Reflect.Classes classes() {
            return Stubs.classes(Map.of(FtbRanksHook.API, RanksApi.class, FtbRanksHook.RANK, Rank.class));
        }
    }

    public interface RankManager {
        Optional<Rank> getRank(String id);

        List<Rank> getRanks(ServerPlayer player);
    }

    public interface Rank {
        String getName();

        boolean add(GameProfile profile);

        boolean remove(GameProfile profile);
    }

    public static final class FakeRank implements Rank {
        final String name;
        final Set<GameProfile> members = new HashSet<>();
        final List<Thread> threads = new ArrayList<>();

        FakeRank(String name) {
            this.name = name;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public boolean add(GameProfile profile) {
            threads.add(Thread.currentThread());
            return members.add(profile);
        }

        @Override
        public boolean remove(GameProfile profile) {
            threads.add(Thread.currentThread());
            return members.remove(profile);
        }
    }

    public static final class FakeRankManager implements RankManager {
        final Map<String, Rank> ranks = new HashMap<>();
        final List<Rank> playerRanks = new ArrayList<>();

        @Override
        public Optional<Rank> getRank(String id) {
            return Optional.ofNullable(ranks.get(id));
        }

        @Override
        public List<Rank> getRanks(ServerPlayer player) {
            return playerRanks;
        }
    }

    public static final class LuckPermsProvider {
        static LuckPerms instance;

        public static LuckPerms get() {
            if (instance == null) {
                throw new IllegalStateException("LuckPerms API is not loaded");
            }
            return instance;
        }

        static Reflect.Classes classes() {
            return Stubs.classes(Map.of(LuckPermsHook.PROVIDER, LuckPermsProvider.class,
                    LuckPermsHook.INHERITANCE_NODE, InheritanceNode.class));
        }
    }

    public interface LuckPerms {
        UserManager getUserManager();

        GroupManager getGroupManager();
    }

    public interface UserManager {
        User getUser(UUID uuid);

        User getUser(String name);

        CompletableFuture<Void> modifyUser(UUID uuid, Consumer<? super User> action);
    }

    public interface GroupManager {
        CompletableFuture<Optional<Object>> loadGroup(String name);
    }

    public interface User {
        String getPrimaryGroup();

        NodeMap data();
    }

    public interface Node {
    }

    public interface NodeMap {
        Result add(Node node);

        Result add(Node node, Object mergeStrategy);

        Result remove(Node node);
    }

    public enum Result {
        SUCCESS, ALREADY_HAS, LACKS;

        public boolean wasSuccessful() {
            return this == SUCCESS;
        }
    }

    public record GroupNode(String group) implements Node {
    }

    public static final class InheritanceNode {
        public static Builder builder(String group) {
            return new Builder(group);
        }
    }

    public static final class Builder {
        private final String group;

        Builder(String group) {
            this.group = group;
        }

        public GroupNode build() {
            return new GroupNode(group);
        }
    }

    public static final class FakeLuckPerms implements LuckPerms, UserManager, GroupManager {
        final Set<String> groups = new HashSet<>();
        final Map<UUID, FakeUser> users = new HashMap<>();
        final List<UUID> modified = new ArrayList<>();

        @Override
        public UserManager getUserManager() {
            return this;
        }

        @Override
        public GroupManager getGroupManager() {
            return this;
        }

        @Override
        public User getUser(UUID uuid) {
            return users.get(uuid);
        }

        @Override
        public User getUser(String name) {
            return null;
        }

        @Override
        public CompletableFuture<Void> modifyUser(UUID uuid, Consumer<? super User> action) {
            modified.add(uuid);
            return CompletableFuture.runAsync(() -> action.accept(users.computeIfAbsent(uuid, id -> new FakeUser())));
        }

        @Override
        public CompletableFuture<Optional<Object>> loadGroup(String name) {
            return CompletableFuture.completedFuture(groups.contains(name) ? Optional.of(name) : Optional.empty());
        }
    }

    public static final class FakeUser implements User, NodeMap {
        final Set<Node> nodes = new HashSet<>();
        String primary = "default";

        @Override
        public String getPrimaryGroup() {
            return primary;
        }

        @Override
        public NodeMap data() {
            return this;
        }

        @Override
        public Result add(Node node) {
            return nodes.add(node) ? Result.SUCCESS : Result.ALREADY_HAS;
        }

        @Override
        public Result add(Node node, Object mergeStrategy) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Result remove(Node node) {
            return nodes.remove(node) ? Result.SUCCESS : Result.LACKS;
        }
    }
}
