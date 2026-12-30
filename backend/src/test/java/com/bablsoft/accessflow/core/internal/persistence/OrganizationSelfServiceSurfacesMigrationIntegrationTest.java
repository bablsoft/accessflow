package com.bablsoft.accessflow.core.internal.persistence;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.OrganizationSetupLookupService;
import com.bablsoft.accessflow.core.api.OrganizationSurfaces;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V235 must leave every organization offering both self-service surfaces, exactly as before the
 * flags existed. A row written the way a pre-V235 release wrote it — naming none of the new
 * columns, so they take their column DEFAULT — has to read back as offering both, through the same
 * lookup the auth payload uses.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class OrganizationSelfServiceSurfacesMigrationIntegrationTest {

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired OrganizationSetupLookupService organizationSetupLookupService;

    private final List<UUID> seeded = new ArrayList<>();

    @AfterEach
    void cleanup() {
        seeded.forEach(id -> jdbcTemplate.update("DELETE FROM organizations WHERE id = ?", id));
        seeded.clear();
    }

    @Test
    void anOrganizationWrittenWithoutTheNewColumnsOffersBothSurfaces() {
        var id = seedOrganization("pre-v235");

        var flags = jdbcTemplate.queryForObject(
                "SELECT offers_access_requests, offers_erasure_requests FROM organizations WHERE id = ?",
                (rs, rowNum) -> new Boolean[]{rs.getBoolean(1), rs.getBoolean(2)}, id);

        assertThat(flags).containsExactly(true, true);
        assertThat(organizationSetupLookupService.surfaces(id))
                .isEqualTo(new OrganizationSurfaces(false, false, true, true));
    }

    @Test
    void lookupReadsEachFlagIndependently() {
        var id = seedOrganization("switched-off");
        jdbcTemplate.update(
                "UPDATE organizations SET offers_erasure_requests = false, governs_apis = true WHERE id = ?",
                id);

        // One projection query, each column in its own slot — a transposed pair would not pass.
        assertThat(organizationSetupLookupService.surfaces(id))
                .isEqualTo(new OrganizationSurfaces(true, false, true, false));
    }

    @Test
    void lookupReportsFalseForAMissingOrganization() {
        var missing = UUID.randomUUID();

        assertThat(organizationSetupLookupService.surfaces(missing)).isEqualTo(OrganizationSurfaces.NONE);
    }

    private UUID seedOrganization(String prefix) {
        var id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO organizations (id, name, slug) VALUES (?, ?, ?)",
                id, prefix, prefix + "-" + id);
        seeded.add(id);
        return id;
    }
}
