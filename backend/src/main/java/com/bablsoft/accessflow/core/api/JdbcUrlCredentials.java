package com.bablsoft.accessflow.core.api;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds and masks credentials embedded in a datasource connection URL (#1520): the password of a
 * {@code scheme://user:password@host} userinfo, Oracle's {@code jdbc:oracle:thin:user/password@}
 * form, and the value of any credential-named parameter ({@code ?password=}, {@code ;pwd=},
 * {@code &token=}, {@code (PASSWORD=…)}, {@code ,PASSWORD=}, {@code :password=}). A username alone
 * is not a credential. Datasource URLs must never carry a secret: the write path refuses one and
 * every read masks one.
 */
public final class JdbcUrlCredentials {

    public static final String REDACTED = "<redacted>";

    private static final Pattern USERINFO =
            Pattern.compile("(://[^/?#@\\s:;]*:)([^/?#\\s;]+)(@)");
    private static final Pattern ORACLE_USER_SLASH_PASSWORD =
            Pattern.compile("(?i)^(jdbc:oracle:[a-z0-9]+:[^/@:\\s]+/)(\\S+)(@)");
    private static final Pattern PARAMETER =
            Pattern.compile("([?&;(]\\s*)([A-Za-z0-9_.\\-]+)(\\s*=\\s*)(\\{[^}]*}|[^&;()]*)");

    // Drivers that put parameters in the path: jdbc:teradata://h/A=1,B=2, jdbc:db2://h/db:a=1;b=2;,
    // jdbc:mysql://(host=h,password=p)/db. A `?` or `;` ends that part: from there on PARAMETER
    // applies, and a comma or a colon belongs to a value.
    private static final Pattern PATH_PARAMETER =
            Pattern.compile("[?;]|[:,/]\\s*([A-Za-z0-9_.\\-]+)\\s*=\\s*");

    // keyvaultproviderclientkey in full: SQL Server's own clientKey is a file location.
    private static final String[] SECRET_TERMS = {"password", "passwd", "pwd", "secret",
        "credential", "apikey", "token", "privatekey", "accesskey", "passphrase", "passcode",
        "pvtkey", "keyvaultproviderclientkey"};
    // A key ending in one of these names a setting about a secret, not the secret itself
    // (private_key_file, passwordCharacterEncoding, sslpasswordcallback, accessTokenCallbackClass).
    private static final String[] SETTING_SUFFIXES = {"file", "path", "url", "uri", "type",
        "class", "classname", "callback", "encoding", "charset", "provider", "mode", "method", "plugin"};

    // Flags (useDefaultGSSCredential=true) and token kinds (OIDC_TOKEN=id_token), not secrets.
    private static final Set<String> SETTING_VALUES =
            Set.of("", "true", "false", "on", "off", "access_token", "id_token");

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
        return redactParameters(redactPathParameters(redacted));
    }

    private static String redactParameters(String url) {
        var matcher = PARAMETER.matcher(url);
        var out = new StringBuilder();
        int copied = 0;
        int from = 0;
        while (matcher.find(from)) {
            from = matcher.end();
            if (isSecretKey(matcher.group(2))) {
                int end = parameterValueEnd(url, matcher);
                if (isSecretValue(url.substring(matcher.start(4), end).strip())) {
                    out.append(url, copied, matcher.start(4)).append(REDACTED);
                    copied = end;
                    from = end;
                }
            }
        }
        return out.append(url, copied, url.length()).toString();
    }

    // PARAMETER stops a value at a bracket, which closes it only in a descriptor: (PASSWORD=x).
    // Anywhere else the bracket is part of the value (?password=(x)), which runs to the next & or ;.
    private static int parameterValueEnd(String url, Matcher matcher) {
        int end = matcher.end();
        if (end == url.length() || (url.charAt(end) != '(' && url.charAt(end) != ')')) {
            return end;
        }
        if (url.charAt(end) == ')' && matcher.group(1).charAt(0) == '(') {
            return end;
        }
        while (end < url.length() && url.charAt(end) != '&' && url.charAt(end) != ';') {
            end++;
        }
        return end;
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

    private static String redactPathParameters(String url) {
        var matcher = PATH_PARAMETER.matcher(url);
        var out = new StringBuilder();
        int copied = 0;
        int from = 0;
        while (matcher.find(from) && matcher.group(1) != null) {
            from = matcher.end();
            if (isSecretKey(matcher.group(1))) {
                int end = pathValueEnd(url, matcher.start(), matcher.end());
                if (isSecretValue(url.substring(from, end).strip())) {
                    out.append(url, copied, from).append(REDACTED);
                    copied = end;
                }
                from = end;
            }
        }
        return out.append(url, copied, url.length()).toString();
    }

    // DB2 separates by `;`, the others by `,` — where a value holding a comma is single-quoted.
    private static int pathValueEnd(String url, int separator, int start) {
        boolean semicolons = url.charAt(separator) == ':';
        boolean inParentheses = url.lastIndexOf('(', separator) > url.lastIndexOf(')', separator);
        boolean quoted = false;
        for (int i = start; i < url.length(); i++) {
            char c = url.charAt(i);
            if (c == '\'' && !semicolons) {
                quoted = !quoted;
            } else if (!quoted && (c == (semicolons ? ';' : ',') || (c == ')' && inParentheses))) {
                return i;
            }
        }
        return url.length();
    }

    private static boolean isSecretKey(String key) {
        var normalized = key.toLowerCase(Locale.ROOT).replaceAll("[_.\\-]", "");
        for (var suffix : SETTING_SUFFIXES) {
            if (normalized.endsWith(suffix)) {
                return false;
            }
        }
        // Teradata's LOGDATA holds the credentials of the chosen LOGMECH (LDAP password, JWT).
        if (normalized.equals("logdata")) {
            return true;
        }
        for (var term : SECRET_TERMS) {
            if (normalized.contains(term)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSecretValue(String value) {
        return !SETTING_VALUES.contains(value.toLowerCase(Locale.ROOT));
    }
}
