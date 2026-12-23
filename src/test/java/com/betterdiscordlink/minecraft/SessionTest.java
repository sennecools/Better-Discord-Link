package com.betterdiscordlink.minecraft;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.thread.ReentrantBlockableEventLoop;
import net.minecraft.world.entity.player.ChatVisiblity;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionTest {
    private final List<String> order = new ArrayList<>();
    private final Loop server = new Loop();

    /** Queues tasks like the Minecraft server does. */
    private static final class Loop extends ReentrantBlockableEventLoop<TickTask> {
        private final Thread thread = Thread.currentThread();

        Loop() {
            super("test");
        }

        @Override
        public TickTask wrapRunnable(Runnable runnable) {
            return new TickTask(0, runnable);
        }

        @Override
        protected boolean shouldRun(TickTask task) {
            return true;
        }

        @Override
        protected Thread getRunningThread() {
            return thread;
        }

        void queue(Runnable task) throws InterruptedException {
            Thread network = new Thread(() -> execute(task));
            network.start();
            network.join();
        }

        void drain() {
            runAllTasks();
        }
    }

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void everyOutboundMessageHasItsOwnLocalId() {
        var first = Session.chatPayload(null, "hi", true, "chat").get("localMessageId").getAsString();
        var second = Session.chatPayload(null, "hi", true, "chat").get("localMessageId").getAsString();
        assertEquals(first, UUID.fromString(first).toString());
        assertNotEquals(first, second);
    }

    private static ServerPlayer player(ChatVisiblity visibility, boolean filtering) throws ReflectiveOperationException {
        var unsafe = Unsafe.class.getDeclaredField("theUnsafe");
        unsafe.setAccessible(true);
        // The constructor would need a running server.
        var player = (ServerPlayer) ((Unsafe) unsafe.get(null)).allocateInstance(ServerPlayer.class);
        set(player, "chatVisibility", visibility);
        set(player, "textFilteringEnabled", filtering);
        return player;
    }

    private static void set(ServerPlayer player, String name, Object value) throws ReflectiveOperationException {
        var field = ServerPlayer.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(player, value);
    }

    @Test
    void onlyPlayerChatIsNamed() {
        assertTrue(Session.showsTypedText("chat", "hi", "hi"));
        assertFalse(Session.showsTypedText("say", "hi", "hi"));
        assertFalse(Session.showsTypedText("tellraw", "hi", "hi"));
    }

    @Test
    void chatThatAnotherModChangedIsNotNamedButRestyledChatIs() {
        assertFalse(Session.showsTypedText("chat", "my secret", Component.literal("my ***").getString()));
        assertFalse(Session.showsTypedText("chat", "hi", Component.literal("[Owner] ").append("hi").getString()));
        assertFalse(Session.showsTypedText("chat", "hi", Component.empty().getString()));
        assertTrue(Session.showsTypedText("chat", "hi there",
                Component.literal("hi ").withStyle(ChatFormatting.RED).append(Component.literal("there")).getString()));
    }

    @Test
    void typedTextIsOnlySentToPlayersWhoSeeItUnfiltered() throws ReflectiveOperationException {
        ServerPlayer sender = player(ChatVisiblity.FULL, false);
        assertTrue(Session.seesTypedText(sender, sender));
        assertTrue(Session.seesTypedText(sender, player(ChatVisiblity.FULL, false)));
        assertFalse(Session.seesTypedText(sender, player(ChatVisiblity.FULL, true)));
        assertFalse(Session.seesTypedText(sender, player(ChatVisiblity.SYSTEM, false)));
        assertFalse(Session.seesTypedText(sender, player(ChatVisiblity.HIDDEN, false)));
    }

    @Test
    void aSenderWithFilteringIsOnlyUnfilteredForThemselves() throws ReflectiveOperationException {
        ServerPlayer sender = player(ChatVisiblity.FULL, true);
        assertTrue(Session.seesTypedText(sender, sender));
        assertFalse(Session.seesTypedText(sender, player(ChatVisiblity.FULL, false)));
    }

    @Test
    void linesAreNamedInChatOrderAfterABroadcastQueuedByTheChatEvent() throws InterruptedException {
        for (String line : List.of("one", "two")) {
            server.queue(() -> {
                Session.afterBroadcast(server, 0, () -> order.add("name " + line));
                server.execute(() -> order.add("broadcast " + line));
            });
        }
        server.drain();
        assertTrue(order.indexOf("broadcast one") < order.indexOf("name one"), order::toString);
        assertTrue(order.indexOf("broadcast two") < order.indexOf("name two"), order::toString);
        assertTrue(order.indexOf("name one") < order.indexOf("name two"), order::toString);
    }

    @Test
    void lineBroadcastOutsideATaskIsStillNamedAfterwards() {
        Session.afterBroadcast(server, 0, () -> order.add("name"));
        order.add("broadcast");
        server.drain();
        assertEquals(List.of("broadcast", "name"), order);
    }

    @Test
    void aLinkThatArrivesBeforeTheBroadcastStillFollowsTheName() throws InterruptedException {
        server.queue(() -> {
            Session.afterBroadcast(server, 0, () -> order.add("name"));
            server.execute(() -> order.add("broadcast"));
        });
        server.queue(() -> Session.afterBroadcast(server, 0, () -> order.add("link")));
        server.drain();
        assertEquals(List.of("broadcast", "name", "link"), order);
    }
}
