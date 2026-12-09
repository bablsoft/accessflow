package com.bablsoft.accessflow.engine.snowflake;

import com.bablsoft.accessflow.core.api.CredentialDecryptor;
import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import net.snowflake.client.api.driver.SnowflakeDriver;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Properties;
import java.util.function.Supplier;

/**
 * Opens a Snowflake JDBC {@link Connection} from a {@link DatasourceConnectionDescriptor} — the
 * single place that maps AccessFlow connection fields onto the driver. The driver is instantiated
 * directly ({@code new SnowflakeDriver()}), never through {@code DriverManager} — the plugin lives
 * in an isolated classloader that {@code DriverManager}'s caller-visibility rules would reject.
 *
 * <p>URL: a non-blank {@code jdbc_url_override} is used verbatim (it may carry
 * {@code warehouse=…&role=…&schema=…} parameters) and must start with {@code jdbc:snowflake://};
 * otherwise the URL is {@code jdbc:snowflake://<host>} (the account host, e.g.
 * {@code myorg-myacct.snowflakecomputing.com}). {@code database_name} maps to the {@code db}
 * property, {@code username} to {@code user}. The decrypted credential is a password <em>or</em>
 * a PKCS#8 private-key PEM (key-pair auth, detected by its {@code -----BEGIN} header and passed as
 * the object-valued {@code privateKey} property). A passphrase-protected PEM is opened with the
 * separately stored {@code private_key_passphrase_encrypted} (issue #632). Credentials are
 * decrypted only here, at connection construction, mirroring the host rule that plaintext lives no
 * longer than pool init.
 *
 * <p>Deliberately <em>per-request</em>: every call opens a fresh connection and the caller closes
 * it — no pool, no cache. Warehouse sessions are billed while resumed, governance traffic is
 * sparse, and a fresh session cannot leak {@code USE}-style session state between requests.
 */
class SnowflakeConnectionFactory {

    static final String URL_PREFIX = "jdbc:snowflake://";

    /**
     * Session parameter selecting the wire format of result sets. Pinned to JSON: the driver's
     * default, Arrow, cannot initialise its memory allocator unless the JVM was started with
     * {@code --add-opens=java.base/java.nio=ALL-UNNAMED}, which the host does not require (#1340).
     */
    static final String RESULT_FORMAT_PARAMETER = "JDBC_QUERY_RESULT_FORMAT";
    static final String RESULT_FORMAT = "JSON";

    private final CredentialDecryptor credentials;
    private final SnowflakeEngineSettings settings;

    SnowflakeConnectionFactory(CredentialDecryptor credentials, SnowflakeEngineSettings settings) {
        this.credentials = credentials;
        this.settings = settings;
    }

    Connection open(DatasourceConnectionDescriptor descriptor) throws SQLException {
        var url = url(descriptor);
        var properties = connectionProperties(descriptor);
        var connection = new SnowflakeDriver().connect(url, properties);
        if (connection == null) {
            // Defensive: the prefix is validated above, so the driver always accepts the URL.
            throw new SQLException("Snowflake driver rejected URL " + url);
        }
        return connection;
    }

    /** The JDBC URL for the datasource; package-private for prop-assembly tests. */
    String url(DatasourceConnectionDescriptor descriptor) {
        var override = descriptor.jdbcUrlOverride();
        if (override != null && !override.isBlank()) {
            var trimmed = override.strip();
            if (!trimmed.startsWith(URL_PREFIX)) {
                throw new SnowflakeConfigException("error.snowflake.invalid_url_override", trimmed);
            }
            return trimmed;
        }
        return URL_PREFIX + descriptor.host();
    }

    /** The driver connection properties; package-private for prop-assembly tests. */
    Properties connectionProperties(DatasourceConnectionDescriptor descriptor) {
        var properties = new Properties();
        if (descriptor.databaseName() != null && !descriptor.databaseName().isBlank()) {
            properties.put("db", descriptor.databaseName().strip());
        }
        if (descriptor.username() != null && !descriptor.username().isBlank()) {
            properties.put("user", descriptor.username().strip());
        }
        properties.put("loginTimeout", String.valueOf(settings.loginTimeout().toSeconds()));
        properties.put("networkTimeout", String.valueOf(settings.networkTimeout().toMillis()));
        properties.put(RESULT_FORMAT_PARAMETER, RESULT_FORMAT);
        applyCredential(properties, credentials.decrypt(descriptor.passwordEncrypted()),
                () -> decryptPassphrase(descriptor));
        return properties;
    }

    /**
     * Resolves the key passphrase, if any. Deliberately reached through a {@link Supplier} from
     * {@link #applyCredential}: the stored value may be an external secret reference, which the
     * host re-fetches from the store and audits on <em>every</em> resolve, and these connections
     * are per-request with no pool. A password or plain-PEM datasource that still carries a stale
     * passphrase (see the update path, which explicitly allows that state) must therefore not pay
     * a secret fetch — or fail — for a value it never uses.
     */
    private String decryptPassphrase(DatasourceConnectionDescriptor descriptor) {
        var stored = descriptor.privateKeyPassphraseEncrypted();
        return stored == null || stored.isBlank() ? null : credentials.decrypt(stored);
    }

    private static void applyCredential(Properties properties, String credential,
                                        Supplier<String> passphrase) {
        if (SnowflakePrivateKeyParser.isEncryptedPrivateKeyPem(credential)) {
            properties.put("privateKey",
                    SnowflakePrivateKeyParser.parseEncrypted(credential.strip(), passphrase.get()));
            return;
        }
        if (SnowflakePrivateKeyParser.isPrivateKeyPem(credential)) {
            properties.put("privateKey", SnowflakePrivateKeyParser.parse(credential.strip()));
            return;
        }
        if (credential != null) {
            properties.put("password", credential);
        }
    }
}
