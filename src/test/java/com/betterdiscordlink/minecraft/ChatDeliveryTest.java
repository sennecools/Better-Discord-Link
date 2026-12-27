package com.betterdiscordlink.minecraft;

import com.betterdiscordlink.bridge.Bridge;
import com.betterdiscordlink.config.Config;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import net.minecraft.SharedConstants;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.util.thread.ReentrantBlockableEventLoop;
import net.minecraft.world.entity.player.ChatVisiblity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import sun.misc.Unsafe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The test thread plays the server thread: while a test does not call {@link Loop#drain}, that thread is busy. */
@Timeout(60)
class ChatDeliveryTest {
    private static final String FIRST = "1001";
    private static final String SECOND = "1002";
    private static final int WAIT_SECONDS = 10;

    @TempDir
    Path directory;

    private final OnlinePlayers online = new OnlinePlayers();
    private final Loop server = new Loop();
    private final List<String> console = new ArrayList<>();
    private Bridge bridge;
    private ChatDelivery chat;

    /** Stands in for Better UI and sends everything over the player's real connection. */
    public static final class Api {
        static volatile UUID broken;
        static volatile CountDownLatch entered;
        static volatile CountDownLatch gate;
        static volatile Thread thread;

        public static boolean sendChat(ServerPlayer player, String id, Component line, int bodyIndex) throws InterruptedException {
            if (player.getUUID().equals(broken)) {
                throw new IllegalStateException("broken player");
            }
            thread = Thread.currentThread();
            if (gate != null) {
                entered.countDown();
                gate.await();
            }
            return false;
        }

        public static void sendEdit(ServerPlayer player, String id, Component content) {
            player.sendSystemMessage(Component.literal("edit " + id + " " + content.getString()));
        }

        public static void sendReactions(ServerPlayer player, String id, List<String> emoji, List<Integer> counts) {
            player.sendSystemMessage(Component.literal("reactions " + id + " " + emoji + counts));
        }

        public static void sendLocalChat(ServerPlayer player, String localMessageId, String senderName, String text) {
        }

        public static void sendLink(ServerPlayer player, String localMessageId, String discordMessageId) {
            player.sendSystemMessage(Component.literal("link " + localMessageId + " " + discordMessageId));
        }
    }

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

        void drain() {
            runAllTasks();
        }
    }

    private static final class Client {
        final ServerPlayer player;
        final EmbeddedChannel channel;
        final BlockingQueue<String> received = new LinkedBlockingQueue<>();

        Client() throws ReflectiveOperationException {
            player = allocate(ServerPlayer.class);
            player.setUUID(UUID.randomUUID());
            set(ServerPlayer.class, player, "chatVisibility", ChatVisiblity.FULL);
            Connection connection = new Connection(PacketFlow.SERVERBOUND);
            channel = new EmbeddedChannel(new ChannelOutboundHandlerAdapter() {
                @Override
                public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) {
                    received.add(message instanceof ClientboundSystemChatPacket chat
                            ? chat.content().getString() : message.getClass().getSimpleName());
                    promise.setSuccess();
                }
            }, connection);
            connect(player, connection);
        }

        /** The same connection with the new player object that a respawn creates. */
        ServerPlayer respawned() throws ReflectiveOperationException {
            ServerPlayer next = allocate(ServerPlayer.class);
            next.setUUID(player.getUUID());
            set(ServerPlayer.class, next, "chatVisibility", ChatVisiblity.FULL);
            next.connection = player.connection;
            return next;
        }

        String next() throws InterruptedException {
            return received.poll(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    // The constructors would need a running server.
    @SuppressWarnings("unchecked")
    private static <T> T allocate(Class<T> type) throws ReflectiveOperationException {
        var unsafe = Unsafe.class.getDeclaredField("theUnsafe");
        unsafe.setAccessible(true);
        return (T) ((Unsafe) unsafe.get(null)).allocateInstance(type);
    }

    private static void set(Class<?> owner, Object target, String name, Object value) throws ReflectiveOperationException {
        var field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static void connect(ServerPlayer player, Connection connection) throws ReflectiveOperationException {
        ServerGamePacketListenerImpl listener = allocate(ServerGamePacketListenerImpl.class);
        set(ServerCommonPacketListenerImpl.class, listener, "connection", connection);
        listener.player = player;
        player.connection = listener;
    }

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach
    void start() throws IOException {
        Api.broken = null;
        Api.gate = null;
        Config config = new Config();
        config.mode = Config.MODE_HUB;
        config.serverId = "test";
        bridge = new Bridge(directory, config, "1.21.1", "test", (type, data) -> { });
        chat = new ChatDelivery(bridge, BetterUiChat.load(Api.class.getName()), online, new ChatDelivery.ServerThread() {
            @Override
            public void log(Component line) {
                server.execute(() -> console.add(line.getString()));
            }

            @Override
            public void link(String localMessageId, String messageId, Runnable done) {
                server.execute(() -> Session.afterBroadcast(server, 0, () -> {
                    online.list().forEach(player -> Api.sendLink(player, localMessageId, messageId));
                    done.run();
                }));
            }
        });
    }

    @AfterEach
    void stop() {
        if (Api.gate != null) {
            Api.gate.countDown();
        }
        chat.close();
        bridge.close();
    }

    private static JsonObject message(String id, String text) {
        JsonObject data = new JsonObject();
        data.addProperty("discordMessageId", id);
        data.addProperty("author", "Ann");
        data.addProperty("text", text);
        return data;
    }

    private static JsonObject edit(String id, String text) {
        JsonObject data = new JsonObject();
        data.addProperty("discordMessageId", id);
        data.addProperty("newContent", text);
        return data;
    }

    private static JsonObject reactions(String id, int count) {
        JsonObject reaction = new JsonObject();
        reaction.addProperty("emoji", "👍");
        reaction.addProperty("count", count);
        JsonArray list = new JsonArray();
        list.add(reaction);
        JsonObject data = new JsonObject();
        data.addProperty("discordMessageId", id);
        data.add("reactions", list);
        return data;
    }

    private static JsonObject linked(String localMessageId, String id) {
        JsonObject data = new JsonObject();
        data.addProperty("localMessageId", localMessageId);
        data.addProperty("discordMessageId", id);
        return data;
    }

    private static JsonObject remote(String text) {
        JsonObject data = new JsonObject();
        data.addProperty("sourceLabel", "Other");
        data.addProperty("name", "Bob");
        data.addProperty("text", text);
        return data;
    }

    private Client join() throws ReflectiveOperationException {
        Client client = new Client();
        List<ServerPlayer> players = new ArrayList<>(online.list());
        players.add(client.player);
        online.update(players);
        return client;
    }

    private void leave(Client client) {
        online.update(online.list().stream().filter(player -> player != client.player).toList());
    }

    /** Waits until the chat thread has handled everything that was handed in so far. */
    private void settle() throws ReflectiveOperationException, InterruptedException {
        Client probe = join();
        chat.receive("chat.remote", remote("settled"));
        String line;
        do {
            line = probe.next();
            assertNotNull(line, "the chat thread stopped");
        } while (!line.endsWith("settled"));
        leave(probe);
    }

    @Test
    void chatArrivesInOrderWhileTheServerThreadIsBusy() throws Exception {
        Client client = join();
        chat.receive("chat.discord", message(FIRST, "hello"));
        chat.receive("chat.edit", edit(FIRST, "hello there"));
        chat.receive("chat.reactions", reactions(FIRST, 2));
        chat.receive("chat.remote", remote("hi"));
        assertEquals("[Discord] Ann: hello", client.next());
        assertEquals("edit 1001 hello there", client.next());
        assertEquals("reactions 1001 [👍][2]", client.next());
        assertEquals("[Other] Bob: hi", client.next());
        assertEquals(List.of(), console, "the console line belongs to the server thread");
        settle();
        server.drain();
        assertEquals(List.of("[Discord] Ann: hello", "[Other] Bob: hi"), console.subList(0, 2));
    }

    @Test
    void updatesOfALineFromTheGameWaitForItsLinkButOtherChatDoesNot() throws Exception {
        Client client = join();
        chat.receive("chat.linked", linked("local", FIRST));
        chat.receive("chat.edit", edit(FIRST, "picture"));
        chat.receive("chat.reactions", reactions(FIRST, 1));
        chat.receive("chat.discord", message(SECOND, "meanwhile"));
        chat.receive("chat.edit", edit(SECOND, "changed"));
        assertEquals("[Discord] Ann: meanwhile", client.next());
        assertEquals("edit 1002 changed", client.next());
        settle();
        client.received.remove("[Other] Bob: settled");
        assertNull(client.received.poll(), "nothing may overtake the link");
        server.drain();
        assertEquals("link local 1001", client.next());
        assertEquals("edit 1001 picture", client.next());
        assertEquals("reactions 1001 [👍][1]", client.next());
        chat.receive("chat.edit", edit(FIRST, "later"));
        assertEquals("edit 1001 later", client.next());
    }

    @Test
    void onlyPlayersWhoJoinedAndDidNotOptOutReceiveChat() throws Exception {
        Client joining = new Client();
        Client reader = join();
        Client optedOut = join();
        assertFalse(bridge.toggle(optedOut.player.getUUID()));
        chat.receive("chat.discord", message(FIRST, "one"));
        assertEquals("[Discord] Ann: one", reader.next());
        settle();
        assertNull(joining.received.poll());
        assertNull(optedOut.received.poll());
    }

    @Test
    void aPlayerWhoLeftReceivesNothing() throws Exception {
        Client left = join();
        Client disconnected = join();
        Client reader = join();
        leave(left);
        // The server thread is too busy to notice this one.
        disconnected.channel.close();
        chat.receive("chat.discord", message(FIRST, "one"));
        assertEquals("[Discord] Ann: one", reader.next());
        settle();
        assertNull(left.received.poll());
        assertNull(disconnected.received.poll());
    }

    @Test
    void aRespawnedPlayerReceivesEveryMessageOnce() throws Exception {
        Client client = join();
        chat.receive("chat.discord", message(FIRST, "one"));
        assertEquals("[Discord] Ann: one", client.next());
        online.update(List.of(client.respawned()));
        chat.receive("chat.discord", message(SECOND, "two"));
        assertEquals("[Discord] Ann: two", client.next());
        settle();
        client.received.remove("[Other] Bob: settled");
        assertNull(client.received.poll());
    }

    @Test
    void joiningAndLeavingWhileChatFlowsNeverReachesAnAbsentPlayer() throws Exception {
        Client reader = join();
        Random random = new Random(7);
        List<Client> gone = new ArrayList<>();
        int rounds = 300;
        for (int round = 0; round < rounds; round++) {
            chat.receive("chat.remote", remote("before " + round));
            Client client = join();
            chat.receive("chat.remote", remote("during " + round));
            if (random.nextInt(4) == 0) {
                settle();
                assertTrue(client.received.contains("[Other] Bob: during " + round));
            }
            leave(client);
            gone.add(client);
            chat.receive("chat.remote", remote("after " + round));
        }
        settle();
        List<String> order = reader.received.stream().filter(line -> !line.endsWith("settled")).toList();
        List<String> expected = new ArrayList<>();
        for (int round = 0; round < rounds; round++) {
            for (String when : List.of("before ", "during ", "after ")) {
                expected.add("[Other] Bob: " + when + round);
            }
        }
        assertEquals(expected, order);
        for (int round = 0; round < rounds; round++) {
            assertFalse(gone.get(round).received.contains("[Other] Bob: after " + round));
        }
    }

    @Test
    void aFailingPlayerDoesNotKeepChatFromTheOthers() throws Exception {
        Client broken = join();
        Client reader = join();
        Api.broken = broken.player.getUUID();
        chat.receive("chat.discord", message(FIRST, "one"));
        assertEquals("[Discord] Ann: one", reader.next());
        assertEquals("[Discord] Ann: one", broken.next(), "Better UI failed, so the line is sent as normal chat");
        broken.player.connection = null;
        chat.receive("chat.remote", remote("two"));
        assertEquals("[Other] Bob: two", reader.next());
    }

    @Test
    void nothingIsSentAfterClosingAndTheThreadEnds() throws Exception {
        Client client = join();
        chat.receive("chat.discord", message(FIRST, "one"));
        assertNotNull(client.next());
        Thread thread = Api.thread;
        assertEquals(ChatDelivery.THREAD_NAME, thread.getName());
        chat.close();
        thread.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
        assertFalse(thread.isAlive());
        chat.receive("chat.discord", message(SECOND, "two"));
        assertNull(client.received.poll(200, TimeUnit.MILLISECONDS));
    }

    @Test
    void closingDropsTheRestOfADeliveryThatIsUnderWay() throws Exception {
        Client first = join();
        Client second = join();
        Api.entered = new CountDownLatch(1);
        Api.gate = new CountDownLatch(1);
        chat.receive("chat.discord", message(FIRST, "one"));
        chat.receive("chat.remote", remote("queued"));
        assertTrue(Api.entered.await(WAIT_SECONDS, TimeUnit.SECONDS));
        Thread closer = new Thread(chat::close);
        closer.start();
        while (closer.isAlive() && closer.getState() != Thread.State.TIMED_WAITING) {
            Thread.onSpinWait();
        }
        Api.gate.countDown();
        closer.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
        assertFalse(closer.isAlive());
        assertEquals("[Discord] Ann: one", first.received.poll());
        assertNull(first.received.poll());
        assertNull(second.received.poll());
    }

    //? if neoforge && >=1.21.1 {
    @Test
    void theChannelSetsExistBeforeTheChatThreadLooksAChannelUp() throws Exception {
        Client client = join();
        assertTrue(client.channel.hasAttr(net.neoforged.neoforge.network.registration.ChannelAttributes.ADHOC_CHANNELS));
        assertTrue(client.channel.hasAttr(net.neoforged.neoforge.network.registration.ChannelAttributes.COMMON_CHANNELS));
    }
    //?}
}
