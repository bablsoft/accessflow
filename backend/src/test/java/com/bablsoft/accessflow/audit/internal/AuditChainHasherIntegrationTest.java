package com.bablsoft.accessflow.audit.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.internal.persistence.entity.AuditLogEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;

import java.sql.Timestamp;
import java.sql.Types;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Holds the verifier to rows as PostgreSQL keeps them, for the rows {@code record} wrote before it
 * spelled addresses the way PostgreSQL prints them: hashed over the text the request carried,
 * stored as whatever PostgreSQL made of it.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class AuditChainHasherIntegrationTest {

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired AuditLogService auditLogService;
    @Autowired AuditChainHasher hasher;
    @Autowired OrganizationRepository organizationRepository;

    private UUID organizationId;

    @BeforeEach
    void anOrganizationOfItsOwn() {
        var org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Earlier rows " + org.getId());
        org.setSlug("earlier-rows-" + org.getId());
        organizationRepository.save(org);
        organizationId = org.getId();
    }

    // An IPv6 client connected directly arrived as java.net prints it: all eight groups, no "::".
    @Test
    void rowsHashedAsAnIpv6PeerArrivedVerify() {
        recordAsBefore("0:0:0:0:0:0:0:1");
        record("10.0.0.1");
        recordAsBefore("2001:db8:0:0:0:0:0:1");
        recordAsBefore("fd00:0:0:1:0:0:0:9");
        recordAsBefore("0:0:0:0:0:0:0:0");
        record("2001:db8::1");

        assertThat(storedAddresses())
                .containsExactly("::1", "10.0.0.1", "2001:db8::1", "fd00:0:0:1::9", "::", "2001:db8::1");
        var result = auditLogService.verify(organizationId, null, null);
        assertThat(result.firstBadReason()).isNull();
        assertThat(result.ok()).isTrue();
        assertThat(result.rowsChecked()).isEqualTo(6);
    }

    @Test
    void aRowFromAnIpv6PeerWhoseAddressWasChangedIsStillReported() {
        record("10.0.0.1");
        var changed = recordAsBefore("2001:db8:0:0:0:0:0:1");
        record("10.0.0.1");
        jdbcTemplate.update("UPDATE audit_log SET ip_address = '2001:db8::2'::inet WHERE id = ?", changed);

        var result = auditLogService.verify(organizationId, null, null);

        assertThat(result.ok()).isFalse();
        assertThat(result.firstBadRowId()).isEqualTo(changed);
        assertThat(result.firstBadReason()).isEqualTo("current_hash_mismatch");
        assertThat(result.rowsChecked()).isEqualTo(1);
    }

    @Test
    void aRowFromAnIpv6PeerWithAnotherFieldChangedIsStillReported() {
        var changed = recordAsBefore("0:0:0:0:0:0:0:1");
        record("10.0.0.1");
        jdbcTemplate.update("UPDATE audit_log SET user_agent = 'someone-else/1' WHERE id = ?", changed);

        var result = auditLogService.verify(organizationId, null, null);

        assertThat(result.ok()).isFalse();
        assertThat(result.firstBadRowId()).isEqualTo(changed);
        assertThat(result.firstBadReason()).isEqualTo("current_hash_mismatch");
        assertThat(result.rowsChecked()).isZero();
    }

    // The second comparison never runs without an address in the earlier spelling to compare with.
    @ParameterizedTest
    @ValueSource(strings = {"10.0.0.1", "1:2:3:4:5:6:7:8", "::1"})
    void aRowWrittenWithoutAnAddressIsReportedOnceItHasOne(String address) {
        var changed = auditLogService.record(new AuditEntry(AuditAction.USER_LOGIN, AuditResourceType.USER,
                null, organizationId, null, Map.of(), null, "ua/1"));
        record("10.0.0.1");
        jdbcTemplate.update("UPDATE audit_log SET ip_address = ?::inet WHERE id = ?", address, changed);

        var result = auditLogService.verify(organizationId, null, null);

        assertThat(result.firstBadRowId()).isEqualTo(changed);
        assertThat(result.firstBadReason()).isEqualTo("current_hash_mismatch");
        assertThat(result.rowsChecked()).isZero();
    }

    // A forwarded value could be spelled without end; only the one spelling the backend itself
    // produced is tried, and a row hashed over anything else is reported as it always was.
    @ParameterizedTest
    @ValueSource(strings = {"2001:DB8::1", "2001:0db8:0:0:0:0:0:1", "2001:db8::0:1", "::ffff:203.0.113.5/128",
            "203.0.113.5/32", "010.001.002.003"})
    void aRowHashedWithAnyOtherSpellingIsStillReported(String requestText) {
        var row = recordAsBefore(requestText);

        var result = auditLogService.verify(organizationId, null, null);

        assertThat(result.firstBadRowId()).isEqualTo(row);
        assertThat(result.firstBadReason()).isEqualTo("current_hash_mismatch");
    }

    private void record(String ipAddress) {
        auditLogService.record(new AuditEntry(AuditAction.USER_LOGIN, AuditResourceType.USER, null,
                organizationId, null, Map.of(), ipAddress, "ua/1"));
    }

    /**
     * The row {@code record} wrote before it spelled addresses PostgreSQL's way: the HMAC covers
     * {@code requestText}, and the column holds what PostgreSQL read it as.
     */
    private UUID recordAsBefore(String requestText) {
        var row = new AuditLogEntity();
        row.setId(UUID.randomUUID());
        row.setOrganizationId(organizationId);
        row.setAction(AuditAction.USER_LOGIN.name());
        row.setResourceType(AuditResourceType.USER.dbValue());
        row.setMetadata("{}");
        row.setIpAddress(requestText);
        row.setUserAgent("ua/1");
        row.setCreatedAt(jdbcTemplate.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant());
        row.setPreviousHash(jdbcTemplate.query(
                "SELECT current_hash FROM audit_log WHERE organization_id = ? "
                        + "ORDER BY created_at DESC, id DESC LIMIT 1",
                (ResultSetExtractor<byte[]>) rs -> rs.next() ? rs.getBytes(1) : null, organizationId));
        row.setCurrentHash(hasher.hash(row, row.getPreviousHash()));

        jdbcTemplate.update(
                "INSERT INTO audit_log (id, organization_id, action, resource_type, metadata, ip_address, "
                        + "user_agent, created_at, previous_hash, current_hash) "
                        + "VALUES (?, ?, ?, ?, ?::jsonb, ?::inet, ?, ?, ?, ?)",
                ps -> {
                    ps.setObject(1, row.getId());
                    ps.setObject(2, row.getOrganizationId());
                    ps.setString(3, row.getAction());
                    ps.setString(4, row.getResourceType());
                    ps.setString(5, row.getMetadata());
                    ps.setString(6, row.getIpAddress());
                    ps.setString(7, row.getUserAgent());
                    ps.setTimestamp(8, Timestamp.from(row.getCreatedAt()));
                    if (row.getPreviousHash() == null) {
                        ps.setNull(9, Types.BINARY);
                    } else {
                        ps.setBytes(9, row.getPreviousHash());
                    }
                    ps.setBytes(10, row.getCurrentHash());
                });
        return row.getId();
    }

    private List<String> storedAddresses() {
        return jdbcTemplate.queryForList(
                "SELECT host(ip_address) FROM audit_log WHERE organization_id = ? ORDER BY created_at, id",
                String.class, organizationId);
    }
}
