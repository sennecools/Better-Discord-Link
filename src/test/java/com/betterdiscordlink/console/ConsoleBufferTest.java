package com.betterdiscordlink.console;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConsoleBufferTest {
    final List<JsonObject> sent = new ArrayList<>();
    final AtomicBoolean accept = new AtomicBoolean(true);
    final ConsoleBuffer buffer = new ConsoleBuffer(new Redactor(List.of("hunter22")), 100);

    boolean send(String type, JsonObject data) {
        assertEquals("console.batch", type);
        if (!accept.get()) {
            return false;
        }
        sent.add(data);
        return true;
    }

    List<String> lines(int batch) {
        List<String> out = new ArrayList<>();
        sent.get(batch).getAsJsonArray("lines").forEach(e -> out.add(e.getAsString()));
        return out;
    }

    @Test
    void redactsBeforeQueueing() {
        buffer.accept("[12:00:00 INFO] Steve[/203.0.113.7:1] code 482910 pw hunter22 Bearer abc.def");
        assertEquals(1, buffer.flush(this::send, 1));
        String line = lines(0).get(0);
        assertEquals("[12:00:00 INFO] Steve[/[redacted-ip]:1] code [redacted] pw [redacted] Bearer [redacted]", line);
    }

    @Test
    void splitsMultilineAndStripsControlAndAnsi() {
        buffer.accept("first\u001B[31m red\u001B[0m\r\nsecond\u0007 bell\n\n  \nthird");
        buffer.flush(this::send, 1);
        assertEquals(List.of("first red", "second  bell", "third"), lines(0));
    }

    @Test
    void truncatesLongLinesWithoutSplittingSurrogates() {
        buffer.accept("a".repeat(ConsoleBuffer.MAX_LINE_CHARS - 2) + "😀😀");
        buffer.accept("b".repeat(5_000));
        buffer.flush(this::send, 1);
        for (String line : lines(0)) {
            assertTrue(line.length() <= ConsoleBuffer.MAX_LINE_CHARS);
            assertTrue(line.endsWith("…"));
            assertFalse(Character.isHighSurrogate(line.charAt(line.length() - 2)));
        }
    }

    @Test
    void limitsLinesPerEvent() {
        buffer.accept("x\n".repeat(50));
        assertEquals(ConsoleBuffer.MAX_LINES_PER_EVENT, buffer.size());
    }

    @Test
    void batchesAreBoundedByLinesAndChars() {
        for (int i = 0; i < 100; i++) {
            buffer.accept("line " + i);
        }
        assertEquals(100, buffer.flush(this::send, 10));
        assertEquals(4, sent.size());
        assertEquals(ConsoleBuffer.MAX_LINES_PER_BATCH, lines(0).size());

        sent.clear();
        for (int i = 0; i < 50; i++) {
            buffer.accept("c".repeat(ConsoleBuffer.MAX_LINE_CHARS));
        }
        buffer.flush(this::send, 10);
        for (int b = 0; b < sent.size(); b++) {
            assertTrue(lines(b).stream().mapToInt(String::length).sum() <= ConsoleBuffer.MAX_CHARS_PER_BATCH);
        }
    }

    @Test
    void respectsMaxBatchesPerFlush() {
        for (int i = 0; i < 100; i++) {
            buffer.accept("line " + i);
        }
        assertEquals(60, buffer.flush(this::send, 2));
        assertEquals(40, buffer.size());
    }

    @Test
    void keepsOrderAndRetriesAfterRejectedSend() {
        buffer.accept("one");
        buffer.accept("two");
        accept.set(false);
        assertEquals(0, buffer.flush(this::send, 3));
        assertEquals(2, buffer.size());
        accept.set(true);
        assertEquals(2, buffer.flush(this::send, 3));
        assertEquals(List.of("one", "two"), lines(0));
    }

    @Test
    void dropsOldestWhenFullAndReportsDroppedCount() {
        ConsoleBuffer small = new ConsoleBuffer(new Redactor(List.of()), 3);
        for (int i = 1; i <= 5; i++) {
            small.accept("l" + i);
        }
        assertEquals(3, small.size());
        small.flush(this::send, 1);
        assertEquals(List.of("[BDL] 2 console lines dropped", "l3", "l4", "l5"), lines(0));
        assertEquals(0, small.flush(this::send, 1));
    }

    @Test
    void droppedCountSurvivesRejectedSend() {
        ConsoleBuffer small = new ConsoleBuffer(new Redactor(List.of()), 1);
        small.accept("a");
        small.accept("b");
        accept.set(false);
        small.flush(this::send, 1);
        accept.set(true);
        small.flush(this::send, 1);
        assertEquals(List.of("[BDL] 1 console lines dropped", "b"), lines(0));
    }

    @Test
    void ignoresNullAndEmptyInput() {
        buffer.accept(null);
        buffer.accept("");
        assertEquals(0, buffer.size());
    }
}
