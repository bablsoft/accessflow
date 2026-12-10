package com.bablsoft.accessflow.ai.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;

/**
 * Posts analysis traces to the Langfuse OTLP endpoint on a virtual-thread executor — one trace per
 * analysis, carried by a single root span of observation type {@code generation}. Resolves the
 * org's credentials (cheap, cached) on the calling thread to skip disabled orgs without spawning a
 * task; everything else — JSON assembly and the HTTP call — runs off the request thread and any
 * failure is logged and swallowed.
 */
@Component
class DefaultLangfuseTracer implements LangfuseTracer {

    private static final Logger log = LoggerFactory.getLogger(DefaultLangfuseTracer.class);
    private static final String TRACE_NAME = "sql-analysis";
    private static final String SERVICE_NAME = "accessflow";
    private static final String SCOPE_NAME = "accessflow.langfuse";
    private static final int SPAN_KIND_CLIENT = 3;
    private static final int STATUS_CODE_ERROR = 2;
    private static final int SPAN_ID_LENGTH = 16;
    private static final long NANOS_PER_SECOND = 1_000_000_000L;

    private final LangfuseConfigResolver configResolver;
    private final LangfuseClient client;
    private final Executor executor;
    private final ObjectMapper objectMapper;

    DefaultLangfuseTracer(LangfuseConfigResolver configResolver, LangfuseClient client,
                          @Qualifier("langfuseTracingExecutor") Executor executor,
                          ObjectMapper objectMapper) {
        this.configResolver = configResolver;
        this.client = client;
        this.executor = executor;
        this.objectMapper = objectMapper;
    }

    @Override
    public void trace(LangfuseTraceContext context) {
        var resolved = configResolver.resolve(context.organizationId()).orElse(null);
        if (resolved == null || !resolved.tracingEnabled()) {
            return;
        }
        executor.execute(() -> post(resolved, context));
    }

    private void post(ResolvedLangfuseConfig config, LangfuseTraceContext context) {
        try {
            client.ingest(config, buildPayload(context));
        } catch (RuntimeException e) {
            log.warn("Langfuse trace ingestion failed for org={} ai_config={}: {}",
                    context.organizationId(), context.aiConfigId(), e.getMessage());
        }
    }

    private Map<String, Object> buildPayload(LangfuseTraceContext ctx) {
        var attributes = new ArrayList<Map<String, Object>>();
        attributes.add(attribute("langfuse.observation.type", "generation"));
        attributes.add(attribute("langfuse.trace.name", TRACE_NAME));
        attributes.add(arrayAttribute("langfuse.trace.tags", List.of("accessflow", TRACE_NAME)));
        addIfPresent(attributes, "langfuse.observation.model.name", model(ctx));
        addIfPresent(attributes, "gen_ai.request.model", model(ctx));
        attributes.add(attribute("langfuse.observation.input", json(input(ctx))));
        var output = output(ctx);
        if (output != null) {
            attributes.add(attribute("langfuse.observation.output", json(output)));
        }
        usageDetails(ctx).ifPresent(usage ->
                attributes.add(attribute("langfuse.observation.usage_details", json(usage))));
        metadata(ctx).forEach((key, value) -> {
            if (value != null) {
                attributes.add(attribute("langfuse.trace.metadata." + key, value.toString()));
            }
        });

        var span = new LinkedHashMap<String, Object>();
        span.put("traceId", hex(UUID.randomUUID()));
        span.put("spanId", hex(UUID.randomUUID()).substring(0, SPAN_ID_LENGTH));
        span.put("name", TRACE_NAME);
        span.put("kind", SPAN_KIND_CLIENT);
        span.put("startTimeUnixNano", unixNano(ctx.startTime()));
        span.put("endTimeUnixNano", unixNano(ctx.endTime()));
        if (ctx.errorMessage() != null) {
            attributes.add(attribute("langfuse.observation.level", "ERROR"));
            attributes.add(attribute("langfuse.observation.status_message", ctx.errorMessage()));
            span.put("status", Map.of("code", STATUS_CODE_ERROR, "message", ctx.errorMessage()));
        } else {
            attributes.add(attribute("langfuse.observation.level", "DEFAULT"));
        }
        span.put("attributes", attributes);

        var scopeSpans = new LinkedHashMap<String, Object>();
        scopeSpans.put("scope", Map.of("name", SCOPE_NAME));
        scopeSpans.put("spans", List.of(span));
        var resourceSpans = new LinkedHashMap<String, Object>();
        resourceSpans.put("resource",
                Map.of("attributes", List.of(attribute("service.name", SERVICE_NAME))));
        resourceSpans.put("scopeSpans", List.of(scopeSpans));
        var root = new LinkedHashMap<String, Object>();
        root.put("resourceSpans", List.of(resourceSpans));
        return root;
    }

    private static Map<String, Object> attribute(String key, String value) {
        return Map.of("key", key, "value", Map.of("stringValue", value));
    }

    private static Map<String, Object> arrayAttribute(String key, List<String> values) {
        var items = values.stream().map(v -> Map.of("stringValue", v)).toList();
        return Map.of("key", key, "value", Map.of("arrayValue", Map.of("values", items)));
    }

    private static void addIfPresent(List<Map<String, Object>> attributes, String key, String value) {
        if (value != null && !value.isBlank()) {
            attributes.add(attribute(key, value));
        }
    }

    private String json(Object value) {
        return objectMapper.writeValueAsString(value);
    }

    private static String hex(UUID value) {
        return value.toString().replace("-", "");
    }

    /** OTLP/JSON carries 64-bit nanosecond timestamps as decimal strings. */
    private static String unixNano(Instant instant) {
        return Long.toString(Math.addExact(
                Math.multiplyExact(instant.getEpochSecond(), NANOS_PER_SECOND), instant.getNano()));
    }

    private static Map<String, Object> input(LangfuseTraceContext ctx) {
        var input = new LinkedHashMap<String, Object>();
        input.put("sql", ctx.sql());
        input.put("db_type", ctx.dbType() == null ? null : ctx.dbType().name());
        input.put("schema_context", ctx.schemaContext());
        input.put("language", ctx.language());
        return input;
    }

    private static Object output(LangfuseTraceContext ctx) {
        var result = ctx.result();
        if (result == null) {
            return null;
        }
        var output = new LinkedHashMap<String, Object>();
        output.put("risk_score", result.riskScore());
        output.put("risk_level", result.riskLevel() == null ? null : result.riskLevel().name());
        output.put("summary", result.summary());
        output.put("issue_count", result.issues() == null ? 0 : result.issues().size());
        output.put("missing_indexes_detected", result.missingIndexesDetected());
        output.put("affects_row_estimate", result.affectsRowEstimate());
        return output;
    }

    private static Map<String, Object> metadata(LangfuseTraceContext ctx) {
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("organization_id", str(ctx.organizationId()));
        metadata.put("ai_config_id", str(ctx.aiConfigId()));
        metadata.put("provider", ctx.configuredProvider() == null ? null : ctx.configuredProvider().name());
        return metadata;
    }

    private static String model(LangfuseTraceContext ctx) {
        var result = ctx.result();
        if (result != null && result.aiModel() != null && !result.aiModel().isBlank()) {
            return result.aiModel();
        }
        return ctx.configuredModel();
    }

    private static java.util.Optional<Map<String, Object>> usageDetails(LangfuseTraceContext ctx) {
        var result = ctx.result();
        if (result == null) {
            return java.util.Optional.empty();
        }
        var usage = new LinkedHashMap<String, Object>();
        usage.put("input", result.promptTokens());
        usage.put("output", result.completionTokens());
        return java.util.Optional.of(usage);
    }

    private static String str(UUID value) {
        return value == null ? null : value.toString();
    }
}
