package com.bablsoft.accessflow.engine.elasticsearch;

import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryEngine;
import com.bablsoft.accessflow.core.api.QueryEngineContext;
import com.bablsoft.accessflow.core.api.SslMode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.elasticsearch.ElasticsearchContainer;
import org.testcontainers.utility.DockerImageName;

import java.time.Clock;
import java.util.Map;
import java.util.UUID;

/** {@link EsMaskCorpus} against the Elasticsearch server the facade test pins. */
class EsMaskCorpusIntegrationTest extends EsMaskCorpusLiveChecks {

    private static ElasticsearchContainer container;
    private static ElasticsearchQueryEngine engine;
    private static DatasourceConnectionDescriptor descriptor;

    @BeforeAll
    static void startContainer() {
        container = new ElasticsearchContainer(DockerImageName.parse(
                "docker.elastic.co/elasticsearch/elasticsearch:9.0.0"))
                .withEnv("xpack.security.enabled", "false")
                .withEnv("discovery.type", "single-node");
        container.start();
        engine = new ElasticsearchQueryEngine();
        engine.initialize(new QueryEngineContext(TestMessages.keyEcho(), ciphertext -> ciphertext,
                Map.of(), Clock.systemUTC()));
        var address = container.getHttpHostAddress();
        var host = address.substring(0, address.lastIndexOf(':'));
        var port = Integer.parseInt(address.substring(address.lastIndexOf(':') + 1));
        descriptor = new DatasourceConnectionDescriptor(UUID.randomUUID(), UUID.randomUUID(),
                DbType.ELASTICSEARCH, host, port, null, "", "", SslMode.DISABLE, 10, 10000,
                false, null, false, null, "elasticsearch", null, null, null, null, true, null, null);
        seed("http://" + address);
    }

    @AfterAll
    static void stopContainer() {
        if (engine != null) {
            engine.shutdown();
        }
        if (container != null) {
            container.stop();
        }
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
