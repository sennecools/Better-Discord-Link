package com.betterdiscordlink.console;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiPredicate;
import java.util.regex.Pattern;

/** Bounded queue of already-redacted console lines, drained as size-limited console.batch frames. */
final class ConsoleBuffer {
    static final int MAX_LINE_CHARS = 1000;
    static final int MAX_LINES_PER_EVENT = 20;
    static final int MAX_LINES_PER_BATCH = 30;
    // 24k chars at worst-case 6 JSON bytes per char stays far below the 256 KiB frame limit
    static final int MAX_CHARS_PER_BATCH = 24_000;
    private static final int MAX_RAW_CHARS = 16_384;
    private static final Pattern ANSI = Pattern.compile("\u001B\\[[0-9;?]*[ -/]*[@-~]");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}\\u2028\\u2029&&[^\\r\\n]]");
    private static final Pattern LINE_BREAK = Pattern.compile("\\R");

    private final Redactor redactor;
    private final LinkedBlockingDeque<String> queue;
    private final AtomicLong dropped = new AtomicLong();

    ConsoleBuffer(Redactor redactor, int capacity) {
        this.redactor = Objects.requireNonNull(redactor, "redactor");
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        this.queue = new LinkedBlockingDeque<>(capacity);
    }

    /** Redacts first, then sanitizes, splits and enqueues; the oldest line is dropped when full. */
    void accept(String raw) {
        if (raw == null || raw.isEmpty()) {
            return;
        }
        String capped = raw.length() > MAX_RAW_CHARS ? raw.substring(0, MAX_RAW_CHARS) : raw;
        String redacted = redactor.redact(ANSI.matcher(capped).replaceAll(""));
        int emitted = 0;
        for (String part : LINE_BREAK.split(redacted)) {
            String line = CONTROL.matcher(part).replaceAll(" ").stripTrailing();
            if (line.isEmpty()) {
                continue;
            }
            if (emitted++ >= MAX_LINES_PER_EVENT) {
                dropped.incrementAndGet();
                continue;
            }
            offer(truncate(line));
        }
    }

    int size() {
        return queue.size();
    }

    /** Sends up to maxBatches batches; stops at the first rejected send and keeps those lines queued. */
    int flush(BiPredicate<String, JsonObject> sender, int maxBatches) {
        int sentLines = 0;
        for (int batch = 0; batch < maxBatches; batch++) {
            List<String> lines = new ArrayList<>(MAX_LINES_PER_BATCH);
            long droppedNow = dropped.getAndSet(0);
            int chars = 0;
            if (droppedNow > 0) {
                String notice = "[BDL] " + droppedNow + " console lines dropped";
                lines.add(notice);
                chars += notice.length();
            }
            String next;
            while (lines.size() < MAX_LINES_PER_BATCH && (next = queue.peekFirst()) != null
                    && (lines.isEmpty() || chars + next.length() <= MAX_CHARS_PER_BATCH)) {
                String taken = queue.pollFirst();
                if (taken == null) {
                    break;
                }
                lines.add(taken);
                chars += taken.length();
            }
            if (lines.isEmpty()) {
                return sentLines;
            }
            if (!send(sender, lines)) {
                requeue(lines, droppedNow);
                return sentLines;
            }
            sentLines += lines.size();
        }
        return sentLines;
    }

    private boolean send(BiPredicate<String, JsonObject> sender, List<String> lines) {
        JsonArray array = new JsonArray(lines.size());
        lines.forEach(array::add);
        JsonObject data = new JsonObject();
        data.add("lines", array);
        return sender.test("console.batch", data);
    }

    private void requeue(List<String> lines, long droppedNow) {
        int start = droppedNow > 0 ? 1 : 0;
        if (droppedNow > 0) {
            dropped.addAndGet(droppedNow);
        }
        for (int i = lines.size() - 1; i >= start; i--) {
            if (!queue.offerFirst(lines.get(i))) {
                dropped.incrementAndGet();
            }
        }
    }

    private void offer(String line) {
        while (!queue.offerLast(line)) {
            if (queue.pollFirst() != null) {
                dropped.incrementAndGet();
            }
        }
    }

    private static String truncate(String line) {
        if (line.length() <= MAX_LINE_CHARS) {
            return line;
        }
        int end = MAX_LINE_CHARS - 1;
        if (Character.isHighSurrogate(line.charAt(end - 1))) {
            end--;
        }
        return line.substring(0, end) + "…";
    }
}
