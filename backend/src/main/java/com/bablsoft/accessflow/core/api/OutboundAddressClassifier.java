package com.bablsoft.accessflow.core.api;

import java.net.InetAddress;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/**
 * The one address classification every outbound-URL guard shares (#1332). It says which
 * {@link OutboundAddressCategory categories} an address falls into and holds no policy: each guard
 * decides which categories it refuses.
 *
 * <p>An IPv6 address that carries an IPv4 address — IPv4-mapped, IPv4-compatible, NAT64 or 6to4 —
 * also gets the categories of the address it carries, so an internal target cannot be reached by
 * re-encoding it.
 */
public final class OutboundAddressClassifier {

    private static final String GCP_METADATA_HOST = "metadata.google.internal";

    private OutboundAddressClassifier() {
    }

    /** The categories of {@code address}; empty when it is publicly routable. */
    public static Set<OutboundAddressCategory> classify(InetAddress address) {
        return classify(address.getAddress());
    }

    /** The categories of a raw 4-byte or 16-byte address. */
    public static Set<OutboundAddressCategory> classify(byte[] address) {
        var categories = EnumSet.noneOf(OutboundAddressCategory.class);
        if (address.length == 4) {
            classifyIpv4(address, categories);
        } else if (address.length != 16) {
            throw new IllegalArgumentException("An address is 4 or 16 bytes, not " + address.length);
        } else {
            classifyIpv6(address, categories);
        }
        return categories;
    }

    /**
     * The categories a host name has by its name alone, before any lookup: {@code localhost},
     * {@code *.localhost} and {@code metadata.google.internal}. Case, IPv6 brackets and one trailing
     * dot are ignored.
     */
    public static Set<OutboundAddressCategory> classifyHostName(String host) {
        var categories = EnumSet.noneOf(OutboundAddressCategory.class);
        var name = normalizeHost(host);
        if (name.equals("localhost") || name.endsWith(".localhost")) {
            categories.add(OutboundAddressCategory.LOOPBACK);
        }
        if (name.equals(GCP_METADATA_HOST)) {
            categories.add(OutboundAddressCategory.METADATA);
        }
        return categories;
    }

    /** {@code host} lower-cased, without IPv6 brackets and without one trailing dot. */
    public static String normalizeHost(String host) {
        var name = host == null ? "" : host.trim().toLowerCase(Locale.ROOT);
        if (name.startsWith("[") && name.endsWith("]")) {
            name = name.substring(1, name.length() - 1);
        }
        return name.endsWith(".") ? name.substring(0, name.length() - 1) : name;
    }

    private static void classifyIpv4(byte[] b, Set<OutboundAddressCategory> out) {
        int first = b[0] & 0xff;
        int second = b[1] & 0xff;
        int third = b[2] & 0xff;
        int fourth = b[3] & 0xff;
        if ((first == 169 && second == 254 && third == 169 && fourth == 254)
                || (first == 100 && second == 100 && third == 100 && fourth == 200)) {
            out.add(OutboundAddressCategory.METADATA); // AWS/Azure/GCP/OCI, Alibaba Cloud
        }
        if (first == 0) {
            out.add(OutboundAddressCategory.UNSPECIFIED);
        } else if (first == 127) {
            out.add(OutboundAddressCategory.LOOPBACK);
        } else if (first == 169 && second == 254) {
            out.add(OutboundAddressCategory.LINK_LOCAL);
        } else if (first == 10 || (first == 172 && second >= 16 && second <= 31)
                || (first == 192 && second == 168)) {
            out.add(OutboundAddressCategory.PRIVATE);
        } else if (first == 100 && second >= 64 && second <= 127) {
            out.add(OutboundAddressCategory.CGNAT);
        } else if (first >= 224 && first <= 239) {
            out.add(OutboundAddressCategory.MULTICAST);
        } else if (first >= 240 || isReservedIpv4(first, second, third)) {
            out.add(OutboundAddressCategory.RESERVED);
        }
    }

    private static boolean isReservedIpv4(int first, int second, int third) {
        return (first == 192 && second == 0 && (third == 0 || third == 2)) // IETF, TEST-NET-1
                || (first == 192 && second == 88 && third == 99)          // 6to4 relay anycast
                || (first == 198 && (second == 18 || second == 19))       // benchmarking
                || (first == 198 && second == 51 && third == 100)         // TEST-NET-2
                || (first == 203 && second == 0 && third == 113);         // TEST-NET-3
    }

    private static void classifyIpv6(byte[] b, Set<OutboundAddressCategory> out) {
        if (allZero(b, 0, 15) && b[15] == 1) {
            out.add(OutboundAddressCategory.LOOPBACK);
            return;
        }
        int first = b[0] & 0xff;
        int second = b[1] & 0xff;
        if (first == 0xff) {
            out.add(OutboundAddressCategory.MULTICAST);
        } else if (first == 0xfe && (second & 0xc0) == 0x80) {
            out.add(OutboundAddressCategory.LINK_LOCAL);
        } else if ((first == 0xfe && (second & 0xc0) == 0xc0) || (first & 0xfe) == 0xfc) {
            out.add(OutboundAddressCategory.PRIVATE);
        }
        if (isIpv6Metadata(b)) {
            out.add(OutboundAddressCategory.METADATA);
        }
        if (isNat64Prefix(b) && b[4] == 0x00 && b[5] == 0x01) {
            out.add(OutboundAddressCategory.RESERVED); // 64:ff9b:1::/48 local-use NAT64
        }
        var embedded = embeddedIpv4(b);
        if (embedded != null) {
            classifyIpv4(embedded, out);
        }
    }

    /** {@code fd00:ec2::254} (AWS IMDS) and {@code fd20:ce::254} (GCP metadata server). */
    private static boolean isIpv6Metadata(byte[] b) {
        boolean aws = b[1] == 0x00 && b[2] == 0x0e && (b[3] & 0xff) == 0xc2;
        boolean gcp = b[1] == 0x20 && b[2] == 0x00 && (b[3] & 0xff) == 0xce;
        return (b[0] & 0xff) == 0xfd && (aws || gcp)
                && allZero(b, 4, 14) && b[14] == 0x02 && b[15] == 0x54;
    }

    /** The IPv4 address an IPv6 address carries, or {@code null}. */
    private static byte[] embeddedIpv4(byte[] b) {
        boolean mapped = allZero(b, 0, 10) && (b[10] & 0xff) == 0xff && (b[11] & 0xff) == 0xff;
        boolean compatible = allZero(b, 0, 12);
        boolean nat64 = isNat64Prefix(b) && allZero(b, 4, 12);
        if (mapped || compatible || nat64) {
            return Arrays.copyOfRange(b, 12, 16);
        }
        if (b[0] == 0x20 && b[1] == 0x02) {
            return Arrays.copyOfRange(b, 2, 6); // 2002::/16 6to4
        }
        return null;
    }

    private static boolean isNat64Prefix(byte[] b) {
        return b[0] == 0x00 && b[1] == 0x64 && (b[2] & 0xff) == 0xff && (b[3] & 0xff) == 0x9b;
    }

    private static boolean allZero(byte[] b, int from, int to) {
        for (int i = from; i < to; i++) {
            if (b[i] != 0) {
                return false;
            }
        }
        return true;
    }
}
