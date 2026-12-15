package com.betterdiscordlink.core;

import java.util.regex.Pattern;

/** Pure-text handling of chat rank labels that may carry legacy {@code &}/{@code §} colour codes. */
public final class RankText {
    private static final Pattern CODES = Pattern.compile(
            "[&§]#[0-9a-fA-F]{6}|[§&]x(?:[§&][0-9a-fA-F]){6}|[&§][0-9a-fk-orA-FK-OR]");

    private RankText() {
    }

    /** Removes colour, hex and formatting codes and surrounding whitespace. */
    public static String plain(String text) {
        return text == null ? "" : CODES.matcher(text).replaceAll("").strip();
    }

    /** True when the plain text is already wrapped as {@code [Owner]}. */
    public static boolean bracketed(String plain) {
        return plain.length() > 1 && plain.charAt(0) == '[' && plain.charAt(plain.length() - 1) == ']';
    }

    /** Plain {@code [Rank]} label, empty for a blank rank, never double-wrapped. */
    public static String label(String rank) {
        String plain = plain(rank);
        return plain.isEmpty() || bracketed(plain) ? plain : "[" + plain + "]";
    }

    /** The display name without any leading copy of the rank, e.g. {@code [Owner] Steve} becomes {@code Steve}. */
    public static String withoutRank(String displayName, String rank) {
        String name = plain(displayName);
        String label = label(rank);
        if (label.isEmpty()) {
            return name;
        }
        String bare = plain(rank);
        boolean stripped = true;
        while (stripped) {
            stripped = false;
            for (String prefix : new String[]{label, bare}) {
                if (name.length() > prefix.length() && name.startsWith(prefix)
                        && Character.isWhitespace(name.charAt(prefix.length()))) {
                    name = name.substring(prefix.length()).strip();
                    stripped = true;
                }
            }
        }
        return name;
    }
}
