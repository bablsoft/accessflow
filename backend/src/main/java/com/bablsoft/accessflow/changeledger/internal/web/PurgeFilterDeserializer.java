package com.bablsoft.accessflow.changeledger.internal.web;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;

import java.time.DateTimeException;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Function;

/**
 * Reads a filter of a purge, where a value that is misread deletes more than was asked for. Jackson
 * reads {@code ""} as {@code null}, which here means "no filter", and a number as epoch seconds, so
 * that an end in milliseconds lies far in the future and limits nothing. Both are refused.
 */
abstract class PurgeFilterDeserializer<T> extends ValueDeserializer<T> {

    private final Class<T> type;
    private final Function<String, T> parser;

    private PurgeFilterDeserializer(Class<T> type, Function<String, T> parser) {
        this.type = type;
        this.parser = parser;
    }

    @Override
    public T deserialize(JsonParser p, DeserializationContext ctxt) {
        if (!p.hasToken(JsonToken.VALUE_STRING)) {
            return ctxt.reportInputMismatch(type, "expected a string");
        }
        try {
            return parser.apply(p.getString());
        } catch (DateTimeException | IllegalArgumentException ex) {
            return ctxt.reportInputMismatch(type, "not a valid %s", type.getSimpleName());
        }
    }

    static final class OfInstant extends PurgeFilterDeserializer<Instant> {
        OfInstant() {
            super(Instant.class, Instant::parse);
        }
    }

    static final class OfUuid extends PurgeFilterDeserializer<UUID> {
        OfUuid() {
            super(UUID.class, UUID::fromString);
        }
    }
}
