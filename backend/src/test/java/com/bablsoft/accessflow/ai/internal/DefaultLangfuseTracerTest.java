package com.bablsoft.accessflow.ai.internal;

import com.bablsoft.accessflow.ai.api.AiAnalysisResult;
import com.bablsoft.accessflow.core.api.AiProviderType;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultLangfuseTracerTest {

    private static final UUID ORG_ID = UUID.randomUUID();
    private static final UUID AI_CONFIG_ID = UUID.randomUUID();
    private static final Executor INLINE = Runnable::run;

    @Mock LangfuseConfigResolver configResolver;
    @Mock LangfuseClient client;

    private DefaultLangfuseTracer tracer() {
        return new DefaultLangfuseTracer(configResolver, client, INLINE, JsonMapper.builder().build());
    }

    private static ResolvedLangfuseConfig resolved(boolean tracing) {
        return new ResolvedLangfuseConfig("https://lf.example.com/", "pk", "sk", tracing, false);
    }

    private static AiAnalysisResult result() {
        return new AiAnalysisResult(42, RiskLevel.MEDIUM, "summary", List.of(), false, null,
                AiProviderType.OPENAI, "gpt-4o", 100, 20, List.of());
    }

    private static LangfuseTraceContext successCtx() {
        return LangfuseTraceContext.success(ORG_ID, AI_CONFIG_ID, AiProviderType.OPENAI, "gpt-4o",
                "SELECT 1", DbType.POSTGRESQL, "schema", "en", result(),
                Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2026-01-01T00:00:01Z"));
    }

    @Test
    void skipsWhenResolverEmpty() {
        when(configResolver.resolve(ORG_ID)).thenReturn(Optional.empty());
        tracer().trace(successCtx());
        verify(client, never()).ingest(any(), any());
    }

    @Test
    void skipsWhenTracingDisabled() {
        when(configResolver.resolve(ORG_ID)).thenReturn(Optional.of(resolved(false)));
        tracer().trace(successCtx());
        verify(client, never()).ingest(any(), any());
    }

    @Test
    void ingestsOneGenerationSpanOnSuccess() {
        when(configResolver.resolve(ORG_ID)).thenReturn(Optional.of(resolved(true)));

        tracer().trace(successCtx());

        var span = capturedSpan();
        assertThat((String) span.get("traceId")).matches("[0-9a-f]{32}");
        assertThat((String) span.get("spanId")).matches("[0-9a-f]{16}");
        assertThat(span.get("name")).isEqualTo("sql-analysis");
        assertThat(span.get("startTimeUnixNano")).isEqualTo("1767225600000000000");
        assertThat(span.get("endTimeUnixNano")).isEqualTo("1767225601000000000");
        assertThat(span).doesNotContainKey("status");
        var attributes = attributes(span);
        assertThat(attributes)
                .containsEntry("langfuse.observation.type", "generation")
                .containsEntry("langfuse.trace.name", "sql-analysis")
                .containsEntry("langfuse.observation.model.name", "gpt-4o")
                .containsEntry("gen_ai.request.model", "gpt-4o")
                .containsEntry("langfuse.observation.level", "DEFAULT")
                .containsEntry("langfuse.observation.usage_details", "{\"input\":100,\"output\":20}")
                .containsEntry("langfuse.trace.metadata.organization_id", ORG_ID.toString())
                .containsEntry("langfuse.trace.metadata.ai_config_id", AI_CONFIG_ID.toString())
                .containsEntry("langfuse.trace.metadata.provider", "OPENAI");
        assertThat(attributes.get("langfuse.observation.input")).contains("\"sql\":\"SELECT 1\"");
        assertThat(attributes.get("langfuse.observation.output")).contains("\"risk_level\":\"MEDIUM\"");
    }

    @Test
    @SuppressWarnings("unchecked")
    void sendsTraceTagsAsStringArray() {
        when(configResolver.resolve(ORG_ID)).thenReturn(Optional.of(resolved(true)));

        tracer().trace(successCtx());

        var tags = ((List<Map<String, Object>>) capturedSpan().get("attributes")).stream()
                .filter(a -> "langfuse.trace.tags".equals(a.get("key")))
                .findFirst().orElseThrow();
        var array = (Map<String, Object>) ((Map<String, Object>) tags.get("value")).get("arrayValue");
        assertThat((List<Map<String, Object>>) array.get("values"))
                .containsExactly(Map.of("stringValue", "accessflow"), Map.of("stringValue", "sql-analysis"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void marksSpanAsErrorOnFailureContext() {
        when(configResolver.resolve(ORG_ID)).thenReturn(Optional.of(resolved(true)));
        var ctx = LangfuseTraceContext.failure(ORG_ID, AI_CONFIG_ID, AiProviderType.OPENAI, "gpt-4o",
                "SELECT 1", DbType.POSTGRESQL, null, "en", "boom",
                Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2026-01-01T00:00:01Z"));

        tracer().trace(ctx);

        var span = capturedSpan();
        var status = (Map<String, Object>) span.get("status");
        assertThat(status).containsEntry("code", 2).containsEntry("message", "boom");
        assertThat(attributes(span))
                .containsEntry("langfuse.observation.level", "ERROR")
                .containsEntry("langfuse.observation.status_message", "boom")
                .containsEntry("langfuse.observation.model.name", "gpt-4o")
                .doesNotContainKey("langfuse.observation.output")
                .doesNotContainKey("langfuse.observation.usage_details");
    }

    @Test
    void omitsModelAndNullMetadataWhenUnknown() {
        when(configResolver.resolve(ORG_ID)).thenReturn(Optional.of(resolved(true)));
        var ctx = LangfuseTraceContext.failure(ORG_ID, null, null, " ",
                "SELECT 1", null, null, "en", "boom",
                Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2026-01-01T00:00:01Z"));

        tracer().trace(ctx);

        assertThat(attributes(capturedSpan()))
                .doesNotContainKey("langfuse.observation.model.name")
                .doesNotContainKey("gen_ai.request.model")
                .doesNotContainKey("langfuse.trace.metadata.ai_config_id")
                .doesNotContainKey("langfuse.trace.metadata.provider");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> capturedSpan() {
        var bodyCaptor = ArgumentCaptor.forClass(Object.class);
        verify(client).ingest(any(), bodyCaptor.capture());
        var resourceSpans = (List<Map<String, Object>>)
                ((Map<String, Object>) bodyCaptor.getValue()).get("resourceSpans");
        assertThat(resourceSpans).hasSize(1);
        var scopeSpans = (List<Map<String, Object>>) resourceSpans.get(0).get("scopeSpans");
        var spans = (List<Map<String, Object>>) scopeSpans.get(0).get("spans");
        assertThat(spans).hasSize(1);
        return spans.get(0);
    }

    /** Flattens the string-valued OTLP attributes of a span into a plain map. */
    @SuppressWarnings("unchecked")
    private static Map<String, String> attributes(Map<String, Object> span) {
        var flat = new java.util.HashMap<String, String>();
        for (var attribute : (List<Map<String, Object>>) span.get("attributes")) {
            var value = (Map<String, Object>) attribute.get("value");
            if (value.get("stringValue") instanceof String text) {
                flat.put((String) attribute.get("key"), text);
            }
        }
        return flat;
    }

    @Test
    void swallowsClientFailure() {
        when(configResolver.resolve(ORG_ID)).thenReturn(Optional.of(resolved(true)));
        org.mockito.Mockito.doThrow(new RuntimeException("ingest failed"))
                .when(client).ingest(any(), any());

        assertThatCode(() -> tracer().trace(successCtx())).doesNotThrowAnyException();
    }
}
