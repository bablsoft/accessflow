package com.bablsoft.accessflow.apigov.internal.client;

import com.bablsoft.accessflow.apigov.api.ApiExecutionException;
import com.bablsoft.accessflow.apigov.api.ApiPaginationConfig;
import com.bablsoft.accessflow.apigov.api.ApiPaginationStopReason;
import com.bablsoft.accessflow.apigov.api.ApiPaginationStrategy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.cfg.JsonNodeFeature;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Follows the pages of one governed call and merges them into a single JSON array (#980). It makes no
 * call itself: {@code call} sends a request and {@code gate} may veto the next one, so this class holds
 * only the rules. The merged body never exceeds the byte cap — a page that would push it over is dropped
 * whole, so the result stays valid JSON that masking can parse.
 *
 * <p>Whenever the upstream had more to give, the result is flagged {@code truncated}: a partial result
 * must not read as a complete one.
 */
@Component
public class ApiPaginationFollower {

    private static final Logger log = LoggerFactory.getLogger(ApiPaginationFollower.class);
    private static final String JSON = "application/json";

    private final ObjectMapper objectMapper;
    private final ObjectReader reader;

    public ApiPaginationFollower(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        // Items are written back out, so 1.10 or a 30-digit amount must survive the round trip.
        this.reader = objectMapper.reader()
                .with(JsonNodeFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .without(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES);
    }

    /**
     * The request for page one. {@code OFFSET} sends its parameters from the start: with the vendor's own
     * default page size, a full first page would look like a short last one. An offset the submitter
     * supplied is where the fetch starts.
     */
    public ApiCallRequest firstPage(ApiPaginationConfig config, ApiCallRequest request) {
        if (config.strategy() != ApiPaginationStrategy.OFFSET) {
            return request;
        }
        var supplied = parameterValue(request, config.offsetParam());
        // A {{variable}} is resolved after this, so it is left for the next page to read.
        var target = supplied != null && supplied.contains("{{") ? request
                : withParameter(request, config.offsetParam(), Long.toString(Math.max(0, offset(supplied))));
        return withParameter(target, config.limitParam(), Integer.toString(config.pageSize()));
    }

    /**
     * @param first         page one as it was sent
     * @param call          sends a further page
     * @param gate          asked before each further page; a reason stops the loop
     * @param maxPages      the effective page ceiling, page one included
     * @param mergedByteCap the most UTF-8 bytes the merged body may hold
     */
    public PaginatedCallResult follow(ApiPaginationConfig config, ApiCallRequest first,
                                      ApiCallResult firstResult,
                                      Function<ApiCallRequest, ApiCallResult> call,
                                      Supplier<Optional<ApiPaginationStopReason>> gate,
                                      int maxPages, long mergedByteCap) {
        if (!isUsable(firstResult)) {
            return notMergeable(config, first, firstResult);
        }
        if (firstResult.truncated()) {
            return untouched(firstResult, ApiPaginationStopReason.BYTE_CAP);
        }
        var page = parse(firstResult.body());
        if (page == null) {
            return notMergeable(config, first, firstResult);
        }
        var shape = shapeOf(config, page);
        var chunk = chunk(config, shape, page, firstResult.body());
        if (chunk == null) {
            log.warn("Operation {} is not paginated: page one has no array at items path '{}'",
                    first.operationId(), config.itemsPath());
            var more = next(config, first, firstResult, page, Chunk.UNCOUNTED, new HashSet<>());
            return untouched(firstResult, more.stop() == ApiPaginationStopReason.END
                    ? ApiPaginationStopReason.END : ApiPaginationStopReason.UPSTREAM_ERROR);
        }
        var merger = new Merger(mergedByteCap);
        if (!merger.append(chunk)) {
            return untouched(firstResult, ApiPaginationStopReason.BYTE_CAP);
        }
        var run = new Run(firstResult);
        var seen = new HashSet<String>();
        if (config.strategy() == ApiPaginationStrategy.CURSOR) {
            // An upstream that echoes the cursor page one was asked for has nothing further.
            Optional.ofNullable(parameterValue(first, config.cursorParam())).ifPresent(seen::add);
        }
        var current = first;
        var currentResult = firstResult;
        ApiPaginationStopReason reason;
        while (true) {
            var step = next(config, current, currentResult, page, chunk, seen);
            if (step.stop() != null) {
                reason = step.stop();
                break;
            }
            if (run.pages >= maxPages) {
                reason = ApiPaginationStopReason.MAX_PAGES;
                break;
            }
            var vetoed = gate.get();
            if (vetoed.isPresent()) {
                reason = vetoed.get();
                break;
            }
            current = step.request();
            try {
                currentResult = call.apply(current);
            } catch (ApiExecutionException ex) {
                log.warn("Operation {}: page {} failed, keeping the pages before it: {}",
                        first.operationId(), run.pages + 1, ex.getMessage());
                reason = ApiPaginationStopReason.UPSTREAM_ERROR;
                break;
            }
            run.received(currentResult);
            if (isUsable(currentResult) && currentResult.truncated()) {
                reason = ApiPaginationStopReason.BYTE_CAP;
                break;
            }
            page = isUsable(currentResult) ? parse(currentResult.body()) : null;
            chunk = page == null ? null : chunk(config, shape, page, currentResult.body());
            if (chunk == null) {
                log.warn("Operation {}: page {} is unusable (HTTP {}), keeping the pages before it",
                        first.operationId(), run.pages + 1, currentResult.statusCode());
                reason = ApiPaginationStopReason.UPSTREAM_ERROR;
                break;
            }
            if (!merger.append(chunk)) {
                reason = ApiPaginationStopReason.BYTE_CAP;
                break;
            }
            run.pages++;
        }
        var merged = new ApiCallResult(firstResult.statusCode(), run.durationMs(), run.bytes,
                reason != ApiPaginationStopReason.END, merger.body(), JSON, null);
        return new PaginatedCallResult(merged, run.pages, reason,
                shape == Shape.ITEMS ? config.itemsPath() : null);
    }

    /**
     * Page one is an error, not JSON, or JSON without a container. It is complete unless something says
     * otherwise: a next link, or a JSON body that does not parse (concatenated documents, for one).
     */
    private PaginatedCallResult notMergeable(ApiPaginationConfig config, ApiCallRequest first,
                                             ApiCallResult firstResult) {
        boolean more = config.strategy() == ApiPaginationStrategy.LINK_HEADER
                && LinkHeaderParser.next(firstResult.linkHeader()).isPresent()
                || isUsable(firstResult) && isMalformed(firstResult.body());
        if (more) {
            log.warn("Operation {} is not paginated: page one (HTTP {}) could not be read as JSON pages",
                    first.operationId(), firstResult.statusCode());
        }
        return untouched(firstResult, more ? ApiPaginationStopReason.UPSTREAM_ERROR
                : ApiPaginationStopReason.END);
    }

    private static PaginatedCallResult untouched(ApiCallResult result, ApiPaginationStopReason reason) {
        boolean truncated = result.truncated() || reason != ApiPaginationStopReason.END;
        return new PaginatedCallResult(new ApiCallResult(result.statusCode(), result.durationMs(),
                result.bytes(), truncated, result.body(), result.contentType(), result.linkHeader()),
                1, reason, null);
    }

    private static boolean isUsable(ApiCallResult result) {
        return result.statusCode() >= 200 && result.statusCode() < 300 && result.contentType() != null
                && result.contentType().toLowerCase(Locale.ROOT).contains("json");
    }

    private JsonNode parse(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            var node = reader.readTree(body);
            return node != null && (node.isObject() || node.isArray()) ? node : null;
        } catch (JacksonException ex) {
            return null;
        }
    }

    private boolean isMalformed(String body) {
        if (body == null || body.isBlank()) {
            return false;
        }
        try {
            reader.readTree(body);
            return false;
        } catch (JacksonException ex) {
            return true;
        }
    }

    // ---- merging -------------------------------------------------------------------------------

    /** How pages are joined; page one decides, and a later page of another shape is unusable. */
    private enum Shape {
        /** The array at {@code itemsPath}. */
        ITEMS,
        /** Every page is itself an array. */
        ROOT_ARRAY,
        /** Every page body becomes one element. */
        PAGE_BODIES
    }

    /** A page's contribution, without surrounding brackets; {@code count} is -1 when not countable. */
    private record Chunk(String elements, int count) {

        private static final Chunk UNCOUNTED = new Chunk("", -1);
    }

    private static Shape shapeOf(ApiPaginationConfig config, JsonNode page) {
        if (config.itemsPath() != null) {
            return Shape.ITEMS;
        }
        return page.isArray() ? Shape.ROOT_ARRAY : Shape.PAGE_BODIES;
    }

    private Chunk chunk(ApiPaginationConfig config, Shape shape, JsonNode page, String body) {
        return switch (shape) {
            case ITEMS -> {
                var items = at(page, config.itemsPath());
                yield items == null || !items.isArray() ? null
                        : new Chunk(withoutBrackets(objectMapper.writeValueAsString(items)), items.size());
            }
            case ROOT_ARRAY -> page.isArray() ? new Chunk(withoutBrackets(body.strip()), page.size()) : null;
            case PAGE_BODIES -> new Chunk(body.strip(), -1);
        };
    }

    private static String withoutBrackets(String array) {
        return array.substring(1, array.length() - 1).strip();
    }

    private static JsonNode at(JsonNode node, String path) {
        var current = node;
        for (var segment : path.split("\\.")) {
            if (current == null || !current.isObject()) {
                return null;
            }
            current = current.get(segment);
        }
        return current;
    }

    private static final class Merger {

        private final long cap;
        private final StringBuilder elements = new StringBuilder();
        private long bytes = 2;

        Merger(long cap) {
            this.cap = cap;
        }

        /** False, changing nothing, when the chunk would push the merged body over the cap. */
        boolean append(Chunk chunk) {
            if (chunk.elements().isEmpty()) {
                return bytes <= cap;
            }
            boolean separate = !elements.isEmpty();
            long added = chunk.elements().getBytes(StandardCharsets.UTF_8).length + (separate ? 1L : 0L);
            if (bytes + added > cap) {
                return false;
            }
            if (separate) {
                elements.append(',');
            }
            elements.append(chunk.elements());
            bytes += added;
            return true;
        }

        String body() {
            return "[" + elements + "]";
        }
    }

    private static final class Run {

        private int pages = 1;
        private long duration;
        private long bytes;

        Run(ApiCallResult first) {
            received(first);
        }

        void received(ApiCallResult result) {
            duration += result.durationMs();
            bytes += result.bytes();
        }

        int durationMs() {
            return (int) Math.min(Integer.MAX_VALUE, duration);
        }
    }

    // ---- finding the next page -----------------------------------------------------------------

    private record Step(ApiCallRequest request, ApiPaginationStopReason stop) {

        static Step to(ApiCallRequest request) {
            return new Step(request, null);
        }

        static Step stop(ApiPaginationStopReason reason) {
            return new Step(null, reason);
        }
    }

    private Step next(ApiPaginationConfig config, ApiCallRequest current, ApiCallResult result, JsonNode page,
                      Chunk chunk, Set<String> seen) {
        return switch (config.strategy()) {
            case CURSOR -> nextCursor(config, current, page, seen);
            case OFFSET -> nextOffset(config, current, chunk);
            case LINK_HEADER -> nextLink(current, result, seen);
        };
    }

    private static Step nextCursor(ApiPaginationConfig config, ApiCallRequest current, JsonNode page,
                                   Set<String> seen) {
        var node = at(page, config.cursorPath());
        // A boolean here is a "no more pages" flag, not a cursor.
        var cursor = node != null && (node.isString() || node.isNumber()) ? node.asString() : "";
        // A repeated cursor would fetch the same pages until the ceiling.
        if (cursor.isBlank() || !seen.add(cursor)) {
            return Step.stop(ApiPaginationStopReason.END);
        }
        return Step.to(withParameter(current, config.cursorParam(), cursor));
    }

    private static Step nextOffset(ApiPaginationConfig config, ApiCallRequest current, Chunk chunk) {
        if (chunk.count() < 0) {
            log.warn("Operation {}: OFFSET pagination cannot count the items of an object page without an "
                    + "items path; stopping after page one", current.operationId());
            return Step.stop(ApiPaginationStopReason.UPSTREAM_ERROR);
        }
        if (chunk.count() < config.pageSize()) {
            return Step.stop(ApiPaginationStopReason.END);
        }
        long offset = offset(parameterValue(current, config.offsetParam()));
        if (offset < 0) {
            log.warn("Operation {}: the offset page one was sent with is not a number; stopping after it",
                    current.operationId());
            return Step.stop(ApiPaginationStopReason.UPSTREAM_ERROR);
        }
        return Step.to(withParameter(current, config.offsetParam(),
                Long.toString(offset + config.pageSize())));
    }

    private static Step nextLink(ApiCallRequest current, ApiCallResult result, Set<String> seen) {
        var link = LinkHeaderParser.next(result.linkHeader());
        if (link.isEmpty()) {
            return Step.stop(ApiPaginationStopReason.END);
        }
        var target = resolve(ApiCallExecutor.targetUrl(current), link.get());
        // The base URL is what the admin registered, and the connector's credentials go with every page.
        // ApiCallExecutor checks the origin again before sending. The base path is checked only here: a
        // submitter's path is reviewed, while this one is chosen by the upstream after the approval.
        if (target == null || !ApiRequestOrigin.isAbsolute(target.toString())
                || !ApiRequestOrigin.sameOrigin(URI.create(current.baseUrl()), target)
                || !staysUnderBasePath(current, target)) {
            log.warn("Operation {}: the next-page link is unusable or leaves the connector's base URL; "
                    + "not following it", current.operationId());
            return Step.stop(ApiPaginationStopReason.UPSTREAM_ERROR);
        }
        seen.add(ApiCallExecutor.targetUrl(current));
        if (seen.contains(target.toString())) {
            return Step.stop(ApiPaginationStopReason.END);
        }
        // The link is a complete target: re-adding our own parameters could contradict its query.
        return Step.to(current.withTarget(target.toString(), Map.of()));
    }

    /** Below the base URL's path, or the very path the current page came from. */
    private static boolean staysUnderBasePath(ApiCallRequest current, URI target) {
        var path = target.getPath() == null ? "" : target.getPath();
        // Decoded, so an encoded "..", which a server may still collapse, is refused as well.
        for (var segment : path.split("[/\\\\]")) {
            if (beforeAny(segment, ";").equals("..")) {
                return false;
            }
        }
        var basePath = URI.create(current.baseUrl()).getPath();
        var prefix = basePath == null ? "" : basePath.replaceAll("/+$", "");
        return path.equals(prefix) || path.startsWith(prefix + "/")
                || path.equals(URI.create(ApiCallExecutor.targetUrl(current)).getPath());
    }

    private static URI resolve(String base, String reference) {
        try {
            var withoutFragment = beforeAny(reference, "#");
            // An empty reference is the current document; URI.resolve would give its parent directory.
            if (withoutFragment.isBlank()) {
                return URI.create(base);
            }
            // URI.resolve drops the last path segment for a query-only reference (RFC 2396, not 3986).
            return withoutFragment.startsWith("?")
                    ? URI.create(beforeAny(base, "?#") + withoutFragment)
                    : URI.create(base).resolve(withoutFragment);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static String beforeAny(String text, String delimiters) {
        for (int i = 0; i < text.length(); i++) {
            if (delimiters.indexOf(text.charAt(i)) >= 0) {
                return text.substring(0, i);
            }
        }
        return text;
    }

    // ---- query parameters ----------------------------------------------------------------------

    /** Sets a query parameter, replacing one of that name in the parameter map or the path's query. */
    private static ApiCallRequest withParameter(ApiCallRequest request, String name, String value) {
        var parameters = new LinkedHashMap<String, String>();
        if (request.queryParams() != null) {
            parameters.putAll(request.queryParams());
        }
        parameters.put(name, value);
        return request.withTarget(withoutParameter(request.path(), name), parameters);
    }

    private static String withoutParameter(String path, String name) {
        int question = path == null ? -1 : path.indexOf('?');
        if (question < 0) {
            return path;
        }
        var kept = new ArrayList<String>();
        for (var pair : path.substring(question + 1).split("&")) {
            if (!pair.isEmpty() && !name.equals(parameterName(pair))) {
                kept.add(pair);
            }
        }
        var bare = path.substring(0, question);
        return kept.isEmpty() ? bare : bare + "?" + String.join("&", kept);
    }

    /** The value page one already carries for a query parameter, or null. */
    private static String parameterValue(ApiCallRequest request, String name) {
        var value = request.queryParams() == null ? null : request.queryParams().get(name);
        int question = request.path() == null ? -1 : request.path().indexOf('?');
        if (value == null && question >= 0) {
            for (var pair : request.path().substring(question + 1).split("&")) {
                if (name.equals(parameterName(pair))) {
                    value = decode(pair.substring(Math.min(pair.length(), pair.indexOf('=') + 1)));
                }
            }
        }
        return value;
    }

    /** 0 when there is none, -1 when it is not a non-negative number. */
    private static long offset(String value) {
        if (value == null) {
            return 0;
        }
        try {
            return Math.max(-1, Long.parseLong(value.strip()));
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    private static String parameterName(String pair) {
        int equals = pair.indexOf('=');
        return decode(equals < 0 ? pair : pair.substring(0, equals));
    }

    private static String decode(String raw) {
        try {
            return URLDecoder.decode(raw, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            return raw;
        }
    }
}
