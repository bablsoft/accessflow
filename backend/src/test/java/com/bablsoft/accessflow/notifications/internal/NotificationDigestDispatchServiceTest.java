package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.core.api.LocalizationConfigService;
import com.bablsoft.accessflow.core.api.LocalizationConfigView;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.notifications.api.NotificationCategory;
import com.bablsoft.accessflow.notifications.api.NotificationChannelType;
import com.bablsoft.accessflow.notifications.api.NotificationDeliveryException;
import com.bablsoft.accessflow.notifications.internal.NotificationDigestDispatchService.Group;
import com.bablsoft.accessflow.notifications.internal.NotificationDigestDispatchService.Line;
import com.bablsoft.accessflow.notifications.internal.codec.ChannelConfigCodec;
import com.bablsoft.accessflow.notifications.internal.codec.EmailChannelConfig;
import com.bablsoft.accessflow.notifications.internal.config.NotificationsProperties;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.NotificationChannelEntity;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.NotificationDigestItemEntity;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.NotificationChannelRepository;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.NotificationDigestItemRepository;
import com.bablsoft.accessflow.notifications.internal.strategy.EmailNotificationStrategy;
import jakarta.mail.MessagingException;
import jakarta.mail.SendFailedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.support.ReloadableResourceBundleMessageSource;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailSendException;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;

import java.net.SocketTimeoutException;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.bablsoft.accessflow.notifications.internal.NotificationPreferenceFixtures.NOON;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NotificationDigestDispatchServiceTest {

    private static final EmailChannelConfig SYSTEM = config("system.example.com");

    @Mock NotificationDigestItemRepository repository;
    @Mock UserQueryService userQueryService;
    @Mock NotificationChannelRepository channelRepository;
    @Mock ChannelConfigCodec codec;
    @Mock SystemEmailFallback systemEmailFallback;
    @Mock LocalizationConfigService localizationConfigService;
    @Mock EmailNotificationStrategy emailStrategy;
    @Mock SpringTemplateEngine templateEngine;

    private final UUID organizationId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private NotificationDigestDispatchService service;

    @BeforeEach
    void setUp() {
        service = service("https://app.example.test");
        lenient().when(templateEngine.process(eq("email/notification-digest"), any())).thenReturn("<html/>");
        lenient().when(systemEmailFallback.resolveConfig(organizationId)).thenReturn(Optional.of(SYSTEM));
        language("en");
        user(true);
    }

    @Test
    void nothingDueIsNothingSent() {
        when(repository.findDueForUpdate(userId, NOON)).thenReturn(List.of());

        assertThat(service.flush(userId, NOON, Set.of())).isFalse();

        verifyNoInteractions(emailStrategy);
        verify(repository, never()).deleteAllByIdInBatch(any());
    }

    @Test
    void sendsOneEmailToTheUserAndThenDeletesWhatItContained() {
        var items = due(item(NotificationCategory.MY_REQUESTS, "a"), item(NotificationCategory.MY_REQUESTS, "b"));

        assertThat(service.flush(userId, NOON, Set.of())).isTrue();

        var order = inOrder(emailStrategy, repository);
        order.verify(emailStrategy).sendDigest(SYSTEM,
                new RecipientView(userId, "alice@example.com", "Alice"),
                "[AccessFlow] Your notification summary (2)", "<html/>");
        order.verify(repository).deleteAllByIdInBatch(ids(items));
    }

    @Test
    void groupsTheItemsByCategoryAndKeepsTheirOrder() {
        due(item(NotificationCategory.OPERATIONAL_ALERTS, "drift"), item(NotificationCategory.MY_REQUESTS, "first"),
                item(NotificationCategory.MY_REQUESTS, "second"));

        service.flush(userId, NOON, Set.of());

        var context = rendered();
        assertThat(context.getVariable("groups")).isEqualTo(List.of(
                new Group("My requests", List.of(new Line("first", "https://app.example.test/first"),
                        new Line("second", "https://app.example.test/second"))),
                new Group("Operational alerts", List.of(new Line("drift", "https://app.example.test/drift")))));
        assertThat(context.getVariable("moreCount")).isEqualTo(0);
        assertThat(context.getVariable("appUrl")).isEqualTo("https://app.example.test/dashboard");
    }

    @ParameterizedTest
    @EnumSource(NotificationCategory.class)
    void everyCategoryHasAHeading(NotificationCategory category) {
        due(item(category, "a"));

        service.flush(userId, NOON, Set.of());

        assertThat(groups(rendered())).singleElement()
                .satisfies(group -> assertThat(group.heading()).isNotBlank());
    }

    @Test
    void listsAtMostAHundredLinesButCountsAndDeletesThemAll() {
        var items = due(IntStream.range(0, 103)
                .mapToObj(i -> item(NotificationCategory.MY_REQUESTS, "n" + i))
                .toArray(NotificationDigestItemEntity[]::new));

        service.flush(userId, NOON, Set.of());

        var context = rendered();
        assertThat(groups(context)).singleElement()
                .satisfies(group -> assertThat(group.lines()).hasSize(100));
        assertThat(context.getVariable("moreCount")).isEqualTo(3);
        verify(emailStrategy).sendDigest(any(), any(), eq("[AccessFlow] Your notification summary (103)"), any());
        verify(repository).deleteAllByIdInBatch(ids(items));
    }

    @Test
    void isWrittenInTheOrganizationsLanguage() {
        service = service("https://app.example.test/");
        language("de");
        due(item(NotificationCategory.MY_REQUESTS, "a"));

        service.flush(userId, NOON, Set.of());

        verify(emailStrategy).sendDigest(any(), any(),
                eq("[AccessFlow] Ihre Benachrichtigungsübersicht (1)"), any());
        var context = rendered();
        assertThat(context.getLocale().getLanguage()).isEqualTo("de");
        assertThat(groups(context)).extracting(Group::heading).containsExactly("Meine Anfragen");
        assertThat(context.getVariable("appUrl")).isEqualTo("https://app.example.test/dashboard");
    }

    @Test
    void prefersTheOldestEmailChannelOverTheSystemServer() {
        var webhook = channel(NotificationChannelType.WEBHOOK, NOON.minusSeconds(30), "webhook");
        var newer = channel(NotificationChannelType.EMAIL, NOON.minusSeconds(10), "newer");
        var older = channel(NotificationChannelType.EMAIL, NOON.minusSeconds(20), "older");
        when(channelRepository.findAllByOrganizationIdAndActiveTrue(organizationId))
                .thenReturn(List.of(webhook, newer, older));
        var channelConfig = config("channel.example.com");
        when(codec.decodeEmail("older")).thenReturn(channelConfig);
        due(item(NotificationCategory.MY_REQUESTS, "a"));

        service.flush(userId, NOON, Set.of());

        verify(emailStrategy).sendDigest(eq(channelConfig), any(), any(), any());
        verifyNoInteractions(systemEmailFallback);
    }

    @Test
    void withoutAMailServerTheItemsStay() {
        when(systemEmailFallback.resolveConfig(organizationId)).thenReturn(Optional.empty());
        due(item(NotificationCategory.MY_REQUESTS, "a"));

        assertThat(service.flush(userId, NOON, Set.of())).isFalse();

        verifyNoInteractions(emailStrategy);
        verify(repository, never()).deleteAllByIdInBatch(any());
    }

    @Test
    void theItemsOfAnInactiveOrMissingUserAreDropped() {
        user(false);
        var items = due(item(NotificationCategory.MY_REQUESTS, "a"));

        assertThat(service.flush(userId, NOON, Set.of())).isFalse();
        when(userQueryService.findById(userId)).thenReturn(Optional.empty());
        assertThat(service.flush(userId, NOON, Set.of())).isFalse();

        verifyNoInteractions(emailStrategy);
        verify(repository, org.mockito.Mockito.times(2)).deleteAllByIdInBatch(ids(items));
    }

    @Test
    void aFailedSendDeletesNothing() {
        due(item(NotificationCategory.MY_REQUESTS, "a"));
        doThrow(new NotificationDeliveryException("down")).when(emailStrategy).sendDigest(any(), any(), any(), any());

        assertThatThrownBy(() -> service.flush(userId, NOON, Set.of())).isInstanceOf(NotificationDeliveryException.class);

        verify(repository, never()).deleteAllByIdInBatch(any());
    }

    @Test
    void anOrganizationWhoseMailServerFailedIsSkipped() {
        due(item(NotificationCategory.MY_REQUESTS, "a"));

        assertThat(service.flush(userId, NOON, Set.of(organizationId))).isFalse();

        verifyNoInteractions(emailStrategy);
        verify(repository, never()).deleteAllByIdInBatch(any());
    }

    static Stream<Exception> mailServerFailures() {
        return Stream.of(new MailAuthenticationException("refused"),
                new MailSendException("Mail server connection failed", new MessagingException("no route")),
                new MailSendException(Map.of("message",
                        new MessagingException("read", new SocketTimeoutException("timed out")))));
    }

    @ParameterizedTest
    @MethodSource("mailServerFailures")
    void aFailureOfTheMailServerNamesTheOrganization(Exception cause) {
        due(item(NotificationCategory.MY_REQUESTS, "a"));
        doThrow(new NotificationDeliveryException("failed", cause))
                .when(emailStrategy).sendDigest(any(), any(), any(), any());

        assertThatThrownBy(() -> service.flush(userId, NOON, Set.of()))
                .isInstanceOfSatisfying(MailServerUnreachableException.class,
                        ex -> assertThat(ex.organizationId()).isEqualTo(organizationId));
        verify(repository, never()).deleteAllByIdInBatch(any());
    }

    /** Otherwise one bad mailbox would keep the digest from everyone after it. */
    @Test
    void aRefusedMessageIsAFailureOfThisUserOnly() {
        due(item(NotificationCategory.MY_REQUESTS, "a"));
        doThrow(new NotificationDeliveryException("failed", new MailSendException(Map.of("message",
                new SendFailedException("550 no such user")))))
                .when(emailStrategy).sendDigest(any(), any(), any(), any());

        assertThatThrownBy(() -> service.flush(userId, NOON, Set.of()))
                .isInstanceOf(NotificationDeliveryException.class);
    }

    private NotificationDigestDispatchService service(String publicBaseUrl) {
        var messages = new ReloadableResourceBundleMessageSource();
        messages.setBasename("classpath:i18n/messages");
        messages.setDefaultEncoding("UTF-8");
        messages.setFallbackToSystemLocale(false);
        return new NotificationDigestDispatchService(repository, userQueryService, channelRepository, codec,
                systemEmailFallback, localizationConfigService, emailStrategy, templateEngine, messages,
                new NotificationsProperties(URI.create(publicBaseUrl), null, null, null, null));
    }

    private void language(String code) {
        var view = mock(LocalizationConfigView.class);
        lenient().when(view.defaultLanguage()).thenReturn(code);
        lenient().when(localizationConfigService.getOrDefault(organizationId)).thenReturn(view);
    }

    private void user(boolean active) {
        lenient().when(userQueryService.findById(userId)).thenReturn(Optional.of(new UserView(userId,
                "alice@example.com", "Alice", null, organizationId, active, null, null, null, null, false,
                NOON)));
    }

    private List<NotificationDigestItemEntity> due(NotificationDigestItemEntity... items) {
        var list = new ArrayList<>(List.of(items));
        when(repository.findDueForUpdate(userId, NOON)).thenReturn(list);
        return list;
    }

    private Context rendered() {
        var context = ArgumentCaptor.forClass(Context.class);
        verify(templateEngine).process(eq("email/notification-digest"), context.capture());
        return context.getValue();
    }

    @SuppressWarnings("unchecked")
    private static List<Group> groups(Context context) {
        return (List<Group>) context.getVariable("groups");
    }

    private static List<UUID> ids(List<NotificationDigestItemEntity> items) {
        return items.stream().map(NotificationDigestItemEntity::getId).toList();
    }

    private static NotificationDigestItemEntity item(NotificationCategory category, String subject) {
        var item = new NotificationDigestItemEntity();
        item.setId(UUID.randomUUID());
        item.setCategory(category);
        item.setSubject(subject);
        item.setLinkUrl("https://app.example.test/" + subject);
        return item;
    }

    private static NotificationChannelEntity channel(NotificationChannelType type, Instant createdAt,
                                                     String configJson) {
        var channel = new NotificationChannelEntity();
        channel.setChannelType(type);
        channel.setCreatedAt(createdAt);
        channel.setConfigJson(configJson);
        return channel;
    }

    private static EmailChannelConfig config(String host) {
        return new EmailChannelConfig(host, 25, null, null, false, "from@example.com", null);
    }
}
