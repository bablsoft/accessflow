package com.bablsoft.accessflow.deploygov.internal.verification;

import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationConfig;
import com.bablsoft.accessflow.deploygov.api.HttpHealthCheck;
import com.bablsoft.accessflow.deploygov.api.IllegalDeploymentVerificationConfigException;
import com.bablsoft.accessflow.deploygov.api.PromqlThresholdCheck;
import com.bablsoft.accessflow.deploygov.api.VerificationCheck;
import com.bablsoft.accessflow.deploygov.api.VerificationCredential;
import com.bablsoft.accessflow.deploygov.api.VerificationCredentialChange;
import com.bablsoft.accessflow.deploygov.api.VerificationCredentialType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Resolves the credentials of an incoming verification config against the stored one (#1333). A
 * credential is write-only, so each check is matched to the stored check with the same name: no
 * change keeps the stored credential, {@code Clear} drops it, {@code Retain} keeps the stored
 * ciphertext under a new type / header name, and {@code Replace} encrypts a new secret. Any
 * credential the incoming check itself carries is ignored — only the change map can set one.
 */
@Component
@RequiredArgsConstructor
public class VerificationCredentialResolver {

    static final String CREDENTIAL_SECRET_REQUIRED = "credential_secret_required";
    static final String INVALID_CREDENTIAL_SECRET = "invalid_credential_secret";
    static final int SECRET_MAX = 4096;

    private final CredentialEncryptionService encryptionService;

    public DeploymentVerificationConfig resolve(DeploymentVerificationConfig incoming,
                                                Map<String, VerificationCredentialChange> changes,
                                                DeploymentVerificationConfig existing) {
        if (incoming == null) {
            return null;
        }
        var stored = new HashMap<String, VerificationCheck>();
        if (existing != null) {
            for (var check : existing.checks()) {
                if (check.credential() != null) {
                    stored.putIfAbsent(check.name(), check);
                }
            }
        }
        var safeChanges = changes == null ? Map.<String, VerificationCredentialChange>of() : changes;
        var checks = incoming.checks().stream()
                .map(check -> check.withCredential(
                        resolve(check, safeChanges.get(check.name()), stored.get(check.name()))))
                .toList();
        return new DeploymentVerificationConfig(incoming.window(), incoming.sampleInterval(),
                incoming.failureThreshold(), incoming.pipelineFailureThreshold(), checks);
    }

    private VerificationCredential resolve(VerificationCheck check, VerificationCredentialChange change,
                                           VerificationCheck storedCheck) {
        var stored = storedCheck == null ? null : storedCheck.credential();
        if (stored != null && !(change instanceof VerificationCredentialChange.Replace)
                && !(change instanceof VerificationCredentialChange.Clear)
                && !sameOrigin(targetUrl(storedCheck), targetUrl(check))) {
            throw new IllegalDeploymentVerificationConfigException(CREDENTIAL_SECRET_REQUIRED,
                    check.name());
        }
        return switch (change) {
            case null -> stored;
            case VerificationCredentialChange.Clear ignored -> null;
            case VerificationCredentialChange.Retain retain -> {
                if (stored == null) {
                    throw new IllegalDeploymentVerificationConfigException(CREDENTIAL_SECRET_REQUIRED,
                            check.name());
                }
                yield new VerificationCredential(retain.type(),
                        headerName(retain.type(), retain.headerName()), stored.encryptedSecret());
            }
            case VerificationCredentialChange.Replace replace -> {
                if (replace.secret() == null) {
                    throw new IllegalDeploymentVerificationConfigException(CREDENTIAL_SECRET_REQUIRED,
                            check.name());
                }
                if (!isValidSecret(replace.secret())) {
                    throw new IllegalDeploymentVerificationConfigException(INVALID_CREDENTIAL_SECRET,
                            check.name());
                }
                yield new VerificationCredential(replace.type(),
                        headerName(replace.type(), replace.headerName()),
                        encryptionService.encrypt(replace.secret()));
            }
        };
    }

    private static String targetUrl(VerificationCheck check) {
        return switch (check) {
            case HttpHealthCheck http -> http.url();
            case PromqlThresholdCheck promql -> promql.prometheusUrl();
        };
    }

    /** Scheme, host and effective port agree; anything unparseable never matches. */
    static boolean sameOrigin(String a, String b) {
        var left = origin(a);
        return left != null && left.equals(origin(b));
    }

    private static String origin(String url) {
        if (url == null) {
            return null;
        }
        try {
            var uri = new URI(url.strip());
            if (uri.getScheme() == null || uri.getHost() == null) {
                return null;
            }
            var scheme = uri.getScheme().toLowerCase(Locale.ROOT);
            var port = uri.getPort() != -1 ? uri.getPort() : "https".equals(scheme) ? 443 : 80;
            return scheme + "://" + uri.getHost().toLowerCase(Locale.ROOT) + ":" + port;
        } catch (URISyntaxException ex) {
            return null;
        }
    }

    /** A bearer credential carries no header name of its own. */
    private static String headerName(VerificationCredentialType type, String headerName) {
        if (type != VerificationCredentialType.HEADER || headerName == null) {
            return null;
        }
        return headerName.strip();
    }

    /** Non-blank, bounded, and no control character — a CR/LF would split the header. */
    static boolean isValidSecret(String secret) {
        if (secret.isBlank() || secret.length() > SECRET_MAX) {
            return false;
        }
        return secret.chars().noneMatch(c -> c < 0x20 || c == 0x7F);
    }
}
