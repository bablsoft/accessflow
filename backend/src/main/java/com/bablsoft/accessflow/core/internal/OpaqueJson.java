package com.bablsoft.accessflow.core.internal;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.module.SimpleModule;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/** Writes, reads and measures JSON that a client owns and the server only keeps in a {@code jsonb} column. */
class OpaqueJson {

    private static final TypeReference<LinkedHashMap<String, Object>> OBJECT = new TypeReference<>() { };

    private final ObjectMapper mapper;

    /**
     * The application's own mapper leaves nulls out of maps too, which would change a stored value.
     * Numbers are written without an exponent, as {@code jsonb} keeps them: measured as
     * {@code 1.0E308}, a value within its cap would come back as 309 digits.
     */
    OpaqueJson(ObjectMapper applicationMapper) {
        var plainNumbers = new SimpleModule().addSerializer(Double.class, new ValueSerializer<>() {
            @Override
            public void serialize(Double number, JsonGenerator generator, SerializationContext context) {
                generator.writeNumber(BigDecimal.valueOf(number).toPlainString());
            }
        });
        this.mapper = applicationMapper.rebuild()
                .changeDefaultPropertyInclusion(inclusion -> inclusion
                        .withValueInclusion(JsonInclude.Include.ALWAYS)
                        .withContentInclusion(JsonInclude.Include.ALWAYS))
                .addModule(plainNumbers)
                .build();
    }

    String write(Object value) {
        return mapper.writeValueAsString(value);
    }

    Map<String, Object> readObject(String json) {
        return mapper.readValue(json, OBJECT);
    }

    /** The UTF-8 bytes of the serialized value. */
    int sizeOf(Object value) {
        return write(value).getBytes(StandardCharsets.UTF_8).length;
    }

    /**
     * PostgreSQL refuses U+0000 in text and jsonb, an unpaired surrogate has no UTF-8 form, and a
     * number too large for a double was already read as infinity.
     */
    static boolean isStorable(Object value) {
        return switch (value) {
            case null -> true;
            case String text -> text.indexOf('\0') < 0 && StandardCharsets.UTF_8.newEncoder().canEncode(text);
            case Double number -> Double.isFinite(number);
            case Map<?, ?> members -> members.entrySet().stream()
                    .allMatch(member -> isStorable(member.getKey()) && isStorable(member.getValue()));
            case Collection<?> items -> items.stream().allMatch(OpaqueJson::isStorable);
            default -> true;
        };
    }

    /** Whether objects and arrays are nested in each other more than {@code levels} deep. */
    static boolean isDeeperThan(int levels, Object value) {
        return switch (value) {
            case Map<?, ?> members -> levels == 0
                    || members.values().stream().anyMatch(member -> isDeeperThan(levels - 1, member));
            case Collection<?> items -> levels == 0
                    || items.stream().anyMatch(item -> isDeeperThan(levels - 1, item));
            case null, default -> false;
        };
    }
}
