package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiOperation;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.json.JsonMapper;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Whether what a request sends is the catalog operation it names.
 *
 * <p>The operation id on a request is the submitter's claim. Read/write classification, the
 * operation allow-list and the routing conditions all read that claim, so a request that names one
 * operation and sends another would be governed as the one it named. This is asked at submission and
 * again on the call as it goes out, after variables are substituted.
 *
 * <p>Every rule here refuses what it cannot read with certainty. gRPC is not checked: such calls are
 * not executed.
 */
final class ApiOperationMatcher {

    /**
     * The parts of a call that decide which upstream operation it reaches. {@code headers} are the
     * submitter's own; {@code contentType} is the request's content-type field.
     */
    record SentCall(String baseUrl, String verb, String path, Map<String, String> headers,
                    Map<String, String> queryParams, ApiBodyType bodyType, String contentType, String body) {
    }

    // A second key of the same name is read differently by different JSON parsers; refuse it.
    private static final JsonMapper STRICT_JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();

    // Any other key may select a stored document (id, doc_id, extensions.persistedQuery) or be read
    // as "query" by a parser that ignores case.
    private static final Set<String> GRAPHQL_ENVELOPE_KEYS =
            Set.of("query", "variables", "operationName");

    private static final Set<String> SOAP_ENVELOPE_PARTS = Set.of("Header", "Body");

    // Submitter headers that make a server run another method, serve another path, or decode the
    // body into something other than the bytes that were checked.
    private static final Set<String> RETARGETING_HEADERS = Set.of("x-http-method-override", "x-http-method",
            "x-method-override", "x-original-url", "x-rewrite-url", "content-encoding", "transfer-encoding");
    private static final Set<String> SOAP_MEDIA_TYPES = Set.of("text/xml", "application/soap+xml");
    private static final String METHOD_OVERRIDE_PARAMETER = "_method";

    private static final Pattern TEMPLATE_PARAMETER = Pattern.compile("\\{[^{}/]+}");
    private static final Pattern PERCENT_ESCAPE = Pattern.compile("%[0-9A-Fa-f]{2}");

    private ApiOperationMatcher() {
    }

    /**
     * @param catalog every operation of the connector; on REST a sent path that a more specific
     *                operation of the same verb also matches belongs to that one, as a router would
     *                decide ({@code /customers/export} beside {@code /customers/{id}}).
     */
    static boolean matches(ApiProtocol protocol, ApiOperation operation, List<ApiOperation> catalog,
                           SentCall call) {
        if (protocol == ApiProtocol.GRPC) {
            return true;
        }
        if (retargets(call)) {
            return false;
        }
        return switch (protocol) {
            case REST -> restMatches(operation, catalog, call);
            // One endpoint serves every operation, so the call goes to the base URL and nowhere else.
            case GRAPHQL -> sameVerb(operation, call) && targetsBaseUrl(call) && graphQlMatches(operation, call);
            case SOAP -> targetsBaseUrl(call) && soapMatches(operation, call);
            case GRPC -> true;
        };
    }

    private static boolean sameVerb(ApiOperation operation, SentCall call) {
        // The executor sends GET when a REST request carries no verb.
        var verb = call.verb() == null || call.verb().isBlank() ? "GET" : call.verb().strip();
        return operation.verb() != null && operation.verb().equalsIgnoreCase(verb);
    }

    // ---- REST -------------------------------------------------------------------------------------

    private static boolean restMatches(ApiOperation operation, List<ApiOperation> catalog, SentCall call) {
        if (!sameVerb(operation, call)) {
            return false;
        }
        var sent = relativePath(call);
        if (sent == null || !pathMatches(operation.path(), sent)) {
            return false;
        }
        int specificity = literalLength(operation.path());
        for (var other : catalog) {
            if (!other.operationId().equals(operation.operationId())
                    && other.verb() != null && other.verb().equalsIgnoreCase(operation.verb())
                    && pathMatches(other.path(), sent) && literalLength(other.path()) > specificity) {
                return false;
            }
        }
        return true;
    }

    private static boolean retargets(SentCall call) {
        if (call.headers() != null && call.headers().keySet().stream().anyMatch(
                key -> key != null && RETARGETING_HEADERS.contains(key.strip().toLowerCase(Locale.ROOT)))) {
            return true;
        }
        return hasQueryParameter(call, METHOD_OVERRIDE_PARAMETER);
    }

    private static boolean targetsBaseUrl(SentCall call) {
        var relative = relativePath(call);
        return relative != null && segments(relative).isEmpty();
    }

    private static boolean pathMatches(String template, String sent) {
        if (template == null) {
            return false;
        }
        var expected = segments(template);
        var actual = segments(sent);
        if (expected.size() != actual.size()) {
            return false;
        }
        for (int i = 0; i < expected.size(); i++) {
            if (!segmentMatches(expected.get(i), actual.get(i))) {
                return false;
            }
        }
        return true;
    }

    /** A template segment is literal text, or text around one or more {@code {parameter}}s. */
    private static boolean segmentMatches(String want, String got) {
        var literals = TEMPLATE_PARAMETER.split(want, -1);
        if (literals.length == 1) {
            return want.equals(got);
        }
        // Leftmost placement of each fixed part, one character at least per parameter. No regex: a
        // path is as long as the submitter likes, and several wildcards in one segment backtrack.
        var first = literals[0];
        var last = literals[literals.length - 1];
        int end = got.length() - last.length();
        if (!got.startsWith(first) || !got.endsWith(last) || end < first.length()) {
            return false;
        }
        int pos = first.length();
        for (int i = 1; i < literals.length - 1; i++) {
            int at = got.indexOf(literals[i], pos + 1);
            if (at < 0 || at + literals[i].length() > end) {
                return false;
            }
            pos = at + literals[i].length();
        }
        return pos < end && isOneSegmentValue(got);
    }

    /** How much of a template is fixed text; the larger one is the more specific route. */
    private static int literalLength(String template) {
        return template == null ? 0
                : TEMPLATE_PARAMETER.matcher(template).replaceAll("").replace("/", "").length();
    }

    /** The sent path below the connector's base URL, without query or fragment; null when it is not below it. */
    private static String relativePath(SentCall call) {
        // The executor sends a blank path to the base URL itself.
        var path = call.path() == null || call.path().isBlank() ? "" : call.path();
        int cut = indexOfAny(path, "?#");
        if (cut >= 0) {
            path = path.substring(0, cut);
        }
        if (!path.startsWith("http://") && !path.startsWith("https://")) {
            return path;
        }
        // Not URI.create: a path may still hold a {{variable}} placeholder, which is not a legal URI.
        int authorityEnd = path.indexOf('/', path.indexOf("://") + 3);
        var absolute = authorityEnd < 0 ? "" : path.substring(authorityEnd);
        String base;
        try {
            base = call.baseUrl() == null ? null : URI.create(call.baseUrl()).getRawPath();
        } catch (IllegalArgumentException ex) {
            return null;
        }
        base = base == null ? "" : base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        if (!absolute.startsWith(base)) {
            return null;
        }
        var rest = absolute.substring(base.length());
        return rest.isEmpty() || rest.startsWith("/") ? rest : null;
    }

    /** Split on {@code /}; a leading and one trailing slash carry no segment. */
    private static List<String> segments(String path) {
        var trimmed = path.startsWith("/") ? path.substring(1) : path;
        if (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed.isEmpty() ? List.of() : List.of(trimmed.split("/", -1));
    }

    /** A segment holding a path parameter: it must stay one segment once the server decodes it. */
    private static boolean isOneSegmentValue(String segment) {
        String decoded;
        try {
            decoded = URLDecoder.decode(segment.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            return false;
        }
        // Servers that strip ";parameters" from a segment then read "..;x" as "..".
        int parameters = decoded.indexOf(';');
        var name = parameters < 0 ? decoded : decoded.substring(0, parameters);
        return !name.isEmpty() && !name.equals(".") && !name.equals("..")
                && indexOfAny(decoded, "/\\") < 0 && !PERCENT_ESCAPE.matcher(decoded).find()
                && decoded.chars().noneMatch(Character::isISOControl);
    }

    private static int indexOfAny(String value, String chars) {
        for (int i = 0; i < value.length(); i++) {
            if (chars.indexOf(value.charAt(i)) >= 0) {
                return i;
            }
        }
        return -1;
    }

    /** A parameter of this name in the query-parameter map or in the path's own query string. */
    private static boolean hasQueryParameter(SentCall call, String name) {
        if (call.queryParams() != null && call.queryParams().keySet().stream()
                .anyMatch(key -> key != null && key.strip().equalsIgnoreCase(name))) {
            return true;
        }
        var path = call.path() == null ? "" : call.path();
        int question = path.indexOf('?');
        if (question < 0) {
            return false;
        }
        for (var pair : path.substring(question + 1).split("[&;]")) {
            var key = pair.split("=", 2)[0];
            try {
                key = URLDecoder.decode(key, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException ex) {
                return true;
            }
            if (key.strip().equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }

    /** Every content type the submitter set: the request's own field and any header of that name. */
    private static List<String> contentTypes(SentCall call) {
        var types = new ArrayList<String>();
        if (call.contentType() != null && !call.contentType().isBlank()) {
            types.add(call.contentType());
        }
        if (call.headers() != null) {
            call.headers().forEach((key, value) -> {
                if (key != null && key.strip().equalsIgnoreCase("content-type")) {
                    types.add(value == null ? "" : value);
                }
            });
        }
        return types;
    }

    private static boolean isRawBody(SentCall call) {
        return (call.bodyType() == null || call.bodyType() == ApiBodyType.RAW)
                && call.body() != null && !call.body().isBlank();
    }

    // ---- GraphQL ----------------------------------------------------------------------------------

    private static boolean graphQlMatches(ApiOperation operation, SentCall call) {
        var read = graphQlDocument(call).flatMap(GraphQlDocumentInspector::inspect);
        return read.isPresent()
                && read.get().operationType().equalsIgnoreCase(operation.verb())
                && read.get().rootFields().equals(Set.of(operation.operationId()));
    }

    /**
     * The GraphQL document of a call, when the call carries it the one way that is read with
     * certainty: a JSON body with nothing but {@code query}, {@code variables} and
     * {@code operationName}. Empty otherwise.
     */
    static Optional<String> graphQlDocument(SentCall call) {
        // Some servers read the document from the URL, or from a form body, in preference to JSON.
        if (!isRawBody(call) || hasQueryParameter(call, "query") || !contentTypes(call).stream()
                .allMatch(type -> mediaType(type).equals("application/json") && isUtf8(type))) {
            return Optional.empty();
        }
        try {
            var envelope = STRICT_JSON.readTree(call.body());
            if (envelope == null || !envelope.isObject() || !envelope.path("query").isString()
                    || !GRAPHQL_ENVELOPE_KEYS.containsAll(envelope.propertyNames())) {
                return Optional.empty();
            }
            return Optional.of(envelope.path("query").asString());
        } catch (JacksonException ex) {
            return Optional.empty();
        }
    }

    private static String mediaType(String contentType) {
        int parameters = contentType.indexOf(';');
        return (parameters < 0 ? contentType : contentType.substring(0, parameters))
                .strip().toLowerCase(Locale.ROOT);
    }

    /** No charset parameter, or UTF-8: the body was read as the text the executor sends as UTF-8. */
    private static boolean isUtf8(String contentType) {
        for (var parameter : contentType.split(";")) {
            var pair = parameter.split("=", 2);
            if (pair.length == 2 && pair[0].strip().equalsIgnoreCase("charset")
                    && !pair[1].strip().replace("\"", "").equalsIgnoreCase("utf-8")) {
                return false;
            }
        }
        return true;
    }

    // ---- SOAP -------------------------------------------------------------------------------------

    /** What decides the operation inside an envelope: the Body's elements and any addressing action. */
    private record Envelope(List<String> payload, List<String> actions) {
    }

    private static boolean soapMatches(ApiOperation operation, SentCall call) {
        // A multipart body would carry the real envelope in a part this never reads.
        if (!isRawBody(call) || !contentTypes(call).stream()
                .allMatch(type -> SOAP_MEDIA_TYPES.contains(mediaType(type)) && isUtf8(type))) {
            return false;
        }
        var envelope = readEnvelope(call.body());
        if (envelope == null || envelope.payload().size() != 1
                || !operation.operationId().equals(envelope.payload().getFirst())) {
            return false;
        }
        // The action travels in the SOAPAction header (1.1), the content type (1.2) or the envelope
        // (WS-Addressing); wherever the submitter set one, it must name the operation.
        var actions = new ArrayList<>(envelope.actions());
        if (call.headers() != null) {
            call.headers().forEach((key, value) -> {
                if (key != null && key.strip().equalsIgnoreCase("soapaction")) {
                    actions.add(value == null ? "" : value);
                }
            });
        }
        for (var type : contentTypes(call)) {
            for (var parameter : type.split(";")) {
                var pair = parameter.split("=", 2);
                if (pair.length == 2 && pair[0].strip().equalsIgnoreCase("action")) {
                    actions.add(pair[1]);
                }
            }
        }
        return actions.stream().allMatch(action -> actionNames(operation.operationId(), action));
    }

    /** {@code urn:svc/GetUser}, {@code "GetUser"} and an empty action all leave {@code GetUser} standing. */
    private static boolean actionNames(String operationId, String action) {
        var value = action.strip();
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length() - 1).strip();
        }
        if (value.isEmpty()) {
            return true;
        }
        if (value.chars().anyMatch(c -> Character.isWhitespace(c) || c == '"')) {
            return false;
        }
        int cut = Math.max(value.lastIndexOf('/'), Math.max(value.lastIndexOf('#'), value.lastIndexOf(':')));
        return value.substring(cut + 1).equals(operationId);
    }

    /** Null when the text is not one SOAP envelope. */
    private static Envelope readEnvelope(String xml) {
        try {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setExpandEntityReferences(false);
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler()); // throws on a fatal error, prints nothing
            var document = builder.parse(new InputSource(new StringReader(xml)));
            var root = document.getDocumentElement();
            // The upstream decodes bytes by the declared encoding; this read the text as it stands.
            if (root == null || !"Envelope".equals(root.getLocalName()) || (document.getXmlEncoding() != null
                    && !document.getXmlEncoding().equalsIgnoreCase("utf-8"))) {
                return null;
            }
            Element body = null;
            var actions = new ArrayList<String>();
            for (var part : elementChildren(root)) {
                if (!SOAP_ENVELOPE_PARTS.contains(part.getLocalName())
                        || ("Body".equals(part.getLocalName()) && body != null)) {
                    return null;
                }
                if ("Body".equals(part.getLocalName())) {
                    body = part;
                } else {
                    for (var header : elementChildren(part)) {
                        if ("Action".equals(header.getLocalName())) {
                            actions.add(header.getTextContent() == null ? "" : header.getTextContent());
                        }
                    }
                }
            }
            if (body == null) {
                return null;
            }
            return new Envelope(elementChildren(body).stream().map(Element::getLocalName).toList(), actions);
        } catch (ParserConfigurationException | SAXException | IOException ex) {
            return null;
        }
    }

    private static List<Element> elementChildren(Element parent) {
        var children = new ArrayList<Element>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element) {
                children.add(element);
            }
        }
        return children;
    }
}
