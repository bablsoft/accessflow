package com.bablsoft.accessflow.audit.internal;

import com.bablsoft.accessflow.audit.internal.persistence.entity.AuditLogEntity;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Pure (no Spring) HMAC-SHA256 builder for the audit-log tamper-evident chain.
 *
 * <p>The canonical form is a length-prefixed concatenation of every audited field. Length-prefixing
 * (4-byte big-endian; -1 marks NULL with no payload) makes the encoding injective — no two
 * distinct field tuples can produce the same byte string, so collisions cannot be engineered by
 * shifting characters between fields.
 *
 * <p>Metadata is recursively normalised through {@link TreeMap}/sorted-list traversal before
 * re-serialisation, so JSON key order in the stored {@code metadata} column has no effect on the
 * hash.
 */
public final class AuditChainHasher {

    private static final String ALGORITHM = "HmacSHA256";
    private static final byte[] EMPTY = new byte[0];
    private static final int IPV4_BITS = 32;
    private static final int IPV6_BITS = 128;

    private final SecretKeySpec keySpec;
    private final ObjectMapper objectMapper;

    public AuditChainHasher(byte[] key, ObjectMapper objectMapper) {
        if (key == null || key.length < 32) {
            throw new IllegalArgumentException("HMAC key must be at least 32 bytes");
        }
        this.keySpec = new SecretKeySpec(key.clone(), ALGORITHM);
        this.objectMapper = objectMapper;
    }

    public byte[] hash(AuditLogEntity row, byte[] previousHash) {
        var canonical = canonicalize(row, row.getIpAddress());
        return mac(canonical, previousHash);
    }

    /**
     * Whether {@code row} carries the hash of what it holds, chained to {@code previousHash}.
     * {@code ip_address} is {@code inet}, which does not keep the text it was given: before
     * {@link AuditIpAddress} a row was hashed over the text the request carried, and an IPv6
     * client connected directly arrived as {@code 0:0:0:0:0:0:0:1} where PostgreSQL returns
     * {@code ::1}. Such a row is intact, so one that does not match as read is compared once more
     * with its address in that spelling; every other field still has to match as stored. Rows are
     * never rewritten, so this stays for as long as they are kept. {@code inet} also holds a
     * netmask, which the address is read without: a row that has one never verifies.
     */
    public boolean verifies(AuditLogEntity row, byte[] previousHash) {
        if (holdsNetmask(row)) {
            return false;
        }
        var stored = row.getCurrentHash();
        if (equalHashes(hash(row, previousHash), stored)) {
            return true;
        }
        var earlier = AuditIpAddress.uncompressed(row.getIpAddress());
        return earlier != null && equalHashes(mac(canonicalize(row, earlier), previousHash), stored);
    }

    /**
     * The canonical form has an address and no netmask, so the hash cannot tell {@code 10.0.0.1/8}
     * from {@code 10.0.0.1}. {@code record} writes no netmask, and a row written with one before
     * it refused them never matched its hash, so no row that verifies has one.
     */
    private static boolean holdsNetmask(AuditLogEntity row) {
        var length = row.getIpMaskLength();
        if (length == null) {
            return false;
        }
        var address = row.getIpAddress();
        return address == null || length != (address.indexOf(':') < 0 ? IPV4_BITS : IPV6_BITS);
    }

    private byte[] canonicalize(AuditLogEntity row, String ipAddress) {
        var out = new ByteArrayOutputStream(256);
        writeField(out, row.getId() == null ? null : row.getId().toString());
        writeField(out, row.getOrganizationId() == null ? null : row.getOrganizationId().toString());
        writeField(out, row.getActorId() == null ? null : row.getActorId().toString());
        writeField(out, row.getAction());
        writeField(out, row.getResourceType());
        writeField(out, row.getResourceId() == null ? null : row.getResourceId().toString());
        writeField(out, canonicalJson(row.getMetadata()));
        writeField(out, ipAddress);
        writeField(out, row.getUserAgent());
        writeField(out, row.getCreatedAt() == null
                ? null
                : DateTimeFormatter.ISO_INSTANT.format(row.getCreatedAt()));
        return out.toByteArray();
    }

    private byte[] mac(byte[] canonical, byte[] previousHash) {
        try {
            var mac = Mac.getInstance(ALGORITHM);
            mac.init(keySpec);
            mac.update(canonical);
            mac.update(previousHash == null ? EMPTY : previousHash);
            return mac.doFinal();
        } catch (java.security.GeneralSecurityException ex) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", ex);
        }
    }

    private String canonicalJson(String storedMetadataJson) {
        if (storedMetadataJson == null || storedMetadataJson.isBlank()) {
            return "{}";
        }
        Object parsed = objectMapper.readValue(storedMetadataJson, Object.class);
        return objectMapper.writeValueAsString(normalise(parsed));
    }

    private static Object normalise(Object value) {
        if (value instanceof Map<?, ?> map) {
            var sorted = new TreeMap<String, Object>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                sorted.put(String.valueOf(entry.getKey()), normalise(entry.getValue()));
            }
            return sorted;
        }
        if (value instanceof List<?> list) {
            var copy = new ArrayList<Object>(list.size());
            for (Object element : list) {
                copy.add(normalise(element));
            }
            return copy;
        }
        return value;
    }

    private static void writeField(ByteArrayOutputStream out, String value) {
        if (value == null) {
            out.writeBytes(ByteBuffer.allocate(4).putInt(-1).array());
            return;
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.writeBytes(ByteBuffer.allocate(4).putInt(bytes.length).array());
        out.writeBytes(bytes);
    }

    static boolean equalHashes(byte[] a, byte[] b) {
        return Arrays.equals(a, b);
    }
}
