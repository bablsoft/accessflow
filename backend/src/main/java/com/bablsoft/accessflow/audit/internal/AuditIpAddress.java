package com.bablsoft.accessflow.audit.internal;

import java.util.StringJoiner;

/**
 * The one reading of an IP address on its way to {@code audit_log.ip_address}.
 *
 * <p>The column is {@code inet}. A value PostgreSQL cannot read fails the insert, and one it reads
 * but prints differently ({@code 2001:DB8::1}, {@code 0:0:0:0:0:0:0:1}, {@code 10.0.0.1/32}) is
 * stored in PostgreSQL's form while the row's HMAC covers the caller's text, so the hash does not
 * match the row as it is read back. {@link #canonical} therefore returns exactly what PostgreSQL
 * prints for the address, or {@code null}; {@code AuditIpAddressIntegrationTest} holds the two to
 * each other. {@link #uncompressed} is for the verifier, and the rows written before that.
 *
 * <p>Literal only: nothing here resolves a name.
 */
public final class AuditIpAddress {

    private static final int GROUPS = 8;
    private static final int IPV4_MAPPED = 0xffff;
    /** Longer than any address with a zone; keeps the work on a hostile value constant. */
    private static final int MAX_LENGTH = 128;

    private AuditIpAddress() {
    }

    /**
     * @return {@code value} as PostgreSQL prints that host address, or {@code null} when it is
     *         not one IPv4 or IPv6 address literal. An IPv4 address is four decimal numbers with
     *         no leading zeros; a prefix length, a port, brackets and a name are refused. The zone
     *         of a scoped IPv6 address ({@code fe80::1%eth0}) is dropped: {@code inet} has no
     *         place for it.
     */
    public static String canonical(String value) {
        if (value == null || value.length() > MAX_LENGTH) {
            return null;
        }
        var text = value.trim();
        var octets = parseIpv4(text);
        if (octets != null) {
            return dotted(octets[0], octets[1], octets[2], octets[3]);
        }
        var groups = parseIpv6(withoutZone(text));
        return groups == null ? null : printIpv6(groups);
    }

    /**
     * The spelling {@code java.net} prints an IPv6 address in — all eight groups, no {@code ::} —
     * for the address {@code printed} names. A row written before {@link #canonical} existed was
     * hashed over this text when an IPv6 client connected directly, because it is what
     * {@code HttpServletRequest#getRemoteAddr} returned for that client.
     *
     * @return {@code null} when {@code printed} is not an IPv6 address the way PostgreSQL prints
     *         it, or the two spellings are the same
     */
    static String uncompressed(String printed) {
        var groups = parseIpv6(printed);
        if (groups == null || !printIpv6(groups).equals(printed)) {
            return null;
        }
        var uncompressed = join(groups, 0, GROUPS, false);
        return uncompressed.equals(printed) ? null : uncompressed;
    }

    private static int[] parseIpv4(String text) {
        var parts = text.split("\\.", -1);
        if (parts.length != 4) {
            return null;
        }
        var octets = new int[4];
        for (int i = 0; i < octets.length; i++) {
            octets[i] = parseNumber(parts[i], 10, 3);
            if (octets[i] < 0 || octets[i] > 255 || (parts[i].length() > 1 && parts[i].charAt(0) == '0')) {
                return null;
            }
        }
        return octets;
    }

    /** {@code text} up to its {@code %zone}; {@code null} when the zone is not an interface name. */
    private static String withoutZone(String text) {
        int percent = text.indexOf('%');
        if (percent < 0) {
            return text;
        }
        return isZone(text.substring(percent + 1)) ? text.substring(0, percent) : null;
    }

    /** ASCII letters, digits and {@code . _ - : @}, at least one. */
    private static boolean isZone(String zone) {
        for (int i = 0; i < zone.length(); i++) {
            char c = zone.charAt(i);
            if (digit(c, 36) < 0 && ".-_:@".indexOf(c) < 0) {
                return false;
            }
        }
        return !zone.isEmpty();
    }

    /** The eight 16-bit groups of an IPv6 literal, or {@code null}. */
    private static int[] parseIpv6(String text) {
        if (text == null) {
            return null;
        }
        int gap = text.indexOf("::");
        if (gap < 0) {
            var all = parseGroups(text, true);
            return all != null && all.length == GROUPS ? all : null;
        }
        var before = parseGroups(text.substring(0, gap), false);
        var after = parseGroups(text.substring(gap + 2), true);
        // "::" stands for at least one group
        if (before == null || after == null || before.length + after.length >= GROUPS) {
            return null;
        }
        var groups = new int[GROUPS];
        System.arraycopy(before, 0, groups, 0, before.length);
        System.arraycopy(after, 0, groups, GROUPS - after.length, after.length);
        return groups;
    }

    /**
     * The groups of a colon-separated run, none for an empty one, or {@code null}. An empty group
     * is refused, which is also what a second {@code ::} or a stray colon leaves. With
     * {@code dottedLast} the run may end in an IPv4 address, which is two groups.
     */
    private static int[] parseGroups(String text, boolean dottedLast) {
        if (text.isEmpty()) {
            return new int[0];
        }
        var parts = text.split(":", -1);
        var last = parts[parts.length - 1];
        var octets = dottedLast && last.indexOf('.') >= 0 ? parseIpv4(last) : null;
        int hexParts = octets == null ? parts.length : parts.length - 1;
        var groups = new int[octets == null ? hexParts : hexParts + 2];
        for (int i = 0; i < hexParts; i++) {
            groups[i] = parseNumber(parts[i], 16, 4);
            if (groups[i] < 0) {
                return null;
            }
        }
        if (octets != null) {
            groups[hexParts] = octets[0] << 8 | octets[1];
            groups[hexParts + 1] = octets[2] << 8 | octets[3];
        }
        return groups;
    }

    /** One to {@code maxDigits} digits of {@code radix} as a number, or {@code -1}. */
    private static int parseNumber(String text, int radix, int maxDigits) {
        if (text.isEmpty() || text.length() > maxDigits) {
            return -1;
        }
        int number = 0;
        for (int i = 0; i < text.length(); i++) {
            int digit = digit(text.charAt(i), radix);
            if (digit < 0) {
                return -1;
            }
            number = number * radix + digit;
        }
        return number;
    }

    // ASCII only: Character.digit also accepts the digits of other scripts.
    private static int digit(char c, int radix) {
        int digit = -1;
        if (c >= '0' && c <= '9') {
            digit = c - '0';
        } else if (c >= 'a' && c <= 'z') {
            digit = c - 'a' + 10;
        } else if (c >= 'A' && c <= 'Z') {
            digit = c - 'A' + 10;
        }
        return digit < radix ? digit : -1;
    }

    /**
     * PostgreSQL's {@code inet} output: lower-case groups without leading zeros, {@code ::} for
     * the first of the longest runs of two or more zero groups, and the last 32 bits in dotted
     * form for an IPv4-mapped ({@code ::ffff:a.b.c.d}) or IPv4-compatible ({@code ::a.b.c.d})
     * address.
     */
    private static String printIpv6(int[] groups) {
        int runStart = 0;
        int runLength = 0;
        int start = 0;
        for (int i = 0; i < GROUPS; i++) {
            if (groups[i] != 0) {
                start = i + 1;
            } else if (i - start + 1 > runLength) {
                runStart = start;
                runLength = i - start + 1;
            }
        }
        if (runLength < 2) {
            return join(groups, 0, GROUPS, false);
        }
        boolean dottedTail = runStart == 0
                && (runLength == 6 || (runLength == 5 && groups[5] == IPV4_MAPPED));
        return join(groups, 0, runStart, false) + "::"
                + join(groups, runStart + runLength, GROUPS, dottedTail);
    }

    /** Groups {@code from} to {@code to} joined by colons, the last two as an IPv4 address if asked. */
    private static String join(int[] groups, int from, int to, boolean dottedTail) {
        var joined = new StringJoiner(":");
        int hexEnd = dottedTail ? to - 2 : to;
        for (int i = from; i < hexEnd; i++) {
            joined.add(Integer.toHexString(groups[i]));
        }
        if (dottedTail) {
            joined.add(dotted(groups[to - 2] >> 8, groups[to - 2] & 0xff,
                    groups[to - 1] >> 8, groups[to - 1] & 0xff));
        }
        return joined.toString();
    }

    private static String dotted(int first, int second, int third, int fourth) {
        return first + "." + second + "." + third + "." + fourth;
    }
}
