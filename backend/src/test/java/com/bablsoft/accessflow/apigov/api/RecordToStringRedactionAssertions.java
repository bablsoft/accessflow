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

    private RecordToStringRedactionAssertions() {
    }

    public static void assertRedacts(Class<? extends Record> type, Set<String> secretComponents) {
        var components = type.getRecordComponents();
        assertThat(Arrays.stream(components).map(RecordComponent::getName))
                .as("secret components of %s", type.getSimpleName())
                .containsAll(secretComponents);

        var rendered = instantiate(type, components, secretComponents, true).toString();
        assertThat(rendered).startsWith(type.getSimpleName() + "[").endsWith("]");
        for (var component : components) {
            var name = component.getName();
            assertThat(rendered).as("component %s", name).contains(name + "=");
            if (component.getType() == String.class) {
                if (secretComponents.contains(name)) {
                    assertThat(rendered).doesNotContain(secretValue(name)).contains(name + "=<redacted>");
                } else {
                    assertThat(rendered).contains(name + "=" + plainValue(name));
                }
            } else if (component.getType() == Map.class) {
                if (secretComponents.contains(name)) {
                    assertThat(rendered).doesNotContain(secretValue(name))
                            .contains(name + "={key-" + name + "=<redacted>}");
                } else {
                    assertThat(rendered).contains(plainValue(name));
                }
            }
        }

        var withoutSecrets = instantiate(type, components, secretComponents, false).toString();
        for (var secret : secretComponents) {
            assertThat(withoutSecrets).contains(secret + "=null");
        }
    }

    private static Record instantiate(Class<? extends Record> type, RecordComponent[] components,
                                      Set<String> secretComponents, boolean withSecrets) {
        var types = Arrays.stream(components).map(RecordComponent::getType).toArray(Class<?>[]::new);
        var args = Arrays.stream(components)
                .map(c -> withSecrets || !secretComponents.contains(c.getName())
                        ? valueFor(c, secretComponents.contains(c.getName())) : null)
                .toArray();
        try {
            var constructor = type.getDeclaredConstructor(types);
            constructor.setAccessible(true);
            return constructor.newInstance(args);
        } catch (NoSuchMethodException | InstantiationException | IllegalAccessException
                 | InvocationTargetException e) {
            throw new IllegalStateException("Cannot build " + type.getSimpleName(), e);
        }
    }

    private static Object valueFor(RecordComponent component, boolean secret) {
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
            return Boolean.TRUE;
        }
        if (type == Integer.class) {
            return 7;
        }
        if (type == Long.class) {
            return 7L;
        }
        if (type.isEnum()) {
            return type.getEnumConstants()[0];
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
