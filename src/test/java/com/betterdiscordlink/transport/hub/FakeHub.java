package com.betterdiscordlink.transport.hub;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Minimal RFC 6455 server for exercising HubTransport against real sockets. */
final class FakeHub implements AutoCloseable {
    private final ServerSocket server;
    private final BlockingQueue<Peer> peers = new LinkedBlockingQueue<>();
    private final AtomicInteger attempts = new AtomicInteger();
    private final Thread acceptor;
    volatile int rejectStatus;
    volatile String lastAuthorization;

    FakeHub() throws IOException {
        server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        acceptor = new Thread(this::acceptLoop, "FakeHub acceptor");
        acceptor.setDaemon(true);
        acceptor.start();
    }

    URI uri() {
        return URI.create("ws://127.0.0.1:" + server.getLocalPort() + HubTransport.ENDPOINT_PATH);
    }

    int attempts() {
        return attempts.get();
    }

    Peer accept() throws InterruptedException {
        Peer peer = peers.poll(10, TimeUnit.SECONDS);
        if (peer == null) {
            throw new AssertionError("no client connected");
        }
        return peer;
    }

    Peer acceptNone(long millis) throws InterruptedException {
        return peers.poll(millis, TimeUnit.MILLISECONDS);
    }

    @Override
    public void close() throws IOException {
        server.close();
    }

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                Socket socket = server.accept();
                attempts.incrementAndGet();
                Peer peer = handshake(socket);
                if (peer != null) {
                    peers.add(peer);
                }
            } catch (IOException e) {
                return;
            }
        }
    }

    private Peer handshake(Socket socket) throws IOException {
        InputStream in = socket.getInputStream();
        Map<String, String> headers = new HashMap<>();
        String requestLine = readLine(in);
        for (String line = readLine(in); !line.isEmpty(); line = readLine(in)) {
            int colon = line.indexOf(':');
            headers.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT), line.substring(colon + 1).trim());
        }
        lastAuthorization = headers.get("authorization");
        OutputStream out = socket.getOutputStream();
        if (rejectStatus != 0 || !requestLine.startsWith("GET " + HubTransport.ENDPOINT_PATH)) {
            int status = rejectStatus != 0 ? rejectStatus : 404;
            out.write(("HTTP/1.1 " + status + " Rejected\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            out.flush();
            socket.close();
            return null;
        }
        String accept;
        try {
            accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest(
                    (headers.get("sec-websocket-key") + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11")
                            .getBytes(StandardCharsets.US_ASCII)));
        } catch (Exception e) {
            throw new IOException(e);
        }
        out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        out.flush();
        return new Peer(socket, headers);
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                line.write(b);
            }
        }
        if (b == -1 && line.size() == 0) {
            throw new IOException("eof during handshake");
        }
        return line.toString(StandardCharsets.US_ASCII);
    }

    static final class Peer {
        final Map<String, String> headers;
        private final Socket socket;
        private final BlockingQueue<JsonObject> frames = new LinkedBlockingQueue<>();
        private final AtomicInteger seq = new AtomicInteger();
        private final java.util.concurrent.CountDownLatch gone = new java.util.concurrent.CountDownLatch(1);
        volatile int closeCode = -1;

        Peer(Socket socket, Map<String, String> headers) {
            this.socket = socket;
            this.headers = headers;
            Thread reader = new Thread(this::readLoop, "FakeHub peer");
            reader.setDaemon(true);
            reader.start();
        }

        JsonObject next() throws InterruptedException {
            JsonObject frame = frames.poll(10, TimeUnit.SECONDS);
            if (frame == null) {
                throw new AssertionError("no frame from client");
            }
            return frame;
        }

        JsonObject next(String type) throws InterruptedException {
            while (true) {
                JsonObject frame = next();
                if (frame.get("type").getAsString().equals(type)) {
                    return frame;
                }
            }
        }

        JsonObject poll(long millis) throws InterruptedException {
            return frames.poll(millis, TimeUnit.MILLISECONDS);
        }

        String welcome(String session) throws IOException {
            JsonObject data = new JsonObject();
            data.addProperty("protocolVersion", 1);
            data.addProperty("serverId", "atm10");
            data.addProperty("displayName", "ATM10");
            data.addProperty("session", session);
            data.addProperty("currentRevision", 42);
            data.addProperty("globalChatEnabled", true);
            data.addProperty("verificationRequired", true);
            data.addProperty("discordInvite", "https://discord.gg/example");
            data.addProperty("challengePoolSize", 8);
            return send("welcome", session, data);
        }

        String send(String type, String session, JsonObject data) throws IOException {
            JsonObject envelope = envelope(type, java.util.UUID.randomUUID().toString(), session, seq.incrementAndGet(), data);
            sendRaw(envelope.toString());
            return envelope.get("id").getAsString();
        }

        static JsonObject envelope(String type, String id, String session, long seq, JsonObject data) {
            JsonObject envelope = new JsonObject();
            envelope.addProperty("v", 1);
            envelope.addProperty("type", type);
            envelope.addProperty("id", id);
            envelope.addProperty("origin", "hub");
            envelope.addProperty("session", session);
            envelope.addProperty("seq", seq);
            envelope.addProperty("ts", System.currentTimeMillis());
            envelope.add("data", data);
            return envelope;
        }

        int nextSeq() {
            return seq.incrementAndGet();
        }

        void sendRaw(String text) throws IOException {
            writeFrame(0x1, text.getBytes(StandardCharsets.UTF_8));
        }

        void close(int code) throws IOException {
            byte[] payload = {(byte) (code >> 8), (byte) code};
            writeFrame(0x8, payload);
        }

        void drop() throws IOException {
            socket.close();
        }

        boolean awaitClosed(long millis) throws InterruptedException {
            return gone.await(millis, TimeUnit.MILLISECONDS);
        }

        private synchronized void writeFrame(int opcode, byte[] payload) throws IOException {
            OutputStream out = socket.getOutputStream();
            out.write(0x80 | opcode);
            if (payload.length < 126) {
                out.write(payload.length);
            } else if (payload.length < 65536) {
                out.write(126);
                out.write(payload.length >> 8);
                out.write(payload.length);
            } else {
                out.write(127);
                for (int shift = 56; shift >= 0; shift -= 8) {
                    out.write((int) ((long) payload.length >> shift));
                }
            }
            out.write(payload);
            out.flush();
        }

        private void readLoop() {
            try (InputStream in = socket.getInputStream()) {
                ByteArrayOutputStream message = new ByteArrayOutputStream();
                while (true) {
                    int b0 = in.read();
                    int b1 = in.read();
                    if (b0 < 0 || b1 < 0) {
                        break;
                    }
                    int opcode = b0 & 0x0F;
                    long length = b1 & 0x7F;
                    if (length == 126) {
                        length = (in.read() << 8) | in.read();
                    } else if (length == 127) {
                        length = 0;
                        for (int i = 0; i < 8; i++) {
                            length = (length << 8) | in.read();
                        }
                    }
                    byte[] mask = (b1 & 0x80) != 0 ? in.readNBytes(4) : null;
                    byte[] payload = in.readNBytes((int) length);
                    if (mask != null) {
                        for (int i = 0; i < payload.length; i++) {
                            payload[i] ^= mask[i % 4];
                        }
                    }
                    switch (opcode) {
                        case 0x0, 0x1 -> {
                            message.write(payload);
                            if ((b0 & 0x80) != 0) {
                                frames.add(JsonParser.parseString(message.toString(StandardCharsets.UTF_8)).getAsJsonObject());
                                message.reset();
                            }
                        }
                        case 0x8 -> {
                            closeCode = payload.length >= 2 ? ((payload[0] & 0xFF) << 8) | (payload[1] & 0xFF) : 1005;
                            writeFrame(0x8, payload);
                            socket.close();
                            return;
                        }
                        case 0x9 -> writeFrame(0xA, payload);
                        default -> {
                        }
                    }
                }
            } catch (SocketException e) {
                // peer gone
            } catch (IOException e) {
                throw new RuntimeException(e);
            } finally {
                gone.countDown();
            }
        }
    }
}
