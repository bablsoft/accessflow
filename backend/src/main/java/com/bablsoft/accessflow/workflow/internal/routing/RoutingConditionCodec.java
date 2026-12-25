package com.bablsoft.accessflow.workflow.internal.routing;

import com.bablsoft.accessflow.workflow.api.ConditionNode;
import com.bablsoft.accessflow.workflow.api.IllegalRoutingPolicyException;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Single boundary for the polymorphic {@code routing_policy.condition} wire shape. Builds a
 * dedicated {@link ObjectMapper} from the injected one (inheriting the global SNAKE_CASE naming and
 * non-null inclusion) with the {@link ConditionNodeMixin} registered, so the global mapper stays
 * untouched. Used both for the JSONB column (string) and for translating the API request/response
 * condition ({@link JsonNode}) to and from the pure {@link ConditionNode}.
 */
@Component
public class RoutingConditionCodec {

    private final ObjectMapper mapper;
    private final ObjectMapper inboundMapper;
    private final MessageSource messageSource;

    public RoutingConditionCodec(ObjectMapper objectMapper, MessageSource messageSource) {
        this.mapper = objectMapper.rebuild()
                .addMixIn(ConditionNode.class, ConditionNodeMixin.class)
                .build();
        // A condition an admin submits is read strictly. The application's mapper ignores unknown
        // properties, and here that would turn a misspelled key into something else entirely:
        // "childs" for "children" leaves an AND with no children, which matches every query.
        this.inboundMapper = objectMapper.rebuild()
                .addMixIn(ConditionNode.class, ConditionNodeMixin.class)
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .build();
        this.messageSource = messageSource;
    }

    /** Serialise a condition tree to the JSON string stored in the JSONB column. */
    public String encode(ConditionNode node) {
        try {
            return mapper.writeValueAsString(node);
        } catch (RuntimeException ex) {
            throw new IllegalRoutingPolicyException(msg("error.routing_policy_condition_invalid"), ex);
        }
    }

    /** Deserialise the stored JSONB string back into a condition tree. */
    public ConditionNode decode(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalRoutingPolicyException(msg("error.routing_policy_condition_required"));
        }
        try {
            return mapper.readValue(json, ConditionNode.class);
        } catch (RuntimeException ex) {
            throw new IllegalRoutingPolicyException(msg("error.routing_policy_condition_invalid"), ex);
        }
    }

    /** Translate an inbound API condition tree ({@link JsonNode}) into a pure {@link ConditionNode}. */
    public ConditionNode fromJson(JsonNode json) {
        if (json == null || json.isNull() || json.isEmpty()) {
            throw new IllegalRoutingPolicyException(msg("error.routing_policy_condition_required"));
        }
        requireChildren(json);
        try {
            return inboundMapper.treeToValue(json, ConditionNode.class);
        } catch (RuntimeException ex) {
            throw new IllegalRoutingPolicyException(msg("error.routing_policy_condition_invalid"), ex);
        }
    }

    /**
     * An {@code and} / {@code or} must carry its {@code children} list, even an empty one: an empty
     * {@code and} is the deliberate "any query" condition, and a combinator with the list left out
     * must not be read as one.
     */
    private void requireChildren(JsonNode node) {
        if (node == null || !node.isContainer()) {
            return;
        }
        if (node.isObject()) {
            var type = node.path("type").asString("");
            if (("and".equals(type) || "or".equals(type)) && !node.path("children").isArray()) {
                throw new IllegalRoutingPolicyException(msg("error.routing_policy_condition_invalid"));
            }
        }
        for (JsonNode child : node) {
            requireChildren(child);
        }
    }

    private String msg(String key) {
        return messageSource.getMessage(key, null, LocaleContextHolder.getLocale());
    }

    /** Render a condition tree as a {@link JsonNode} for an API response. */
    public JsonNode toJson(ConditionNode node) {
        return mapper.valueToTree(node);
    }
}
