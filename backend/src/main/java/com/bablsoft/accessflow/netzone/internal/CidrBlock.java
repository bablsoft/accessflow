package com.bablsoft.accessflow.netzone.internal;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Optional;

/**
 * An IPv4 or IPv6 CIDR block. Parsing is literal-only: the input is checked to be a numeric IP
 * shape before {@link InetAddress#getByName} is called, so it can never trigger a DNS lookup. A
 * bare address without {@code /prefix} is read as a single host.
 */
record CidrBlock(byte[] network, int prefixLength) {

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
        int prefix;
        try {
            prefix = Integer.parseInt(trimmed.substring(slash + 1).trim());
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
        if (prefix < 0 || prefix > max) {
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
        if (trimmed.isEmpty() || !isLiteral(trimmed)) {
            return null;
        }
        try {
            return InetAddress.getByName(trimmed).getAddress();
        } catch (UnknownHostException ex) {
            return null;
        }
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

    private static boolean isLiteral(String value) {
        boolean hasDot = false;
        boolean hasColon = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '.') {
                hasDot = true;
            } else if (c == ':') {
                hasColon = true;
            } else if (Character.digit(c, 16) < 0) {
                return false;
            }
        }
        return hasDot || hasColon;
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
