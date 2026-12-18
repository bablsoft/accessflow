package com.bablsoft.accessflow.netzone.internal;

import java.util.Arrays;
import java.util.Optional;

/**
 * An IPv4 or IPv6 CIDR block. Parsing is purely textual — no resolver is ever consulted — and
 * accepts only dotted-quad IPv4 and RFC 4291 IPv6 text (with an optional embedded IPv4 tail). An
 * IPv4-mapped IPv6 address ({@code ::ffff:a.b.c.d}) is read as the IPv4 address, as the servlet
 * container reports it. A bare address without {@code /prefix} is a single host; a block whose
 * address has host bits set below the prefix is rejected.
 */
record CidrBlock(byte[] network, int prefixLength) {

    private static final int IPV4_BYTES = 4;
    private static final int IPV6_GROUPS = 8;

    static Optional<CidrBlock> parse(String cidr) {
        if (cidr == null || cidr.isBlank()) {
            return Optional.empty();
        }
        var trimmed = cidr.trim();
        int slash = trimmed.indexOf('/');
        var address = toBytes(slash < 0 ? trimmed : trimmed.substring(0, slash));
        if (address == null) {
            return Optional.empty();
        }
        int max = address.length * 8;
        if (slash < 0) {
            return Optional.of(new CidrBlock(address, max));
        }
        var prefixText = trimmed.substring(slash + 1);
        if (prefixText.isEmpty() || prefixText.length() > 3 || !prefixText.chars().allMatch(c -> c >= '0' && c <= '9')
                || (prefixText.length() > 1 && prefixText.charAt(0) == '0')) {
            return Optional.empty();
        }
        int prefix = Integer.parseInt(prefixText);
        if (prefix > max || hasHostBits(address, prefix)) {
            return Optional.empty();
        }
        return Optional.of(new CidrBlock(address, prefix));
    }

    /** Parses a numeric IP literal, or returns {@code null} when it is not one. */
    static byte[] toBytes(String ip) {
        if (ip == null) {
            return null;
        }
        var trimmed = ip.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.indexOf(':') >= 0 ? parseIpv6(trimmed) : parseIpv4(trimmed);
    }

    boolean contains(byte[] address) {
        if (address == null || address.length != network.length) {
            return false;
        }
        int fullBytes = prefixLength / 8;
        for (int i = 0; i < fullBytes; i++) {
            if (address[i] != network[i]) {
                return false;
            }
        }
        int remainingBits = prefixLength % 8;
        if (remainingBits == 0) {
            return true;
        }
        int mask = 0xFF << (8 - remainingBits);
        return (address[fullBytes] & mask) == (network[fullBytes] & mask);
    }

    private static boolean hasHostBits(byte[] address, int prefix) {
        for (int bit = prefix; bit < address.length * 8; bit++) {
            if ((address[bit / 8] & (0x80 >>> (bit % 8))) != 0) {
                return true;
            }
        }
        return false;
    }

    private static byte[] parseIpv4(String text) {
        var parts = text.split("\\.", -1);
        if (parts.length != IPV4_BYTES) {
            return null;
        }
        var bytes = new byte[IPV4_BYTES];
        for (int i = 0; i < IPV4_BYTES; i++) {
            var part = parts[i];
            if (part.isEmpty() || part.length() > 3 || !part.chars().allMatch(c -> c >= '0' && c <= '9')
                    || (part.length() > 1 && part.charAt(0) == '0')) {
                return null;
            }
            int value = Integer.parseInt(part);
            if (value > 255) {
                return null;
            }
            bytes[i] = (byte) value;
        }
        return bytes;
    }

    private static byte[] parseIpv6(String text) {
        byte[] ipv4Tail = null;
        var body = text;
        int lastColon = text.lastIndexOf(':');
        if (text.indexOf('.', lastColon) > lastColon) {
            ipv4Tail = parseIpv4(text.substring(lastColon + 1));
            if (ipv4Tail == null) {
                return null;
            }
            body = text.substring(0, lastColon + 1) + "0:0";
        }
        int doubleColon = body.indexOf("::");
        if (doubleColon >= 0 && body.indexOf("::", doubleColon + 1) >= 0) {
            return null;
        }
        var groups = new int[IPV6_GROUPS];
        if (doubleColon < 0) {
            if (!fill(body, groups, 0, IPV6_GROUPS)) {
                return null;
            }
        } else {
            var head = body.substring(0, doubleColon);
            var tail = body.substring(doubleColon + 2);
            int headCount = head.isEmpty() ? 0 : head.split(":", -1).length;
            int tailCount = tail.isEmpty() ? 0 : tail.split(":", -1).length;
            if (headCount + tailCount >= IPV6_GROUPS
                    || (!head.isEmpty() && !fill(head, groups, 0, headCount))
                    || (!tail.isEmpty() && !fill(tail, groups, IPV6_GROUPS - tailCount, tailCount))) {
                return null;
            }
        }
        var bytes = new byte[16];
        for (int i = 0; i < IPV6_GROUPS; i++) {
            bytes[2 * i] = (byte) (groups[i] >>> 8);
            bytes[2 * i + 1] = (byte) groups[i];
        }
        if (ipv4Tail != null) {
            System.arraycopy(ipv4Tail, 0, bytes, 12, IPV4_BYTES);
        }
        return isIpv4Mapped(bytes) ? Arrays.copyOfRange(bytes, 12, 16) : bytes;
    }

    private static boolean fill(String text, int[] groups, int offset, int expected) {
        var parts = text.split(":", -1);
        if (parts.length != expected) {
            return false;
        }
        for (int i = 0; i < parts.length; i++) {
            var part = parts[i];
            if (part.isEmpty() || part.length() > 4 || !part.chars().allMatch(CidrBlock::isAsciiHex)) {
                return false;
            }
            groups[offset + i] = Integer.parseInt(part, 16);
        }
        return true;
    }

    private static boolean isAsciiHex(int c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static boolean isIpv4Mapped(byte[] bytes) {
        for (int i = 0; i < 10; i++) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return bytes[10] == (byte) 0xFF && bytes[11] == (byte) 0xFF;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof CidrBlock other
                && prefixLength == other.prefixLength
                && Arrays.equals(network, other.network);
    }

    @Override
    public int hashCode() {
        return 31 * Arrays.hashCode(network) + prefixLength;
    }

    @Override
    public String toString() {
        return "CidrBlock[" + Arrays.toString(network) + "/" + prefixLength + "]";
    }
}
