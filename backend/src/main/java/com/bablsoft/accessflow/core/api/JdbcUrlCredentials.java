package com.bablsoft.accessflow.core.api;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds and masks credentials embedded in a datasource connection URL (#1520): the password of a
 * {@code scheme://user:password@host} userinfo, Oracle's {@code jdbc:oracle:thin:user/password@}
 * form, and the value of any credential-named parameter ({@code ?password=}, {@code ;pwd=},
 * {@code &token=}, {@code (PASSWORD=…)}). A username alone is not a credential. Datasource URLs
 * must never carry a secret: the write path refuses one and every read masks one.
 */
public final class JdbcUrlCredentials {

    public static final String REDACTED = "<redacted>";

    private static final Pattern USERINFO =
            Pattern.compile("(://[^/?#@\\s:;]*:)([^/?#\\s;]+)(@)");
    private static final Pattern ORACLE_USER_SLASH_PASSWORD =
            Pattern.compile("(?i)^(jdbc:oracle:[a-z0-9]+:[^/@:\\s]+/)(\\S+)(@)");
    private static final Pattern PARAMETER =
            Pattern.compile("([?&;(]\\s*)([A-Za-z0-9_.\\-]+)(\\s*=\\s*)(\\{[^}]*}|[^&;()]*)");

    private static final String[] SECRET_TERMS = {"password", "passwd", "pwd", "secret",
        "credential", "apikey", "token", "privatekey", "accesskey"};
    // A key ending in one of these names a setting about a secret, not the secret itself
    // (private_key_file, passwordCharacterEncoding, sslpasswordcallback, accessTokenCallbackClass).
    private static final String[] SETTING_SUFFIXES = {"file", "path", "url", "uri", "type",
        "class", "callback", "encoding", "charset", "provider", "mode", "method", "plugin"};

    private JdbcUrlCredentials() {
    }

    public static boolean containsCredentials(String url) {
        if (url == null || url.isBlank()) {
            return false;
        }
        return !redact(url).equals(url) || url.contains(REDACTED);
    }

    public static String redact(String url) {
        if (url == null || url.isBlank()) {
            return url;
        }
        var redacted = replaceGroup(ORACLE_USER_SLASH_PASSWORD, url);
        redacted = replaceGroup(USERINFO, redacted);
        var matcher = PARAMETER.matcher(redacted);
        var out = new StringBuilder();
        while (matcher.find()) {
            var value = matcher.group(4).strip();
            var replacement = isSecretKey(matcher.group(2)) && isSecretValue(value)
                    ? matcher.group(1) + matcher.group(2) + matcher.group(3) + REDACTED
                    : matcher.group();
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static String replaceGroup(Pattern pattern, String input) {
        var matcher = pattern.matcher(input);
        var out = new StringBuilder();
        while (matcher.find()) {
            matcher.appendReplacement(out,
                    Matcher.quoteReplacement(matcher.group(1) + REDACTED + matcher.group(3)));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static boolean isSecretKey(String key) {
        var normalized = key.toLowerCase(Locale.ROOT).replaceAll("[_.\\-]", "");
        for (var suffix : SETTING_SUFFIXES) {
            if (normalized.endsWith(suffix)) {
                return false;
            }
        }
        for (var term : SECRET_TERMS) {
            if (normalized.contains(term)) {
                return true;
            }
        }
        return false;
    }

    // A flag (useDefaultGSSCredential=true) is a setting, not a secret.
    private static boolean isSecretValue(String value) {
        return !value.isEmpty() && !value.equalsIgnoreCase("true")
                && !value.equalsIgnoreCase("false");
    }
}
