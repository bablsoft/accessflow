package com.bablsoft.accessflow.apigov.api;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Builds a record through its canonical constructor with a distinctive value per component and
 * checks the redacted {@code toString()} (#1407): no secret value appears, every non-secret value and
 * every component name does, and an absent secret renders {@code null}.
 */
public final class RecordToStringRedactionAssertions {

    /** The write-only secrets of the connector create / update / rotate requests and commands. */
    public static final Set<String> CONNECTOR_SECRETS = Set.of("credentials", "oauth2ClientSecret",
            "oauth2RefreshToken", "oauth2Password", "mtlsClientKey");

    private RecordToStringRedactionAssertions() {
    }

    public static void assertRedacts(Class<? extends Record> type, Set<String> secretComponents) {
        var components = type.getRecordComponents();
        assertThat(Arrays.stream(components).map(RecordComponent::getName))
                .as("secret components of %s", type.getSimpleName())
                .containsAll(secretComponents);

        var values = new Object[components.length];
        for (var i = 0; i < components.length; i++) {
            values[i] = valueFor(components[i], i, secretComponents.contains(components[i].getName()));
        }
        var rendered = instantiate(type, components, values).toString();
        assertThat(rendered).startsWith(type.getSimpleName() + "[").endsWith("]");
        for (var i = 0; i < components.length; i++) {
            var name = components[i].getName();
            if (!secretComponents.contains(name)) {
                assertThat(rendered).as("component %s", name).contains(name + "=" + values[i]);
            } else if (components[i].getType() == Map.class) {
                assertThat(rendered).doesNotContain(secretValue(name))
                        .contains(name + "={key-" + name + "=<redacted>}");
            } else {
                assertThat(rendered).doesNotContain(secretValue(name)).contains(name + "=<redacted>");
            }
        }

        var withoutSecrets = values.clone();
        for (var i = 0; i < components.length; i++) {
            if (secretComponents.contains(components[i].getName())) {
                withoutSecrets[i] = null;
            }
        }
        var renderedWithoutSecrets = instantiate(type, components, withoutSecrets).toString();
        for (var secret : secretComponents) {
            assertThat(renderedWithoutSecrets).contains(secret + "=null");
        }
    }

    private static Record instantiate(Class<? extends Record> type, RecordComponent[] components,
                                      Object[] args) {
        var types = Arrays.stream(components).map(RecordComponent::getType).toArray(Class<?>[]::new);
        try {
            var constructor = type.getDeclaredConstructor(types);
            constructor.setAccessible(true);
            return constructor.newInstance(args);
        } catch (NoSuchMethodException | InstantiationException | IllegalAccessException
                 | InvocationTargetException e) {
            throw new IllegalStateException("Cannot build " + type.getSimpleName(), e);
        }
    }

    /** A value per component that no other component of the record shares, so a swap is caught. */
    private static Object valueFor(RecordComponent component, int index, boolean secret) {
        var name = component.getName();
        var type = component.getType();
        if (type == String.class) {
            return secret ? secretValue(name) : plainValue(name);
        }
        if (type == Map.class) {
            return Map.of("key-" + name, secret ? secretValue(name) : plainValue(name));
        }
        if (type == UUID.class) {
            return UUID.randomUUID();
        }
        if (type == Boolean.class) {
            return index % 2 == 0;
        }
        if (type == Integer.class) {
            return 1000 + index;
        }
        if (type == Long.class) {
            return 2000L + index;
        }
        if (type.isEnum()) {
            var constants = type.getEnumConstants();
            return constants[index % constants.length];
        }
        // A nested record without secrets is covered by its own toString.
        if (type.isRecord() && !secret) {
            return null;
        }
        throw new IllegalArgumentException("Unsupported component type " + type + " for " + name);
    }

    private static String secretValue(String name) {
        return "S3CR3T-" + name;
    }

    private static String plainValue(String name) {
        return "plain-" + name;
    }
}
