package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.SaveSystemSmtpCommand;
import com.bablsoft.accessflow.core.api.SystemSmtpDeliveryException;
import com.bablsoft.accessflow.core.api.SystemSmtpNotConfiguredException;
import com.bablsoft.accessflow.core.api.SystemSmtpSecretRequiredException;
import com.bablsoft.accessflow.core.api.SystemSmtpSendingConfig;
import com.bablsoft.accessflow.core.api.SystemSmtpUnavailableException;
import com.bablsoft.accessflow.core.internal.persistence.entity.SystemSmtpConfigEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.SystemSmtpConfigRepository;
import jakarta.mail.SendFailedException;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultSystemSmtpServiceTest {

    @Mock SystemSmtpConfigRepository repository;
    @Mock CredentialEncryptionService encryptionService;
    @Mock SystemMailSenderFactory mailSenderFactory;
    @Mock JavaMailSender mailSender;
    @Captor ArgumentCaptor<SystemSmtpSendingConfig> sendingConfig;

    private DefaultSystemSmtpService service;

    private final UUID orgId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new DefaultSystemSmtpService(repository, encryptionService, mailSenderFactory);
        lenient().when(mailSenderFactory.create(any())).thenReturn(mailSender);
        lenient().when(mailSender.createMimeMessage()).thenAnswer(inv ->
                new MimeMessage(Session.getInstance(new Properties())));
    }

    @Test
    void saveOrUpdateEncryptsPasswordWhenProvided() {
        when(repository.findByOrganizationId(orgId)).thenReturn(Optional.empty());
        when(encryptionService.encrypt("secret")).thenReturn("ENC");
        var captor = ArgumentCaptor.forClass(SystemSmtpConfigEntity.class);
        when(repository.save(captor.capture())).thenAnswer(inv -> inv.getArgument(0));

        var view = service.saveOrUpdate(orgId, new SaveSystemSmtpCommand(
                "smtp.example.com", 587, "user", "secret", true,
                "no-reply@example.com", "AccessFlow"));

        assertThat(view.host()).isEqualTo("smtp.example.com");
        assertThat(captor.getValue().getPasswordEncrypted()).isEqualTo("ENC");
        verify(encryptionService).encrypt("secret");
    }

    @Test
    void saveOrUpdatePreservesExistingPasswordWhenPlaintextIsNull() {
        var existing = entity("smtp.old.com", "EXISTING_CIPHER");
        when(repository.findByOrganizationId(orgId)).thenReturn(Optional.of(existing));
        when(repository.save(any(SystemSmtpConfigEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        // The same server, written differently, with everything else changed.
        service.saveOrUpdate(orgId, new SaveSystemSmtpCommand(
                " SMTP.old.com ", 587, "other-user", null, false, "from@example.com", null));

        assertThat(existing.getUsername()).isEqualTo("other-user");
        assertThat(existing.getPasswordEncrypted()).isEqualTo("EXISTING_CIPHER");
        verify(encryptionService, never()).encrypt(any());
    }

    @ParameterizedTest
    @CsvSource({"smtp.new.com, 587", "smtp.old.com, 2525"})
    void saveOrUpdateRefusesToSendTheStoredPasswordToAnotherHostOrPort(String host, int port) {
        var existing = entity("smtp.old.com", "EXISTING_CIPHER");
        when(repository.findByOrganizationId(orgId)).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service.saveOrUpdate(orgId, new SaveSystemSmtpCommand(
                host, port, "user", " ", true, "from@example.com", null)))
                .isInstanceOf(SystemSmtpSecretRequiredException.class);

        assertThat(existing.getHost()).isEqualTo("smtp.old.com");
        verify(repository, never()).save(any());
    }

    @Test
    void saveOrUpdateAcceptsAnotherHostWhenThePasswordComesWithIt() {
        var existing = entity("smtp.old.com", "EXISTING_CIPHER");
        when(repository.findByOrganizationId(orgId)).thenReturn(Optional.of(existing));
        when(repository.save(any(SystemSmtpConfigEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(encryptionService.encrypt("typed-again")).thenReturn("NEW_CIPHER");

        service.saveOrUpdate(orgId, new SaveSystemSmtpCommand(
                "smtp.new.com", 25, "user", "typed-again", true, "from@example.com", null));

        assertThat(existing.getHost()).isEqualTo("smtp.new.com");
        assertThat(existing.getPasswordEncrypted()).isEqualTo("NEW_CIPHER");
    }

    @Test
    void saveOrUpdateDropsTheStoredPasswordWhenAnotherHostNeedsNoSignIn() {
        var existing = entity("smtp.old.com", "EXISTING_CIPHER");
        when(repository.findByOrganizationId(orgId)).thenReturn(Optional.of(existing));
        when(repository.save(any(SystemSmtpConfigEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        service.saveOrUpdate(orgId, new SaveSystemSmtpCommand(
                "smtp.new.com", 25, " ", null, false, "from@example.com", null));

        assertThat(existing.getHost()).isEqualTo("smtp.new.com");
        assertThat(existing.getUsername()).isNull();
        // It belonged to the old server; a username added later must not pick it up.
        assertThat(existing.getPasswordEncrypted()).isNull();
    }

    @Test
    void deleteDelegatesToRepository() {
        service.delete(orgId);
        verify(repository).deleteByOrganizationId(orgId);
    }

    @Test
    void findForOrganizationReturnsMaskedView() {
        when(repository.findByOrganizationId(orgId)).thenReturn(Optional.of(entity("h", "ENC")));

        var view = service.findForOrganization(orgId);

        assertThat(view).isPresent();
        assertThat(view.get().host()).isEqualTo("h");
    }

    @Test
    void resolveSendingConfigDecryptsPassword() {
        when(repository.findByOrganizationId(orgId)).thenReturn(Optional.of(entity("h", "ENC")));
        when(encryptionService.decrypt("ENC")).thenReturn("secret");

        var sending = service.resolveSendingConfig(orgId);

        assertThat(sending).isPresent();
        assertThat(sending.get().plaintextPassword()).isEqualTo("secret");
    }

    @Test
    void resolveSendingConfigReturnsEmptyWhenMissing() {
        when(repository.findByOrganizationId(orgId)).thenReturn(Optional.empty());

        assertThat(service.resolveSendingConfig(orgId)).isEmpty();
    }

    @Test
    void sendSystemEmailThrowsWhenNotConfigured() {
        when(repository.findByOrganizationId(orgId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.sendSystemEmail(orgId, "to@example.com", "s", "<p>b</p>"))
                .isInstanceOf(SystemSmtpNotConfiguredException.class);
    }

    @Test
    void sendSystemEmailDelegatesToMailSender() {
        when(repository.findByOrganizationId(orgId)).thenReturn(Optional.of(entity("h", "ENC")));
        when(encryptionService.decrypt("ENC")).thenReturn("secret");

        service.sendSystemEmail(orgId, "to@example.com", "Subject", "<p>body</p>");

        verify(mailSender).send(any(MimeMessage.class));
    }

    @Test
    void sendSystemEmailWrapsMailSenderExceptions() {
        when(repository.findByOrganizationId(orgId)).thenReturn(Optional.of(entity("h", "ENC")));
        when(encryptionService.decrypt("ENC")).thenReturn("secret");
        doThrow(new RuntimeException("boom")).when(mailSender).send(any(MimeMessage.class));

        assertThatThrownBy(() -> service.sendSystemEmail(orgId, "to@example.com", "s", "<p>b</p>"))
                .isInstanceOf(SystemSmtpDeliveryException.class);
    }

    @Test
    void aRefusedLoginMakesTheServerUnavailable() {
        when(repository.findByOrganizationId(orgId)).thenReturn(Optional.of(entity("h", null)));
        doThrow(new MailAuthenticationException("no")).when(mailSender).send(any(MimeMessage.class));

        assertThatThrownBy(() -> service.sendSystemEmail(orgId, "to@example.com", "s", "<p>b</p>"))
                .isInstanceOf(SystemSmtpUnavailableException.class);
    }

    /** With the real sender, so that the shape Spring gives a failed connection is the one checked for. */
    @Test
    void aServerThatCannotBeReachedIsUnavailable() throws IOException {
        int closedPort;
        try (var socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closedPort = socket.getLocalPort();
        }
        var unreachable = entity("127.0.0.1", null);
        // With a user name and no password the mail library would stop before it connects.
        unreachable.setUsername(null);
        unreachable.setPort(closedPort);
        when(repository.findByOrganizationId(orgId)).thenReturn(Optional.of(unreachable));
        when(mailSenderFactory.create(any())).thenAnswer(call ->
                new SystemMailSenderFactory().create(call.getArgument(0)));

        assertThatThrownBy(() -> service.sendSystemEmail(orgId, "to@example.com", "s", "<p>b</p>"))
                .isInstanceOf(SystemSmtpUnavailableException.class)
                .hasRootCauseInstanceOf(ConnectException.class);
    }

    /** It takes the connection and the greeting, and then never answers. */
    @Test
    void aServerThatStopsAnsweringIsUnavailable() {
        assertThatThrownBy(() -> sendToServerAnswering("220 ready", "MAIL", null))
                .isInstanceOf(SystemSmtpUnavailableException.class);
    }

    /** The server replied, so there is no I/O error to go by. */
    @Test
    void aServerThatTurnsTheConnectionAwayIsUnavailable() {
        assertThatThrownBy(() -> sendToServerAnswering("554 no service", "QUIT", "221 bye"))
                .isInstanceOf(SystemSmtpUnavailableException.class);
    }

    @Test
    void aServerThatRefusesTheRecipientIsNotUnavailable() {
        assertThatThrownBy(() -> sendToServerAnswering("220 ready", "RCPT", "550 no such user"))
                .isExactlyInstanceOf(SystemSmtpDeliveryException.class);
    }

    /** Talks SMTP over a real socket. The reply to {@code command} is replaced; null is no reply at all. */
    private void sendToServerAnswering(String greeting, String command, String reply) throws IOException {
        try (var server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread.startVirtualThread(() -> {
                try (var socket = server.accept();
                     var in = new BufferedReader(new InputStreamReader(socket.getInputStream(), US_ASCII))) {
                    var out = socket.getOutputStream();
                    out.write((greeting + "\r\n").getBytes(US_ASCII));
                    for (var line = in.readLine(); line != null; line = in.readLine()) {
                        var answer = line.startsWith(command) ? reply : "250 ok";
                        if (answer != null) {
                            out.write((answer + "\r\n").getBytes(US_ASCII));
                        }
                    }
                } catch (IOException ex) {
                    // The client hung up.
                }
            });
            var config = entity("127.0.0.1", null);
            config.setUsername(null);
            config.setTls(false);
            config.setPort(server.getLocalPort());
            when(repository.findByOrganizationId(orgId)).thenReturn(Optional.of(config));
            when(mailSenderFactory.create(any())).thenAnswer(call -> {
                var sender = (JavaMailSenderImpl) new SystemMailSenderFactory().create(call.getArgument(0));
                if (reply == null) {
                    sender.getJavaMailProperties().setProperty("mail.smtp.timeout", "300");
                }
                return sender;
            });
            service.sendSystemEmail(orgId, "to@example.com", "s", "<p>b</p>");
        }
    }

    @Test
    void aMessageThatFailsOnAWorkingConnectionDoesNotMakeTheServerUnavailable() {
        when(repository.findByOrganizationId(orgId)).thenReturn(Optional.of(entity("h", null)));
        Map<Object, Exception> refused = Map.of("message", new SendFailedException("550 no such user"));
        for (var failure : new MailSendException[]{new MailSendException(refused),
                new MailSendException("Failed to close", new IOException("gone"), refused),
                new MailSendException("Failed to close", new IOException("gone"))}) {
            doThrow(failure).when(mailSender).send(any(MimeMessage.class));

            assertThatThrownBy(() -> service.sendSystemEmail(orgId, "to@example.com", "s", "<p>b</p>"))
                    .isExactlyInstanceOf(SystemSmtpDeliveryException.class);
        }
    }

    @Test
    void sendTestWithOverrideDoesNotRequirePersistedRow() {
        service.sendTest(orgId, new SaveSystemSmtpCommand(
                "smtp.example.com", 587, "user", "secret", true,
                "from@example.com", "From"), "to@example.com");

        verify(mailSender).send(any(MimeMessage.class));
        verify(repository, never()).findByOrganizationId(any());
    }

    @Test
    void sendTestWithOverrideAndBlankPasswordResolvesFromPersisted() {
        when(repository.findByOrganizationId(orgId))
                .thenReturn(Optional.of(entity("smtp.example.com", "ENC")));
        when(encryptionService.decrypt("ENC")).thenReturn("secret");

        service.sendTest(orgId, new SaveSystemSmtpCommand(
                "smtp.example.com", 587, "user", null, true,
                "from@example.com", "From"), null);

        verify(mailSenderFactory).create(sendingConfig.capture());
        assertThat(sendingConfig.getValue().plaintextPassword()).isEqualTo("secret");
        verify(mailSender).send(any(MimeMessage.class));
    }

    @ParameterizedTest
    @CsvSource({"smtp.elsewhere.com, 587", "smtp.example.com, 2525"})
    void sendTestRefusesToSendTheStoredPasswordToAnotherHostOrPort(String host, int port) {
        when(repository.findByOrganizationId(orgId))
                .thenReturn(Optional.of(entity("smtp.example.com", "ENC")));

        assertThatThrownBy(() -> service.sendTest(orgId, new SaveSystemSmtpCommand(
                host, port, "user", null, true, "from@example.com", "From"), null))
                .isInstanceOf(SystemSmtpSecretRequiredException.class);

        verify(encryptionService, never()).decrypt(any());
        verify(mailSenderFactory, never()).create(any());
    }

    @Test
    void sendTestToAnotherHostWithoutSignInCarriesNoPassword() {
        when(repository.findByOrganizationId(orgId))
                .thenReturn(Optional.of(entity("smtp.example.com", "ENC")));

        service.sendTest(orgId, new SaveSystemSmtpCommand(
                "smtp.elsewhere.com", 25, null, null, false, "from@example.com", "From"), null);

        verify(mailSenderFactory).create(sendingConfig.capture());
        assertThat(sendingConfig.getValue().plaintextPassword()).isNull();
        verify(encryptionService, never()).decrypt(any());
    }

    @Test
    void sendTestUsesFromAddressWhenToIsBlank() {
        when(repository.findByOrganizationId(orgId)).thenReturn(Optional.of(entity("h", null)));

        service.sendTest(orgId, null, null);

        verify(mailSender).send(any(MimeMessage.class));
    }

    private SystemSmtpConfigEntity entity(String host, String passwordCipher) {
        var e = new SystemSmtpConfigEntity();
        e.setId(UUID.randomUUID());
        e.setOrganizationId(orgId);
        e.setHost(host);
        e.setPort(587);
        e.setUsername("user");
        e.setPasswordEncrypted(passwordCipher);
        e.setTls(true);
        e.setFromAddress("no-reply@example.com");
        e.setFromName("AccessFlow");
        return e;
    }
}
