package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ResolvedApiMask;
import com.bablsoft.accessflow.core.api.ColumnMasker;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.w3c.dom.DOMException;
import org.w3c.dom.Document;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import javax.xml.XMLConstants;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.TransformerConfigurationException;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathExpressionException;
import javax.xml.xpath.XPathFactory;
import javax.xml.xpath.XPathFactoryConfigurationException;

import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Applies resolved connector masking policies (AF-518) to an API response before it is snapshotted,
 * reusing {@link ColumnMasker#apply} for the actual transform so behaviour matches the SQL path. A
 * mask targets a field four ways:
 * <ul>
 *   <li>{@code JSON_PATH} / {@code SCHEMA_FIELD} — a dot-path into the JSON body, descending through
 *       arrays; a path landing on a sub-tree masks every leaf beneath it.</li>
 *   <li>{@code XML_PATH} — an XPath into an XML/SOAP body, masking each matched element's text. A
 *       step matches an element or attribute by its local name, whatever its namespace prefix.</li>
 *   <li>{@code REGEX} — a regular expression over a JSON or text body; the first capturing group
 *       (or the whole match when there is none) is masked.</li>
 * </ul>
 * JSON-tree masks apply to JSON bodies, XML-path masks to XML bodies, and regex masks to whatever
 * remains; non-matching bodies are returned unchanged. The legacy dot-path overload keeps the old
 * per-permission {@code restricted_response_fields} (FULL mask) working.
 *
 * <p>Masking fails closed: when a mask that applies cannot be evaluated (invalid XPath or regex, an
 * XPath that does not select nodes) or the body cannot be parsed in the format its masks target
 * (including a JSON body cut at the response cap), the whole body is replaced with
 * {@link #REDACTED_BODY} rather than returned raw. The caller does the same for partial content.
 */
@Component
public class ApiResponseMasker {

    private static final Logger log = LoggerFactory.getLogger(ApiResponseMasker.class);

    static final String REDACTED_BODY = ColumnMasker.FULL_MASK;

    private final ObjectMapper objectMapper;

    public ApiResponseMasker(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /** Legacy back-compat: FULL-mask each dot-path (per-permission {@code restricted_response_fields}). */
    public String mask(String body, List<String> restrictedPaths) {
        if (restrictedPaths == null || restrictedPaths.isEmpty()) {
            return body;
        }
        return mask(body, null, restrictedPaths.stream()
                .filter(p -> p != null && !p.isBlank())
                .map(ResolvedApiMask::legacyRestrictedField)
                .toList());
    }

    /**
     * Applies all resolved masks to {@code body}. {@code contentType} hints XML detection; the body's
     * own shape is the fallback. Returns {@code body} unchanged when there is nothing to mask.
     */
    public String mask(String body, String contentType, List<ResolvedApiMask> masks) {
        return mask(body, contentType, masks, null);
    }

    /**
     * As above, for a body that holds only the items of a paginated fetch (#980): {@code itemsPath} is
     * the dot-path they were taken from. A policy written for one page ({@code data.email}) no longer
     * matches once the items are lifted out of {@code data}, so each dot-path also applies relative to
     * the items, and a path to the item array or anything above it masks every leaf. A REGEX mask sees
     * the merged text only, without the envelope that surrounded the items. Null = an ordinary body.
     */
    public String mask(String body, String contentType, List<ResolvedApiMask> masks, String itemsPath) {
        return maskAndReport(body, contentType, masks, itemsPath).body();
    }

    /**
     * The masked body and the policies that changed it. A policy that resolved for the caller but
     * found nothing to mask in this body is not among them, so the audit row never claims a mask that
     * did not happen. When the whole body is redacted, every policy is reported.
     */
    public record Masked(String body, List<UUID> matchedPolicyIds) {
    }

    /** As {@link #mask(String, String, List, String)}, also reporting which policies matched. */
    public Masked maskAndReport(String body, String contentType, List<ResolvedApiMask> masks,
                                String itemsPath) {
        if (body == null || body.isBlank() || masks == null || masks.isEmpty()) {
            return new Masked(body, List.of());
        }
        var jsonTreeMasks = new ArrayList<ResolvedApiMask>();
        var xmlMasks = new ArrayList<ResolvedApiMask>();
        var regexMasks = new ArrayList<ResolvedApiMask>();
        for (var mask : masks) {
            if (mask == null || mask.fieldRef() == null || mask.fieldRef().isBlank()) {
                continue;
            }
            switch (mask.matcherType()) {
                case JSON_PATH, SCHEMA_FIELD -> jsonTreeMasks.add(mask);
                case XML_PATH -> xmlMasks.add(mask);
                case REGEX -> regexMasks.add(mask);
            }
        }

        var matched = new LinkedHashSet<UUID>();
        try {
            var result = body;
            var json = parseJson(contentType, result, jsonTreeMasks);
            if (json != null) {
                requireMasksForFormat(jsonTreeMasks, xmlMasks, "a JSON body");
                result = applyJsonMasks(json, jsonTreeMasks, itemsPath, matched);
            } else if (looksLikeXml(contentType, result)) {
                requireMasksForFormat(xmlMasks, jsonTreeMasks, "an XML body");
                result = applyXmlMasks(result, xmlMasks, matched);
            } else {
                requireAReadableFormat(jsonTreeMasks, xmlMasks);
            }
            return new Masked(applyRegexMasks(result, regexMasks, matched), policyIds(matched));
        } catch (MaskingFailedException ex) {
            log.warn("API response fully redacted: masking policy {} could not be applied ({})",
                    ex.policyId, ex.getMessage());
            return redactWhole(masks);
        }
    }

    /** The whole-body redaction, for a response no mask can be applied to; reports every policy. */
    public Masked redactWhole(List<ResolvedApiMask> masks) {
        var all = new LinkedHashSet<UUID>();
        for (var mask : masks) {
            if (mask != null) {
                all.add(mask.policyId());
            }
        }
        return new Masked(REDACTED_BODY, policyIds(all));
    }

    /** Legacy restricted-field masks carry no policy id. */
    private static List<UUID> policyIds(Set<UUID> matched) {
        return matched.stream().filter(Objects::nonNull).toList();
    }

    /**
     * The submitter picks the response format where the API negotiates it (an {@code Accept}
     * header, a {@code format} parameter). When every structural mask is written for the other
     * format, none of them can be applied to this body, and passing it through would hand back the
     * very fields they name — so the body is redacted instead.
     */
    private static void requireMasksForFormat(List<ResolvedApiMask> forThisFormat,
                                              List<ResolvedApiMask> forTheOtherFormat,
                                              String format) {
        if (forThisFormat.isEmpty() && !forTheOtherFormat.isEmpty()) {
            throw new MaskingFailedException(forTheOtherFormat.getFirst(),
                    "the response is " + format + ", which this policy's matcher cannot read");
        }
    }

    /**
     * The same choice of format, taken one step further: CSV, YAML or plain text, where the API
     * offers them, carries the fields the structural masks name and none of those masks can find
     * them. A body that is neither a JSON document nor XML is therefore redacted while a
     * structural mask applies to the caller; with {@code REGEX} masks only it is theirs to mask.
     */
    private static void requireAReadableFormat(List<ResolvedApiMask> jsonTreeMasks,
                                               List<ResolvedApiMask> xmlMasks) {
        if (!jsonTreeMasks.isEmpty()) {
            throw new MaskingFailedException(jsonTreeMasks.getFirst(),
                    "the response is neither JSON nor XML, which this policy's matcher cannot read");
        }
        if (!xmlMasks.isEmpty()) {
            throw new MaskingFailedException(xmlMasks.getFirst(),
                    "the response is neither JSON nor XML, which this policy's matcher cannot read");
        }
    }

    /**
     * Returns the parsed JSON object/array, or {@code null} when the body is not JSON. A body that
     * looks like JSON but does not parse fails closed when JSON-tree masks target it.
     */
    private JsonNode parseJson(String contentType, String body, List<ResolvedApiMask> jsonTreeMasks) {
        try {
            var node = objectMapper.readTree(body);
            return node != null && (node.isObject() || node.isArray()) ? node : null;
        } catch (JacksonException ex) {
            if (!jsonTreeMasks.isEmpty() && looksLikeJson(contentType, body)) {
                throw new MaskingFailedException(jsonTreeMasks.getFirst(), "JSON body could not be parsed");
            }
            return null;
        }
    }

    private static boolean looksLikeJson(String contentType, String body) {
        if (contentType != null && contentType.toLowerCase(Locale.ROOT).contains("json")) {
            return true;
        }
        var trimmed = body.stripLeading();
        return trimmed.startsWith("{") || trimmed.startsWith("[");
    }

    private String applyJsonMasks(JsonNode root, List<ResolvedApiMask> masks, String itemsPath,
                                  Set<UUID> matched) {
        if (masks.isEmpty()) {
            return objectMapper.writeValueAsString(root);
        }
        for (var mask : masks) {
            // split drops a trailing dot, so compare the path the way it is applied.
            var path = String.join(".", mask.fieldRef().split("\\."));
            boolean masked;
            if (itemsPath != null && (itemsPath + ".").startsWith(path + ".")) {
                masked = maskAllLeaves(root, mask.strategy(), mask.params());
            } else {
                masked = applyPath(root, path.split("\\."), 0, mask.strategy(), mask.params());
                if (itemsPath != null && path.startsWith(itemsPath + ".")) {
                    masked |= applyPath(root, path.substring(itemsPath.length() + 1).split("\\."), 0,
                            mask.strategy(), mask.params());
                }
            }
            if (masked) {
                matched.add(mask.policyId());
            }
        }
        return objectMapper.writeValueAsString(root);
    }

    /** True when a value was masked. */
    private boolean applyPath(JsonNode node, String[] segments, int index, MaskingStrategy strategy,
                              Map<String, String> params) {
        if (node == null || index >= segments.length) {
            return false;
        }
        var masked = false;
        if (node instanceof ArrayNode array) {
            for (var element : array) {
                masked |= applyPath(element, segments, index, strategy, params);
            }
            return masked;
        }
        if (node instanceof ObjectNode object) {
            var key = segments[index];
            if (index == segments.length - 1) {
                var value = object.get(key);
                if (value != null && value.isValueNode() && !value.isNull()) {
                    object.put(key, ColumnMasker.apply(strategy, value.asString(), params));
                    masked = true;
                } else if (value != null) {
                    masked = maskAllLeaves(value, strategy, params);
                }
            } else {
                masked = applyPath(object.get(key), segments, index + 1, strategy, params);
            }
        }
        return masked;
    }

    /** True when a value was masked. */
    private boolean maskAllLeaves(JsonNode node, MaskingStrategy strategy, Map<String, String> params) {
        var masked = false;
        if (node instanceof ObjectNode object) {
            for (var name : object.propertyStream().map(Map.Entry::getKey).toList()) {
                var child = object.get(name);
                if (child != null && child.isValueNode() && !child.isNull()) {
                    object.put(name, ColumnMasker.apply(strategy, child.asString(), params));
                    masked = true;
                } else {
                    masked |= maskAllLeaves(child, strategy, params);
                }
            }
        } else if (node instanceof ArrayNode array) {
            for (int i = 0; i < array.size(); i++) {
                var element = array.get(i);
                if (element.isValueNode() && !element.isNull()) {
                    array.set(i, ColumnMasker.apply(strategy, element.asString(), params));
                    masked = true;
                } else {
                    masked |= maskAllLeaves(element, strategy, params);
                }
            }
        }
        return masked;
    }

    static boolean looksLikeXml(String contentType, String body) {
        if (contentType != null && contentType.toLowerCase(Locale.ROOT).contains("xml")) {
            return true;
        }
        return body.stripLeading().startsWith("<");
    }

    private String applyXmlMasks(String body, List<ResolvedApiMask> masks, Set<UUID> matched) {
        if (masks.isEmpty()) {
            return body;
        }
        var doc = parseXml(body, masks.getFirst());
        var xpathFactory = XPathFactory.newInstance();
        try {
            xpathFactory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        } catch (XPathFactoryConfigurationException ignored) {
            // best-effort secure processing
        }
        var localNames = localNameView(doc, masks.getFirst());
        var applied = false;
        for (var mask : masks) {
            if (applyXPath(doc, localNames, xpathFactory, mask)) {
                applied = true;
                matched.add(mask.policyId());
            }
        }
        return applied ? serialize(doc, masks.getFirst()) : body;
    }

    private static XmlLocalNameView localNameView(Document doc, ResolvedApiMask mask) {
        try {
            return XmlLocalNameView.of(doc).orElse(null);
        } catch (XmlLocalNameView.UnrepresentableNameException ex) {
            throw new MaskingFailedException(mask, "XML body has " + ex.getMessage());
        }
    }

    private static Document parseXml(String body, ResolvedApiMask mask) {
        try {
            return SecureXmlParsers.parse(body);
        } catch (SecureXmlParsers.XmlParseException ex) {
            throw new MaskingFailedException(mask, "XML body could not be parsed");
        }
    }

    /**
     * Masks what the XPath selects on the document as parsed, and what it selects by local name: a
     * masking XPath cannot name a prefix, so an unprefixed step has to reach {@code <ns:ssn>} too.
     */
    private static boolean applyXPath(Document doc, XmlLocalNameView localNames, XPathFactory xpathFactory,
                                      ResolvedApiMask mask) {
        // Each node once and in a stable order: one that both evaluations select is not masked twice.
        Set<Node> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        var targets = new ArrayList<Node>();
        try {
            var nodes = (NodeList) xpathFactory.newXPath().evaluate(mask.fieldRef(), doc, XPathConstants.NODESET);
            for (var i = 0; i < nodes.getLength(); i++) {
                if (seen.add(nodes.item(i))) {
                    targets.add(nodes.item(i));
                }
            }
            if (localNames != null) {
                for (var node : localNames.select(xpathFactory.newXPath(), mask.fieldRef())) {
                    if (seen.add(node)) {
                        targets.add(node);
                    }
                }
            }
        } catch (XPathExpressionException ex) {
            throw new MaskingFailedException(mask, "invalid XPath '" + mask.fieldRef() + "'");
        }
        var applied = false;
        for (var target : targets) {
            var current = textValue(target);
            if (current != null && !current.isEmpty()) {
                try {
                    target.setTextContent(ColumnMasker.apply(mask.strategy(), current, mask.params()));
                } catch (DOMException ex) {
                    throw new MaskingFailedException(mask, "XPath '" + mask.fieldRef()
                            + "' selected a node that cannot be masked");
                }
                applied = true;
            }
        }
        return applied;
    }

    private static String textValue(Node node) {
        if (node.getNodeType() == Node.ATTRIBUTE_NODE) {
            return node.getNodeValue();
        }
        return node.getTextContent();
    }

    private static String serialize(Document doc, ResolvedApiMask mask) {
        try {
            var transformerFactory = TransformerFactory.newInstance();
            try {
                transformerFactory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
                transformerFactory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
                transformerFactory.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
            } catch (TransformerConfigurationException | IllegalArgumentException ignored) {
                // best-effort hardening
            }
            var transformer = transformerFactory.newTransformer();
            transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "no");
            var writer = new StringWriter();
            transformer.transform(new DOMSource(doc), new StreamResult(writer));
            return writer.toString();
        } catch (TransformerException ex) {
            throw new MaskingFailedException(mask, "masked XML could not be serialized");
        }
    }

    private String applyRegexMasks(String body, List<ResolvedApiMask> masks, Set<UUID> matched) {
        if (masks.isEmpty() || body == null) {
            return body;
        }
        var result = body;
        for (var mask : masks) {
            result = applyRegex(result, mask, matched);
        }
        return result;
    }

    private String applyRegex(String body, ResolvedApiMask mask, Set<UUID> matched) {
        Pattern pattern;
        try {
            pattern = Pattern.compile(mask.fieldRef());
        } catch (PatternSyntaxException ex) {
            throw new MaskingFailedException(mask, "invalid regex '" + mask.fieldRef() + "'");
        }
        var matcher = pattern.matcher(body);
        var out = new StringBuilder();
        var hasGroup = matcher.groupCount() >= 1;
        while (matcher.find()) {
            matched.add(mask.policyId());
            if (hasGroup && matcher.group(1) != null) {
                var prefix = body.substring(matcher.start(), matcher.start(1));
                var suffix = body.substring(matcher.end(1), matcher.end());
                var masked = textOrEmpty(ColumnMasker.apply(mask.strategy(), matcher.group(1),
                        mask.params()));
                matcher.appendReplacement(out, Matcher.quoteReplacement(prefix + masked + suffix));
            } else {
                var masked = textOrEmpty(ColumnMasker.apply(mask.strategy(), matcher.group(),
                        mask.params()));
                matcher.appendReplacement(out, Matcher.quoteReplacement(masked));
            }
        }
        matcher.appendTail(out);
        return out.toString();
    }

    /** NULLIFY yields {@code null}; inside a raw text body that becomes the empty string. */
    private static String textOrEmpty(String masked) {
        return masked == null ? "" : masked;
    }

    /** A mask that applies could not be evaluated; the caller redacts the whole body. */
    private static final class MaskingFailedException extends RuntimeException {

        private final UUID policyId;

        MaskingFailedException(ResolvedApiMask mask, String reason) {
            super(reason);
            this.policyId = mask.policyId();
        }
    }
}
