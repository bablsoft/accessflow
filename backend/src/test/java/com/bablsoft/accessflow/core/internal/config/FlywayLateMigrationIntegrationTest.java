package com.bablsoft.accessflow.core.internal.config;

import com.bablsoft.accessflow.TestcontainersConfig;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A migration can reach {@code main} after one with a higher number. The data change ledger's
 * {@code V229} and {@code V230} did: {@code V231}–{@code V234} were merged first. A database that
 * was already past them must apply them at its next start instead of refusing to start.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class FlywayLateMigrationIntegrationTest {

    private static final Set<String> LATE = Set.of("229", "230");

    @SuppressWarnings("resource")
    static PostgreSQLContainer postgres = new PostgreSQLContainer("pgvector/pgvector:pg18")
            .withInitScript("db/test-init-audit-roles.sql");

    @Autowired Flyway applicationFlyway;

    @BeforeAll
    static void startContainer() {
        postgres.start();
    }

    @AfterAll
    static void stopContainer() {
        postgres.stop();
    }

    /** The application's own Flyway settings, pointed at this test's database. */
    private FluentConfiguration configured(String location) {
        return Flyway.configure()
                .configuration(applicationFlyway.getConfiguration())
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations(location);
    }

    private static String withoutTheLateOnes(Path directory) throws IOException {
        for (var resource : new PathMatchingResourcePatternResolver()
                .getResources("classpath:db/migration/*")) {
            var name = resource.getFilename();
            if (name != null && LATE.stream().noneMatch(version -> name.startsWith("V" + version + "__"))) {
                try (var content = resource.getInputStream()) {
                    Files.copy(content, directory.resolve(name));
                }
            }
        }
        return "filesystem:" + directory;
    }

    @Test
    void aMigrationThatArrivesAfterAHigherNumberIsApplied(@TempDir Path earlier) throws IOException {
        configured(withoutTheLateOnes(earlier)).load().migrate();
        var all = "classpath:db/migration";
        assertThat(configured(all).load().info().current().getVersion())
                .isGreaterThan(MigrationVersion.fromVersion("230"));
        // In number order only, this database could not start any more.
        assertThat(configured(all).outOfOrder(false).load().validateWithResult().validationSuccessful)
                .isFalse();

        var result = configured(all).load().migrate();

        assertThat(result.migrationsExecuted).isEqualTo(LATE.size());
        var flyway = configured(all).load();
        assertThat(Arrays.stream(flyway.info().applied()).map(MigrationInfo::getVersion)
                .map(MigrationVersion::getVersion)).containsAll(LATE);
        assertThat(flyway.info().pending()).isEmpty();
        assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
    }
}
