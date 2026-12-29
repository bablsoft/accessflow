package com.bablsoft.accessflow;

import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** Reads the backend's environment out of the shipped root {@code docker-compose.yml}. */
public final class DemoComposeFile {

    private static final Path COMPOSE_FILE =
            Path.of(System.getProperty("user.dir")).resolve("../docker-compose.yml").normalize();

    private DemoComposeFile() {
    }

    /** The value a {@code docker compose up} without any {@code .env} gives the backend. */
    public static String backendEnvironment(String name) {
        Map<String, Map<String, Map<String, Map<String, Object>>>> compose;
        try (var reader = Files.newBufferedReader(COMPOSE_FILE)) {
            compose = new Yaml().load(reader);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        var value = String.valueOf(compose.get("services").get("backend").get("environment").get(name));
        var prefix = "${" + name + ":-";
        return value.startsWith(prefix) ? value.substring(prefix.length(), value.length() - 1) : value;
    }
}
