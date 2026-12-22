package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateFilter;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVisibility;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiCallTemplateEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiCallTemplateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The list specification and the name index against real PostgreSQL (#978). */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class ApiCallTemplateRepositoryIntegrationTest {

    @Autowired ApiCallTemplateRepository repository;
    @Autowired JdbcTemplate jdbcTemplate;

    private UUID org;
    private UUID owner;
    private UUID colleague;

    @BeforeEach
    void setUp() {
        org = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO organizations (id, name, slug) VALUES (?, ?, ?)", org, "templates",
                "templates-" + org);
        owner = user();
        colleague = user();
    }

    private UUID user() {
        var id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO users (id, organization_id, email, role) "
                + "VALUES (?, ?, ?, 'ANALYST'::user_role_type)", id, org, id + "@example.com");
        return id;
    }

    private void save(UUID ownerId, String name, String description, ApiCallTemplateVisibility visibility,
                      String... tags) {
        repository.saveAndFlush(template(ownerId, name, description, visibility, tags));
    }

    private ApiCallTemplateEntity template(UUID ownerId, String name, String description,
                                           ApiCallTemplateVisibility visibility, String... tags) {
        var e = new ApiCallTemplateEntity();
        e.setId(UUID.randomUUID());
        e.setOrganizationId(org);
        e.setOwnerId(ownerId);
        e.setName(name);
        e.setDescription(description);
        e.setVisibility(visibility);
        e.setTags(tags);
        e.setVerb("GET");
        e.setRequestPath("/orders");
        return e;
    }

    private List<String> names(String tag, String search) {
        return repository.findAll(ApiCallTemplateSpecifications.forList(org, owner,
                        new ApiCallTemplateFilter(null, tag, null, search))).stream()
                .map(ApiCallTemplateEntity::getName).toList();
    }

    @Test
    void theTagFilterReturnsOnlyTemplatesCarryingTheTag() {
        save(owner, "both", null, ApiCallTemplateVisibility.PRIVATE, "weekly", "finance");
        save(owner, "other", null, ApiCallTemplateVisibility.PRIVATE, "weekly");
        save(owner, "none", null, ApiCallTemplateVisibility.PRIVATE);

        assertThat(names("finance", null)).containsExactly("both");
        assertThat(names("weekly", null)).containsExactlyInAnyOrder("both", "other");
        assertThat(names("Finance", null)).isEmpty();
        assertThat(names("fin", null)).isEmpty();
    }

    @Test
    void onlyOwnAndTeamTemplatesOfTheOrganizationAreListed() {
        save(owner, "mine", null, ApiCallTemplateVisibility.PRIVATE);
        save(colleague, "shared", null, ApiCallTemplateVisibility.TEAM);
        save(colleague, "secret", null, ApiCallTemplateVisibility.PRIVATE);

        assertThat(names(null, null)).containsExactlyInAnyOrder("mine", "shared");
        assertThat(repository.findAll(ApiCallTemplateSpecifications.forList(UUID.randomUUID(), owner, null)))
                .isEmpty();
    }

    @Test
    void searchMatchesNameOrDescriptionLiterally() {
        save(owner, "Discount 50%", null, ApiCallTemplateVisibility.PRIVATE);
        save(owner, "Discount 500", "Monthly REPORT", ApiCallTemplateVisibility.PRIVATE);

        assertThat(names(null, "discount")).hasSize(2);
        assertThat(names(null, "report")).containsExactly("Discount 500");
        assertThat(names(null, "50%")).containsExactly("Discount 50%");
        assertThat(names(null, "_")).isEmpty();
    }

    @Test
    void theNameIndexIsCaseInsensitivePerOwner() {
        save(owner, "Weekly", null, ApiCallTemplateVisibility.PRIVATE);
        save(colleague, "WEEKLY", null, ApiCallTemplateVisibility.PRIVATE);

        // The service matches on this index name to tell a name conflict from any other violation.
        assertThatThrownBy(() -> repository.saveAndFlush(
                template(owner, "wEEKLY", null, ApiCallTemplateVisibility.PRIVATE)))
                .isInstanceOf(DataIntegrityViolationException.class)
                .rootCause().hasMessageContaining("uq_api_call_templates_org_owner_name_ci");
    }
}
