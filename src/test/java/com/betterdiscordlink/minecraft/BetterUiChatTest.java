package com.betterdiscordlink.minecraft;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BetterUiChatTest {
    private static final String ID = "1234567890123456789";
    private static final String LOCAL_ID = "0f3c1a52-7a55-4f0e-9d55-0c8f4f0f8f10";

    public static final class Api {
        static final List<String> CALLS = new ArrayList<>();
        static boolean delivered;
        static Throwable failure;

        public static boolean sendChat(ServerPlayer player, String id, Component line, int bodyIndex) {
            record("chat " + id + " " + line.getString() + " " + bodyIndex);
            return delivered;
        }

        public static void sendEdit(ServerPlayer player, String id, Component content) {
            record("edit " + id + " " + content.getString());
        }

        public static void sendReactions(ServerPlayer player, String id, List<String> emoji, List<Integer> counts) {
            record("reactions " + id + " " + emoji + " " + counts);
        }

        public static void sendLocalChat(ServerPlayer player, String localMessageId, String senderName, String text) {
            record("local " + player.getUUID() + " " + localMessageId + " " + senderName + " " + text);
        }

        public static void sendLink(ServerPlayer player, String localMessageId, String discordMessageId) {
            record("link " + player.getUUID() + " " + localMessageId + " " + discordMessageId);
        }

        private static void record(String call) {
            CALLS.add(call);
            if (failure instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (failure instanceof Error error) {
                throw error;
            }
        }
    }

    public static final class ApiWithoutLinks {
        public static boolean sendChat(ServerPlayer player, String id, Component line, int bodyIndex) {
            return Api.sendChat(player, id, line, bodyIndex);
        }

        public static void sendEdit(ServerPlayer player, String id, Component content) {
            Api.sendEdit(player, id, content);
        }

        public static void sendReactions(ServerPlayer player, String id, List<String> emoji, List<Integer> counts) {
            Api.sendReactions(player, id, emoji, counts);
        }
    }

    public static final class WrongReturnType {
        public static void sendChat(ServerPlayer player, String id, Component line, int bodyIndex) {
        }

        public static void sendEdit(ServerPlayer player, String id, Component content) {
        }

        public static void sendReactions(ServerPlayer player, String id, List<String> emoji, List<Integer> counts) {
        }
    }

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach
    void reset() {
        Api.CALLS.clear();
        Api.delivered = true;
        Api.failure = null;
    }

    private static ServerPlayer player() throws ReflectiveOperationException {
        var unsafe = Unsafe.class.getDeclaredField("theUnsafe");
        unsafe.setAccessible(true);
        // The constructor would need a running server.
        var player = (ServerPlayer) ((Unsafe) unsafe.get(null)).allocateInstance(ServerPlayer.class);
        player.setUUID(UUID.randomUUID());
        return player;
    }

    @Test
    void absentOrIncompatibleBridgeFallsBackAndDropsUpdates() {
        for (String api : List.of("com.betterdiscordlink.minecraft.NoSuchBridge", Object.class.getName(),
                WrongReturnType.class.getName())) {
            BetterUiChat chat = BetterUiChat.load(api);
            assertFalse(chat.sendChat(null, ID, Component.literal("hi"), 0), api);
            assertDoesNotThrow(() -> chat.sendEdit(null, ID, Component.literal("hi")), api);
            assertDoesNotThrow(() -> chat.sendReactions(null, ID, List.of("👍"), List.of(1)), api);
            assertDoesNotThrow(() -> chat.sendLocalChat(null, LOCAL_ID, "Steve", "hi"), api);
            assertDoesNotThrow(() -> chat.sendLink(null, LOCAL_ID, ID), api);
        }
    }

    @Test
    void forwardsChatEditsAndReactions() {
        BetterUiChat chat = BetterUiChat.load(Api.class.getName());
        assertTrue(chat.sendChat(null, ID, Component.literal("hi"), 3));
        chat.sendEdit(null, ID, Component.literal("hello"));
        chat.sendReactions(null, ID, List.of("👍", "🎉"), List.of(2, 1));
        assertEquals(List.of("chat " + ID + " hi 3", "edit " + ID + " hello",
                "reactions " + ID + " [👍, 🎉] [2, 1]"), Api.CALLS);
    }

    @Test
    void undeliveredChatIsLeftToTheCaller() {
        Api.delivered = false;
        BetterUiChat chat = BetterUiChat.load(Api.class.getName());
        assertFalse(chat.sendChat(null, ID, Component.literal("hi"), 0));
        assertEquals(1, Api.CALLS.size());
    }

    @Test
    void messagesWithoutAnIdNeverReachTheBridge() {
        BetterUiChat chat = BetterUiChat.load(Api.class.getName());
        assertFalse(chat.sendChat(null, null, Component.literal("hi"), 0));
        assertTrue(Api.CALLS.isEmpty());
    }

    @Test
    void bridgeFailuresFallBackWithoutEscaping() {
        BetterUiChat chat = BetterUiChat.load(Api.class.getName());
        for (Throwable failure : List.of(new IllegalStateException("boom"), new NoSuchMethodError("gone"))) {
            Api.failure = failure;
            assertFalse(chat.sendChat(null, ID, Component.literal("hi"), 0));
            assertDoesNotThrow(() -> chat.sendEdit(null, ID, Component.literal("hi")));
            assertDoesNotThrow(() -> chat.sendReactions(null, ID, List.of(), List.of()));
        }
        Api.failure = null;
        assertTrue(chat.sendChat(null, ID, Component.literal("hi"), 0));
    }

    @Test
    void fatalErrorsAreNotSwallowed() {
        BetterUiChat chat = BetterUiChat.load(Api.class.getName());
        Api.failure = new OutOfMemoryError("test");
        assertThrows(OutOfMemoryError.class, () -> chat.sendChat(null, ID, Component.literal("hi"), 0));
    }

    @Test
    void anOlderBridgeKeepsUpdatesWithoutLinks() throws ReflectiveOperationException {
        BetterUiChat chat = BetterUiChat.load(ApiWithoutLinks.class.getName());
        ServerPlayer player = player();
        chat.sendLocalChat(player, LOCAL_ID, "Steve", "hi");
        chat.sendLink(player, LOCAL_ID, ID);
        assertTrue(chat.sendChat(player, ID, Component.literal("hi"), 0));
        chat.sendEdit(player, ID, Component.literal("hello"));
        chat.sendReactions(player, ID, List.of("👍"), List.of(1));
        assertEquals(List.of("chat " + ID + " hi 0", "edit " + ID + " hello", "reactions " + ID + " [👍] [1]"), Api.CALLS);
    }

    @Test
    void onlyPlayersWhoWereNamedTheLineGetItsLinkAndOnlyOnce() throws ReflectiveOperationException {
        BetterUiChat chat = BetterUiChat.load(Api.class.getName());
        ServerPlayer reader = player();
        ServerPlayer outsider = player();
        chat.sendLink(reader, LOCAL_ID, ID);
        chat.sendLocalChat(reader, LOCAL_ID, "Steve", " exact  §ctext ");
        chat.sendLink(outsider, LOCAL_ID, ID);
        chat.sendLink(reader, "another-message", ID);
        chat.sendLink(reader, LOCAL_ID, ID);
        chat.sendLink(reader, LOCAL_ID, ID);
        assertEquals(List.of("local " + reader.getUUID() + " " + LOCAL_ID + " Steve  exact  §ctext ",
                "link " + reader.getUUID() + " " + LOCAL_ID + " " + ID), Api.CALLS);
    }

    @Test
    void linesLongerThanBetterUiAcceptsAreNeitherNamedNorLinked() throws ReflectiveOperationException {
        BetterUiChat chat = BetterUiChat.load(Api.class.getName());
        ServerPlayer player = player();
        chat.sendLocalChat(player, LOCAL_ID, "Server", "x".repeat(BetterUiChat.MAX_LOCAL_TEXT + 1));
        chat.sendLink(player, LOCAL_ID, ID);
        assertTrue(Api.CALLS.isEmpty());
        chat.sendLocalChat(player, LOCAL_ID, "Server", "x".repeat(BetterUiChat.MAX_LOCAL_TEXT));
        chat.sendLink(player, LOCAL_ID, ID);
        assertEquals(2, Api.CALLS.size());
    }

    @Test
    void messagesThatAreNeverLinkedAreForgottenOldestFirst() throws ReflectiveOperationException {
        BetterUiChat chat = BetterUiChat.load(Api.class.getName());
        ServerPlayer player = player();
        for (int i = 0; i <= BetterUiChat.MAX_LOCAL_MESSAGES; i++) {
            chat.sendLocalChat(player, "local-" + i, "Steve", "hi");
        }
        Api.CALLS.clear();
        chat.sendLink(player, "local-0", ID);
        chat.sendLink(player, "local-1", ID);
        assertEquals(List.of("link " + player.getUUID() + " local-1 " + ID), Api.CALLS);
    }

    @Test
    void aFailedNameOrLinkNeverEscapes() throws ReflectiveOperationException {
        BetterUiChat chat = BetterUiChat.load(Api.class.getName());
        ServerPlayer player = player();
        Api.failure = new IllegalStateException("boom");
        assertDoesNotThrow(() -> chat.sendLocalChat(player, LOCAL_ID, "Steve", "hi"));
        Api.failure = null;
        Api.CALLS.clear();
        chat.sendLink(player, LOCAL_ID, ID);
        assertTrue(Api.CALLS.isEmpty());
        chat.sendLocalChat(player, LOCAL_ID, "Steve", "hi");
        Api.failure = new NoSuchMethodError("gone");
        assertDoesNotThrow(() -> chat.sendLink(player, LOCAL_ID, ID));
    }
}
