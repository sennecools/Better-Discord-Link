package com.betterdiscordlink.console;

import com.betterdiscordlink.config.Config;

import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Strips secrets and personal network data from console text before it is queued or leaves the server. */
public final class Redactor {
    static final String MASK = "[redacted]";
    static final String IP_MASK = "[redacted-ip]";
    private static final int MIN_SECRET_LENGTH = 4;

    private static final Pattern WEBHOOK_URL = Pattern.compile(
            "(?i)https?://(?:[\\w-]+\\.)?discord(?:app)?\\.com/api(?:/v\\d+)?/webhooks/\\d+/[\\w-]+(?:\\?\\S*)?");
    private static final Pattern BOT_TOKEN = Pattern.compile("(?<![\\w-])[\\w-]{23,28}\\.[\\w-]{6,7}\\.[\\w-]{27,}(?![\\w-])");
    private static final Pattern AUTH_SCHEME = Pattern.compile("(?i)\\b(Bearer)\\s+[A-Za-z0-9\\-._~+/]+=*");
    private static final Pattern COMMAND_ARGS = Pattern.compile(
            "(?i)(\\bcommand:\\s*/?|(?<![\\w/])/)(login|l|register|reg|unregister|unreg|changepassword|changepass|setpassword|resetpassword"
                    + "|passwd|password|pass|auth|authenticate|2fa|totp|verify|discord|discordlink|bdl)(?=\\s)[^\\r\\n]*");
    private static final Pattern KEY_VALUE = Pattern.compile(
            "(?i)\\b(password|passwd|pwd|token|secret|api[-_]?key|webhook)(\"?\\s*[:=]\\s*\"?)[^\\s\"',;]+");
    private static final Pattern IPV6_CANDIDATE = Pattern.compile(
            "(?<![0-9A-Za-z:.])[0-9A-Fa-f:]{2,45}(?:\\.[0-9]{1,3}){0,3}(?:%[0-9A-Za-z._-]+)?(?![0-9A-Za-z])");
    private static final Pattern IPV4 = Pattern.compile(
            "(?<![\\d.])(?:(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(?!\\d)");
    private static final Pattern SIX_DIGITS = Pattern.compile("(?<!\\d)\\d{6}(?!\\d)");

    private final Pattern secrets;

    public Redactor(Collection<String> configuredSecrets) {
        Objects.requireNonNull(configuredSecrets, "configuredSecrets");
        Set<String> unique = new LinkedHashSet<>();
        for (String secret : configuredSecrets) {
            if (secret != null && secret.strip().length() >= MIN_SECRET_LENGTH) {
                unique.add(secret.strip());
            }
        }
        if (unique.isEmpty()) {
            this.secrets = null;
        } else {
            String alternation = unique.stream()
                    .sorted(Comparator.comparingInt(String::length).reversed())
                    .map(Pattern::quote)
                    .reduce((a, b) -> a + "|" + b)
                    .orElseThrow();
            this.secrets = Pattern.compile(alternation);
        }
    }

    /** Builds a redactor that also masks every secret value held in the configuration. */
    public static Redactor forConfig(Config config) {
        Objects.requireNonNull(config, "config");
        Set<String> values = new LinkedHashSet<>();
        values.add(config.hubToken);
        values.add(config.botToken);
        values.add(config.webhookUrl);
        String webhookToken = lastPathSegment(config.webhookUrl);
        if (webhookToken != null) {
            values.add(webhookToken);
        }
        return new Redactor(values);
    }

    public String redact(String text) {
        if (text == null || text.isEmpty()) {
            return text == null ? "" : text;
        }
        String out = text;
        if (secrets != null) {
            out = secrets.matcher(out).replaceAll(Matcher.quoteReplacement(MASK));
        }
        out = WEBHOOK_URL.matcher(out).replaceAll(MASK);
        out = BOT_TOKEN.matcher(out).replaceAll(MASK);
        out = AUTH_SCHEME.matcher(out).replaceAll("$1 " + MASK);
        out = COMMAND_ARGS.matcher(out).replaceAll("$1$2 " + MASK);
        out = KEY_VALUE.matcher(out).replaceAll("$1$2" + MASK);
        out = IPV6_CANDIDATE.matcher(out).replaceAll(Redactor::replaceIpv6);
        out = IPV4.matcher(out).replaceAll(IP_MASK);
        return SIX_DIGITS.matcher(out).replaceAll(MASK);
    }

    private static String lastPathSegment(String url) {
        if (url == null) {
            return null;
        }
        String trimmed = url.strip();
        int query = trimmed.indexOf('?');
        if (query >= 0) {
            trimmed = trimmed.substring(0, query);
        }
        int slash = trimmed.lastIndexOf('/');
        return slash < 0 ? null : trimmed.substring(slash + 1);
    }

    private static String replaceIpv6(MatchResult match) {
        String candidate = match.group();
        String zoneless = candidate;
        int zone = zoneless.indexOf('%');
        if (zone >= 0) {
            zoneless = zoneless.substring(0, zone);
        }
        int end = zoneless.length();
        while (end > 0 && zoneless.charAt(end - 1) == ':' && !(end >= 2 && zoneless.charAt(end - 2) == ':')) {
            end--;
        }
        if (end == zoneless.length() ? !isIpv6(zoneless) : !isIpv6(zoneless.substring(0, end))) {
            return Matcher.quoteReplacement(candidate);
        }
        String trailing = end == zoneless.length() ? "" : zoneless.substring(end);
        return Matcher.quoteReplacement(IP_MASK + trailing);
    }

    static boolean isIpv6(String address) {
        if (address.isEmpty() || address.indexOf(':') < 0) {
            return false;
        }
        int doubleColon = address.indexOf("::");
        if (doubleColon != address.lastIndexOf("::")) {
            return false;
        }
        if (doubleColon < 0) {
            return countGroups(address, true) == 8;
        }
        int head = countGroups(address.substring(0, doubleColon), false);
        int tail = countGroups(address.substring(doubleColon + 2), true);
        return head >= 0 && tail >= 0 && head + tail <= 7;
    }

    private static int countGroups(String part, boolean mayEndWithIpv4) {
        if (part.isEmpty()) {
            return 0;
        }
        List<String> groups = List.of(part.split(":", -1));
        int count = 0;
        for (int i = 0; i < groups.size(); i++) {
            String group = groups.get(i);
            if (mayEndWithIpv4 && i == groups.size() - 1 && group.indexOf('.') >= 0) {
                if (!IPV4.matcher(group).matches()) {
                    return -1;
                }
                count += 2;
            } else if (group.isEmpty() || group.length() > 4 || !group.chars().allMatch(c -> Character.digit(c, 16) >= 0)) {
                return -1;
            } else {
                count++;
            }
        }
        return count;
    }
}
