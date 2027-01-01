package com.bablsoft.accessflow.security.internal;

import com.bablsoft.accessflow.core.api.QuotaExceededException;
import com.bablsoft.accessflow.core.api.QuotaType;
import com.bablsoft.accessflow.core.api.RoleNotFoundException;
import com.bablsoft.accessflow.core.api.SystemSmtpDeliveryException;
import com.bablsoft.accessflow.core.api.SystemSmtpSendingConfig;
import com.bablsoft.accessflow.core.api.SystemSmtpService;
import com.bablsoft.accessflow.core.api.SystemSmtpUnavailableException;
import com.bablsoft.accessflow.core.api.UserGroupNotFoundException;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.security.api.BulkInvitationAction;
import com.bablsoft.accessflow.security.api.BulkInvitationActionResult;
import com.bablsoft.accessflow.security.api.BulkInvitationActionStatus;
import com.bablsoft.accessflow.security.api.BulkInviteCommand;
import com.bablsoft.accessflow.security.api.BulkInviteRow;
import com.bablsoft.accessflow.security.api.BulkInviteRowResult;
import com.bablsoft.accessflow.security.api.BulkInviteRowStatus;
import com.bablsoft.accessflow.security.api.DuplicatePendingInvitationException;
import com.bablsoft.accessflow.security.api.InvitationAlreadyAcceptedException;
import com.bablsoft.accessflow.security.api.InvitationEmailAlreadyMemberException;
import com.bablsoft.accessflow.security.api.InvitationGroupsForbiddenException;
import com.bablsoft.accessflow.security.api.InvitationNotFoundException;
import com.bablsoft.accessflow.security.api.InvitationRevokedException;
import com.bablsoft.accessflow.security.api.InviteUserCommand;
import com.bablsoft.accessflow.security.api.IssuedInvitation;
import com.bablsoft.accessflow.security.api.SystemSmtpNotConfiguredForInviteException;
import com.bablsoft.accessflow.security.api.UserInvitationStatusType;
import com.bablsoft.accessflow.security.api.UserInvitationView;
import com.bablsoft.accessflow.security.internal.web.model.InviteUserRequest;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultBulkUserInvitationServiceTest {

    private static final UUID ORG_ID = UUID.randomUUID();
    private static final UUID ACTOR_ID = UUID.randomUUID();
    private static final UUID ROLE_ID = UUID.randomUUID();
    private static final UUID GROUP_ID = UUID.randomUUID();
    private static final Locale LOCALE = Locale.ENGLISH;
    private static final String UNDELIVERED = "The invitation email could not be delivered";

    private static ValidatorFactory validatorFactory;
    private static Validator validator;

    @Mock InvitationRowExecutor rowExecutor;
    @Mock SystemSmtpService systemSmtpService;

    private final List<UserInvitationView> onInvited = new ArrayList<>();
    private final List<UUID> onChanged = new ArrayList<>();
    private DefaultBulkUserInvitationService service;

    @BeforeAll
    static void openValidator() {
        validatorFactory = Validation.buildDefaultValidatorFactory();
        validator = validatorFactory.getValidator();
    }

    @AfterAll
    static void closeValidator() {
        validatorFactory.close();
    }

    @BeforeEach
    void setUp() {
        var messages = new ResourceBundleMessageSource();
        messages.setBasename("i18n/messages");
        messages.setDefaultEncoding("UTF-8");
        messages.setFallbackToSystemLocale(false);
        service = new DefaultBulkUserInvitationService(rowExecutor, systemSmtpService, validator, messages);
        lenient().when(systemSmtpService.resolveSendingConfig(ORG_ID)).thenReturn(Optional.of(
                new SystemSmtpSendingConfig(ORG_ID, "h", 587, "u", "p", true, "f@x.com", "F")));
        lenient().when(rowExecutor.invite(any(), any(), any())).thenAnswer(call ->
                new IssuedInvitation(view(call.<InviteUserCommand>getArgument(0).email()), "token"));
    }

    @Test
    void everyRowIsInvitedInRequestOrder() {
        var results = invite(row("b@example.com"), row(" a@example.com "));

        assertThat(results).extracting(BulkInviteRowResult::email, BulkInviteRowResult::status,
                        BulkInviteRowResult::errorCode, BulkInviteRowResult::error)
                .containsExactly(tuple("b@example.com", BulkInviteRowStatus.INVITED, null, null),
                        tuple(" a@example.com ", BulkInviteRowStatus.INVITED, null, null));
        assertThat(onInvited).extracting(UserInvitationView::email).containsExactly("b@example.com", "a@example.com");
        assertThat(results).extracting(BulkInviteRowResult::invitationId)
                .containsExactlyElementsOf(onInvited.stream().map(UserInvitationView::id).toList());
        assertThat(sentCommands(2)).extracting(InviteUserCommand::email)
                .containsExactly("b@example.com", "a@example.com");
    }

    @Test
    void aRowReplacesTheRoleAndGroupsOfTheBatchAndAnEmptyListClearsThem() {
        var otherRole = UUID.randomUUID();
        var otherGroup = UUID.randomUUID();

        service.invite(new BulkInviteCommand(ROLE_ID, List.of(GROUP_ID), List.of(
                new BulkInviteRow("a@example.com", null, null, null),
                new BulkInviteRow("b@example.com", "B", otherRole, List.of(otherGroup)),
                new BulkInviteRow("c@example.com", null, null, List.of())), true), ORG_ID, ACTOR_ID, LOCALE, onInvited::add);

        assertThat(sentCommands(3)).containsExactly(
                new InviteUserCommand("a@example.com", null, null, ROLE_ID, List.of(GROUP_ID), true),
                new InviteUserCommand("b@example.com", "B", null, otherRole, List.of(otherGroup), true),
                new InviteUserCommand("c@example.com", null, null, ROLE_ID, List.of(), true));
    }

    @ParameterizedTest
    @MethodSource
    void aRefusedRowIsReportedAndItsNeighboursAreInvited(RuntimeException refusal, BulkInviteRowStatus status,
                                                         String errorCode, String error) {
        refuse("b@example.com", refusal);

        var results = invite(row("a@example.com"), row("b@example.com"), row("c@example.com"));

        assertThat(results).extracting(BulkInviteRowResult::status)
                .containsExactly(BulkInviteRowStatus.INVITED, status, BulkInviteRowStatus.INVITED);
        assertThat(results.get(1)).isEqualTo(
                new BulkInviteRowResult("b@example.com", status, null, errorCode, error));
        assertThat(onInvited).extracting(UserInvitationView::email).containsExactly("a@example.com", "c@example.com");
    }

    static Stream<Arguments> aRefusedRowIsReportedAndItsNeighboursAreInvited() {
        return Stream.of(
                Arguments.of(new InvitationEmailAlreadyMemberException(), BulkInviteRowStatus.ALREADY_MEMBER,
                        "INVITATION_EMAIL_ALREADY_MEMBER",
                        "A user with this email is already a member of your organization"),
                Arguments.of(new DuplicatePendingInvitationException(), BulkInviteRowStatus.ALREADY_INVITED,
                        "DUPLICATE_PENDING_INVITATION", "A pending invitation for this email already exists"),
                Arguments.of(new RoleNotFoundException(ROLE_ID), BulkInviteRowStatus.INVALID,
                        "ROLE_NOT_FOUND", "Role not found"),
                Arguments.of(new UserGroupNotFoundException(GROUP_ID), BulkInviteRowStatus.INVALID,
                        "USER_GROUP_NOT_FOUND", "User group not found"),
                Arguments.of(new QuotaExceededException(QuotaType.USER, ORG_ID, 5, 5), BulkInviteRowStatus.FAILED,
                        "QUOTA_EXCEEDED", "Your organization has reached its limit of 5 users"),
                Arguments.of(new DataIntegrityViolationException("NUL"), BulkInviteRowStatus.FAILED,
                        "INVITATION_NOT_SAVED", "The invitation could not be saved"),
                Arguments.of(new SystemSmtpDeliveryException("refused", null), BulkInviteRowStatus.FAILED,
                        "EMAIL_DELIVERY_FAILED", UNDELIVERED));
    }

    @Test
    void anInvitedPersonIsReportedWithTheInvitation() {
        var invitationId = UUID.randomUUID();
        refuse("a@example.com", new DuplicatePendingInvitationException(invitationId));

        assertThat(invite(row("a@example.com"))).singleElement()
                .extracting(BulkInviteRowResult::invitationId).isEqualTo(invitationId);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  ", "not-an-email", "a@b@example.com"})
    void aBadEmailIsInvalidAndNotTried(String email) {
        assertThat(invite(row(email))).containsExactly(new BulkInviteRowResult(email, BulkInviteRowStatus.INVALID,
                null, "INVALID_EMAIL", "Enter a valid email address of at most 255 characters"));
        verifyNoInteractions(rowExecutor);
    }

    /** One rule for a row and for the single endpoint, the 255 characters included. */
    @Test
    void anEmailIsValidExactlyWhenTheSingleEndpointTakesIt() {
        var longDomain = "@" + "d".repeat(60) + "." + "d".repeat(60) + "." + "d".repeat(60);
        var longest = "a".repeat(60) + longDomain + ".example.com";
        var tooLong = "a".repeat(64) + longDomain + "." + "d".repeat(60) + ".example.com";
        assertThat(tooLong).hasSizeGreaterThan(255);
        for (var email : List.of("a@example.com", "", " ", "nope", "a@", "ü@example.com", longest, tooLong)) {
            var single = validator.validateValue(InviteUserRequest.class, "email", email).isEmpty();
            assertThat(validator.validate(new InvitationEmail(email)).isEmpty()).as(email).isEqualTo(single);
        }
        assertThat(validator.validate(new InvitationEmail(tooLong))).isNotEmpty();
    }

    @Test
    void aRepeatedEmailIsInvalidInAnyLetterCaseWhateverBecameOfTheFirst() {
        refuse("a@example.com", new RoleNotFoundException(ROLE_ID));

        var results = invite(row("a@example.com"), row(" A@Example.com"));

        assertThat(results).extracting(BulkInviteRowResult::errorCode)
                .containsExactly("ROLE_NOT_FOUND", "DUPLICATE_IN_REQUEST");
        assertThat(results.get(1).status()).isEqualTo(BulkInviteRowStatus.INVALID);
        verify(rowExecutor, times(1)).invite(any(), any(), any());
    }

    @ParameterizedTest
    @MethodSource("outages")
    void noEmailIsTriedOnceTheMailServerIsUnavailable(RuntimeException outage) {
        refuse("b@example.com", outage);

        var results = invite(row("a@example.com"), row("b@example.com"), row("nope"), row("c@example.com"),
                row("C@example.com"));

        assertThat(results).extracting(BulkInviteRowResult::errorCode).containsExactly(null,
                "EMAIL_DELIVERY_FAILED", "INVALID_EMAIL", "EMAIL_DELIVERY_FAILED", "DUPLICATE_IN_REQUEST");
        assertThat(results.get(3)).isEqualTo(new BulkInviteRowResult("c@example.com",
                BulkInviteRowStatus.FAILED, null, "EMAIL_DELIVERY_FAILED", UNDELIVERED));
        assertThat(sentCommands(2)).extracting(InviteUserCommand::email)
                .containsExactly("a@example.com", "b@example.com");
    }

    static Stream<RuntimeException> outages() {
        return Stream.of(new SystemSmtpUnavailableException("down", null),
                new SystemSmtpNotConfiguredForInviteException());
    }

    @Test
    void anUnexpectedErrorIsNotHiddenAndTheRowsBeforeItWereReported() {
        refuse("b@example.com", new IllegalStateException("bug"));

        assertThatThrownBy(() -> invite(row("a@example.com"), row("b@example.com")))
                .isInstanceOf(IllegalStateException.class);
        assertThat(onInvited).extracting(UserInvitationView::email).containsExactly("a@example.com");

        var done = UUID.randomUUID();
        var broken = UUID.randomUUID();
        lenient().doThrow(new IllegalStateException("bug")).when(rowExecutor).revoke(broken, ORG_ID);
        assertThatThrownBy(() -> apply(BulkInvitationAction.REVOKE, done, broken))
                .isInstanceOf(IllegalStateException.class);
        assertThat(onChanged).containsExactly(done);
    }

    @Test
    void withoutSmtpNoRowIsTried() {
        when(systemSmtpService.resolveSendingConfig(ORG_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> invite(row("a@example.com")))
                .isInstanceOf(SystemSmtpNotConfiguredForInviteException.class);
        assertThatThrownBy(() -> apply(BulkInvitationAction.RESEND, UUID.randomUUID()))
                .isInstanceOf(SystemSmtpNotConfiguredForInviteException.class);
        verifyNoInteractions(rowExecutor);
    }

    @Test
    void aGroupAnywhereNeedsThePermissionBeforeAnyRowIsTried() {
        var inBatch = new BulkInviteCommand(ROLE_ID, List.of(GROUP_ID),
                List.of(new BulkInviteRow("a@example.com", null, null, List.of())), false);
        var inLastRow = new BulkInviteCommand(ROLE_ID, null, List.of(row("a@example.com"),
                new BulkInviteRow("b@example.com", null, null, List.of(GROUP_ID))), false);

        for (var command : List.of(inBatch, inLastRow)) {
            assertThatThrownBy(() -> service.invite(command, ORG_ID, ACTOR_ID, LOCALE, onInvited::add))
                    .isInstanceOf(InvitationGroupsForbiddenException.class);
        }
        verifyNoInteractions(rowExecutor);
    }

    @Test
    void withoutGroupsThePermissionIsNotNeeded() {
        var command = new BulkInviteCommand(ROLE_ID, List.of(), List.of(row("a@example.com"),
                new BulkInviteRow("b@example.com", null, null, List.of())), false);

        assertThat(service.invite(command, ORG_ID, ACTOR_ID, LOCALE, onInvited::add))
                .extracting(BulkInviteRowResult::status).containsOnly(BulkInviteRowStatus.INVITED);
    }

    @Test
    void messagesAreInTheGivenLocale() {
        var results = service.invite(new BulkInviteCommand(ROLE_ID, null, List.of(row("nope")), false),
                ORG_ID, ACTOR_ID, Locale.GERMAN, onInvited::add);

        assertThat(results.getFirst().error()).startsWith("Geben Sie");
    }

    @Test
    void resendAndRevokeHandleEachIdOnceInOrder() {
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();

        assertThat(apply(BulkInvitationAction.RESEND, second, first, second)).containsExactly(
                BulkInvitationActionResult.success(second), BulkInvitationActionResult.success(first));
        verify(rowExecutor).resend(second, ORG_ID, ACTOR_ID);
        verify(rowExecutor).resend(first, ORG_ID, ACTOR_ID);

        assertThat(apply(BulkInvitationAction.REVOKE, first)).containsExactly(
                BulkInvitationActionResult.success(first));
        verify(rowExecutor).revoke(first, ORG_ID);
        verifyNoMoreInteractions(rowExecutor);
    }

    @Test
    void aRevocationNeedsNoSmtp() {
        lenient().when(systemSmtpService.resolveSendingConfig(ORG_ID)).thenReturn(Optional.empty());

        assertThat(apply(BulkInvitationAction.REVOKE, UUID.randomUUID()))
                .extracting(BulkInvitationActionResult::status)
                .containsExactly(BulkInvitationActionStatus.SUCCESS);
    }

    @ParameterizedTest
    @MethodSource
    void aRefusedIdIsReportedAndItsNeighboursAreHandled(RuntimeException refusal,
                                                        BulkInvitationActionStatus status, String errorCode,
                                                        String error) {
        var refused = UUID.randomUUID();
        lenient().doThrow(refusal).when(rowExecutor).resend(refused, ORG_ID, ACTOR_ID);

        var results = apply(BulkInvitationAction.RESEND, UUID.randomUUID(), refused, UUID.randomUUID());

        assertThat(results).extracting(BulkInvitationActionResult::status).containsExactly(
                BulkInvitationActionStatus.SUCCESS, status, BulkInvitationActionStatus.SUCCESS);
        assertThat(results.get(1)).isEqualTo(new BulkInvitationActionResult(refused, status, errorCode, error));
        assertThat(onChanged).containsExactly(results.get(0).invitationId(), results.get(2).invitationId());
    }

    static Stream<Arguments> aRefusedIdIsReportedAndItsNeighboursAreHandled() {
        return Stream.of(
                Arguments.of(new InvitationNotFoundException(), BulkInvitationActionStatus.NOT_FOUND,
                        "INVITATION_NOT_FOUND", "Invitation not found"),
                Arguments.of(new InvitationAlreadyAcceptedException(), BulkInvitationActionStatus.INVALID_STATE,
                        "INVITATION_ALREADY_ACCEPTED", "Invitation has already been accepted"),
                Arguments.of(new InvitationRevokedException(), BulkInvitationActionStatus.INVALID_STATE,
                        "INVITATION_REVOKED", "Invitation has been revoked"),
                Arguments.of(new SystemSmtpDeliveryException("refused", null), BulkInvitationActionStatus.FAILED,
                        "EMAIL_DELIVERY_FAILED", UNDELIVERED));
    }

    @ParameterizedTest
    @MethodSource("outages")
    void noResendIsTriedOnceTheMailServerIsUnavailable(RuntimeException outage) {
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        doThrow(outage).when(rowExecutor).resend(first, ORG_ID, ACTOR_ID);

        assertThat(apply(BulkInvitationAction.RESEND, first, second)).containsExactly(
                new BulkInvitationActionResult(first, BulkInvitationActionStatus.FAILED,
                        "EMAIL_DELIVERY_FAILED", UNDELIVERED),
                new BulkInvitationActionResult(second, BulkInvitationActionStatus.FAILED,
                        "EMAIL_DELIVERY_FAILED", UNDELIVERED));
        verify(rowExecutor).resend(first, ORG_ID, ACTOR_ID);
        verifyNoMoreInteractions(rowExecutor);
    }

    private void refuse(String email, RuntimeException refusal) {
        doThrow(refusal).when(rowExecutor).invite(
                argThat(command -> command != null && command.email().equals(email)), any(), any());
    }

    private List<BulkInviteRowResult> invite(BulkInviteRow... rows) {
        return service.invite(new BulkInviteCommand(ROLE_ID, null, List.of(rows), false),
                ORG_ID, ACTOR_ID, LOCALE, onInvited::add);
    }

    private List<BulkInvitationActionResult> apply(BulkInvitationAction action, UUID... ids) {
        return service.apply(Arrays.asList(ids), action, ORG_ID, ACTOR_ID, LOCALE, onChanged::add);
    }

    private List<InviteUserCommand> sentCommands(int count) {
        var commands = ArgumentCaptor.forClass(InviteUserCommand.class);
        verify(rowExecutor, times(count)).invite(commands.capture(), any(), any());
        return commands.getAllValues();
    }

    private static BulkInviteRow row(String email) {
        return new BulkInviteRow(email, null, null, null);
    }

    private static UserInvitationView view(String email) {
        return new UserInvitationView(UUID.randomUUID(), ORG_ID, email, null, UserRoleType.ANALYST, ROLE_ID,
                "ANALYST", UserInvitationStatusType.PENDING, Instant.now(), null, null, ACTOR_ID, Instant.now(),
                List.of(), List.of());
    }
}
