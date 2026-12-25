package com.bablsoft.accessflow.engine.elasticsearch;

import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryEngine;
import com.bablsoft.accessflow.core.api.QueryEngineContext;
import com.bablsoft.accessflow.core.api.SslMode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

/** {@link EsMaskCorpus} against the OpenSearch server the flavour's facade test pins. */
class OpenSearchMaskCorpusIntegrationTest extends EsMaskCorpusLiveChecks {

    @SuppressWarnings("resource")
    private static final GenericContainer<?> CONTAINER = new GenericContainer<>(
            DockerImageName.parse("opensearchproject/opensearch:2.11.1"))
            .withExposedPorts(9200)
            .withEnv("discovery.type", "single-node")
            .withEnv("DISABLE_SECURITY_PLUGIN", "true")
            .withEnv("DISABLE_INSTALL_DEMO_CONFIG", "true")
            .withEnv("OPENSEARCH_JAVA_OPTS", "-Xms512m -Xmx512m")
            .waitingFor(Wait.forHttp("/").forStatusCode(200))
            .withStartupTimeout(Duration.ofMinutes(3));

    private static OpenSearchQueryEngine engine;
    private static DatasourceConnectionDescriptor descriptor;

    @BeforeAll
    static void startContainer() {
        CONTAINER.start();
        engine = new OpenSearchQueryEngine();
        engine.initialize(new QueryEngineContext(TestMessages.keyEcho(), ciphertext -> ciphertext,
                Map.of(), Clock.systemUTC()));
        descriptor = new DatasourceConnectionDescriptor(UUID.randomUUID(), UUID.randomUUID(),
                DbType.OPENSEARCH, CONTAINER.getHost(), CONTAINER.getMappedPort(9200), null, "", "",
                SslMode.DISABLE, 10, 10000, false, null, false, null, "opensearch", null, null, null,
                null, true, null, null);
        seed("http://" + CONTAINER.getHost() + ":" + CONTAINER.getMappedPort(9200));
    }

    @AfterAll
    static void stopContainer() {
        if (engine != null) {
            engine.shutdown();
        }
        CONTAINER.stop();
    }

    @Override
    QueryEngine engine() {
        return engine;
    }

    @Override
    DatasourceConnectionDescriptor descriptor() {
        return descriptor;
    }
}
