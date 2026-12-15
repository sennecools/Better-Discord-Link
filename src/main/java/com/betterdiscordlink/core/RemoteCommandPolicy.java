package com.betterdiscordlink.core;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** Decides whether a hub-issued command may run: only when enabled and its leading words match an allowed prefix. */
public final class RemoteCommandPolicy {
    public static final String WILDCARD = "*";
    public static final int MAX_COMMAND = 1024;
    public static final int MAX_OUTPUT = 4000;

    public record Verdict(String command, String error) {
        public boolean allowed() {
            return error == null;
        }

        static Verdict allow(String command) {
            return new Verdict(Objects.requireNonNull(command, "command"), null);
        }

        static Verdict reject(String error) {
            return new Verdict(null, Objects.requireNonNull(error, "error"));
        }
    }

    private RemoteCommandPolicy() {
    }

    public static Verdict check(boolean enabled, List<String> allowedPrefixes, String raw) {
        if (!enabled) {
            return Verdict.reject("remote commands are disabled on this server");
        }
        String command = raw == null ? "" : raw.strip();
        while (command.startsWith("/")) {
            command = command.substring(1).stripLeading();
        }
        if (command.isEmpty()) {
            return Verdict.reject("command is empty");
        }
        if (command.length() > MAX_COMMAND) {
            return Verdict.reject("command is longer than " + MAX_COMMAND + " characters");
        }
        if (command.chars().anyMatch(Character::isISOControl)) {
            return Verdict.reject("command contains control characters");
        }
        String normalized = command.replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        for (String prefix : allowedPrefixes) {
            if (WILDCARD.equals(prefix) || normalized.equals(prefix) || normalized.startsWith(prefix + " ")) {
                return Verdict.allow(command);
            }
        }
        return Verdict.reject("command is not in remoteCommands.allowedPrefixes");
    }

    public static String output(List<String> lines) {
        String joined = String.join("\n", lines).strip();
        return joined.length() <= MAX_OUTPUT ? joined : joined.substring(0, MAX_OUTPUT - 1) + "…";
    }
}
