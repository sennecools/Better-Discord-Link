package com.betterdiscordlink.minecraft;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.util.Mth;

/** Renders config templates with {@code &} codes, {@code <#RRGGBB>}, two-colour gradients and {@code {placeholders}}. */
public final class StyledText {
    private static final String HEX = "#([0-9a-fA-F]{6})";
    private static final Pattern TOKEN = Pattern.compile("<gradient:" + HEX + ":" + HEX + ">(?<body>.*?)</gradient>"
            + "|<#(?<hex>[0-9a-fA-F]{6})>|(?<code>[&§](?:#[0-9a-fA-F]{6}|[0-9a-fk-orA-FK-OR]))|\\{(?<name>[a-z]+)}",
            Pattern.DOTALL);
    private static final Pattern GRAPHEME = Pattern.compile("\\X");

    private record Run(String text, Style style) {
    }

    private StyledText() {
    }

    /** Values are inserted after parsing, so markup inside them stays literal. An empty value also takes the space after it. */
    public static MutableComponent render(String template, Map<String, Component> values) {
        List<Run> runs = new ArrayList<>();
        read(runs, template, Style.EMPTY, values);
        MutableComponent out = Component.empty();
        for (Run run : runs) {
            out.append(Component.literal(run.text()).withStyle(run.style()));
        }
        return out;
    }

    private static void read(List<Run> out, String template, Style style, Map<String, Component> values) {
        Matcher token = TOKEN.matcher(template);
        int last = 0;
        while (token.find()) {
            add(out, template.substring(last, token.start()), style);
            last = token.end();
            if (token.group("body") != null) {
                List<Run> body = new ArrayList<>();
                read(body, token.group("body"), style.withColor((TextColor) null), values);
                addGradient(out, body, rgb(token.group(1)), rgb(token.group(2)));
            } else if (token.group("hex") != null) {
                style = style.withColor(rgb(token.group("hex")));
            } else if (token.group("code") != null) {
                style = ChatFormat.code(template, token.start(), Style.EMPTY, style);
            } else {
                Component value = values.get(token.group("name"));
                if (value == null) {
                    add(out, token.group(), style);
                } else if (value.getString().isEmpty()) {
                    last += template.startsWith(" ", last) ? 1 : 0;
                } else {
                    value.visit((own, text) -> {
                        add(out, text, own);
                        return Optional.empty();
                    }, style);
                }
            }
        }
        add(out, template.substring(last), style);
    }

    private static void addGradient(List<Run> out, List<Run> body, int from, int to) {
        long length = body.stream().mapToLong(run -> GRAPHEME.matcher(run.text()).results().count()).sum();
        int position = 0;
        for (Run run : body) {
            for (String grapheme : GRAPHEME.matcher(run.text()).results().map(MatchResult::group).toList()) {
                int color = mix(from, to, position++ / (float) Math.max(1, length - 1));
                add(out, grapheme, run.style().getColor() == null ? run.style().withColor(color) : run.style());
            }
        }
    }

    private static void add(List<Run> out, String text, Style style) {
        if (text.isEmpty()) {
            return;
        }
        if (!out.isEmpty() && out.getLast().style().equals(style)) {
            text = out.removeLast().text() + text;
        }
        out.add(new Run(text, style));
    }

    private static int mix(int from, int to, float progress) {
        int color = 0;
        for (int shift = 16; shift >= 0; shift -= 8) {
            color |= Math.round(Mth.lerp(progress, from >> shift & 0xFF, to >> shift & 0xFF)) << shift;
        }
        return color;
    }

    private static int rgb(String hex) {
        return Integer.parseInt(hex, 16);
    }
}
