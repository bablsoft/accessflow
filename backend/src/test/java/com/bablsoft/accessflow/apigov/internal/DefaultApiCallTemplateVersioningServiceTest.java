package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiCallTemplateChangeType;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVersionNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVisibility;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiCallTemplateEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiCallTemplateVersionEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiCallTemplateRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiCallTemplateVersionRepository;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultApiCallTemplateVersioningServiceTest {

    @Mock ApiCallTemplateVersionRepository versionRepository;
    @Mock ApiCallTemplateRepository templateRepository;
    @Mock UserQueryService userQueryService;

    private final UUID orgId = UUID.randomUUID();
    private final UUID owner = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();

    private DefaultApiCallTemplateVersioningService service;
    private ApiCallTemplateEntity template;

    @BeforeEach
    void setUp() {
        service = new DefaultApiCallTemplateVersioningService(versionRepository, templateRepository,
                userQueryService, new ApiCallTemplateMapper(JsonMapper.builder().build()));
        template = ApiCallTemplateFixtures.template(orgId, owner, ApiCallTemplateVisibility.TEAM);
    }

    private void latest(ApiCallTemplateVersionEntity version) {
        when(versionRepository.findTopByTemplateIdOrderByVersionNumberDesc(template.getId()))
                .thenReturn(Optional.ofNullable(version));
    }

    private ApiCallTemplateVersionEntity saved() {
        var captor = ArgumentCaptor.forClass(ApiCallTemplateVersionEntity.class);
        verify(versionRepository).save(captor.capture());
        return captor.getValue();
    }

    private UserView user(UUID id, String name) {
        var user = mock(UserView.class);
        when(user.displayName()).thenReturn(name);
        lenient().when(user.id()).thenReturn(id);
        return user;
    }

    @Test
    void theFirstSnapshotIsVersionOneWithTheTemplatesContent() {
        latest(null);

        assertThat(service.recordSnapshot(template, owner, ApiCallTemplateChangeType.CREATED)).isEqualTo(1);

        var version = saved();
        assertThat(version.getId()).isNotNull();
        assertThat(version.getTemplateId()).isEqualTo(template.getId());
        assertThat(version.getOrganizationId()).isEqualTo(orgId);
        assertThat(version.getVersionNumber()).isEqualTo(1);
        assertThat(version.getChangeType()).isEqualTo(ApiCallTemplateChangeType.CREATED);
        assertThat(version.getAuthorId()).isEqualTo(owner);
        assertThat(version.getRequestHeaders()).isEqualTo(template.getRequestHeaders());
    }

    @Test
    void anUnchangedUpdateRecordsNothingAndReportsTheLatestNumber() {
        latest(ApiCallTemplateFixtures.version(template, 4));

        assertThat(service.recordSnapshot(template, owner, ApiCallTemplateChangeType.UPDATED)).isEqualTo(4);

        verify(versionRepository, never()).save(any());
    }

    @Test
    void aChangedUpdateRecordsTheNextNumber() {
        latest(ApiCallTemplateFixtures.version(template, 4));
        template.setVerb("POST");

        assertThat(service.recordSnapshot(template, owner, ApiCallTemplateChangeType.UPDATED)).isEqualTo(5);

        assertThat(saved().getVerb()).isEqualTo("POST");
    }

    @Test
    void anUpdateWithoutAnyHistoryStillRecords() {
        latest(null);
        assertThat(service.recordSnapshot(template, owner, ApiCallTemplateChangeType.UPDATED)).isEqualTo(1);
        verify(versionRepository).save(any());
    }

    @ParameterizedTest
    @EnumSource(value = ApiCallTemplateChangeType.class, names = {"CREATED", "RESTORED"})
    void createdAndRestoredRecordEvenWhenNothingChanged(ApiCallTemplateChangeType changeType) {
        latest(ApiCallTemplateFixtures.version(template, 4));

        assertThat(service.recordSnapshot(template, owner, changeType)).isEqualTo(5);

        assertThat(saved().getChangeType()).isEqualTo(changeType);
    }

    @Test
    void listVersionsMapsThePageAndResolvesAuthors() {
        when(templateRepository.findById(template.getId())).thenReturn(Optional.of(template));
        var mine = ApiCallTemplateFixtures.version(template, 2);
        var gone = ApiCallTemplateFixtures.version(template, 1);
        gone.setAuthorId(other);
        var pageable = org.springframework.data.domain.PageRequest.of(1, 2);
        when(versionRepository.findByTemplateIdOrderByVersionNumberDesc(template.getId(), pageable))
                .thenReturn(new PageImpl<>(List.of(mine, gone), pageable, 4));
        var ada = user(owner, "Ada");
        when(userQueryService.findByIds(Set.of(owner, other))).thenReturn(List.of(ada));

        var page = service.listVersions(template.getId(), orgId, other, PageRequest.of(1, 2));

        assertThat(page.content()).extracting(v -> v.versionNumber()).containsExactly(2, 1);
        assertThat(page.content()).extracting(v -> v.authorDisplayName()).containsExactly("Ada", null);
        assertThat(page.page()).isEqualTo(1);
        assertThat(page.size()).isEqualTo(2);
        assertThat(page.totalElements()).isEqualTo(4);
        assertThat(page.totalPages()).isEqualTo(2);
    }

    @Test
    void aTeamSnapshotOfANowPrivateTemplateIsHiddenFromOthers() {
        template.setVisibility(ApiCallTemplateVisibility.PRIVATE);
        when(templateRepository.findById(template.getId())).thenReturn(Optional.of(template));

        assertThatThrownBy(() -> service.listVersions(template.getId(), orgId, other, PageRequest.of(0, 20)))
                .isInstanceOf(ApiCallTemplateNotFoundException.class);
        assertThatThrownBy(() -> service.getVersion(template.getId(), UUID.randomUUID(), orgId, other))
                .isInstanceOf(ApiCallTemplateNotFoundException.class);
        verifyNoInteractions(versionRepository);
    }

    @Test
    void getVersionReturnsTheSnapshotOrFails() {
        when(templateRepository.findById(template.getId())).thenReturn(Optional.of(template));
        var version = ApiCallTemplateFixtures.version(template, 1);
        when(versionRepository.findByTemplateIdAndId(template.getId(), version.getId()))
                .thenReturn(Optional.of(version));
        var ada = user(owner, "Ada");
        when(userQueryService.findById(owner)).thenReturn(Optional.of(ada));

        assertThat(service.getVersion(template.getId(), version.getId(), orgId, other).authorDisplayName())
                .isEqualTo("Ada");

        var unknown = UUID.randomUUID();
        when(versionRepository.findByTemplateIdAndId(template.getId(), unknown)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getVersion(template.getId(), unknown, orgId, owner))
                .isInstanceOf(ApiCallTemplateVersionNotFoundException.class);
    }
}
