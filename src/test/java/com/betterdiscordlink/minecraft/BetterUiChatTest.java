package com.betterdiscordlink.minecraft;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BetterUiChatTest {
    private static final String ID = "1234567890123456789";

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

    @Test
    void absentOrIncompatibleBridgeFallsBackAndDropsUpdates() {
        for (String api : List.of("com.betterdiscordlink.minecraft.NoSuchBridge", Object.class.getName(),
                WrongReturnType.class.getName())) {
            BetterUiChat chat = BetterUiChat.load(api);
            assertFalse(chat.sendChat(null, ID, Component.literal("hi"), 0), api);
            assertDoesNotThrow(() -> chat.sendEdit(null, ID, Component.literal("hi")), api);
            assertDoesNotThrow(() -> chat.sendReactions(null, ID, List.of("👍"), List.of(1)), api);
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
}
