package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiPaginationConfig;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.util.Optional;

/**
 * Maps a pagination config to and from its JSONB column (#980). A stored value that cannot be read, or
 * names no strategy, counts as no config: the call then runs as a single one instead of failing.
 */
@Component
@RequiredArgsConstructor
class ApiPaginationConfigCodec {

    private static final Logger log = LoggerFactory.getLogger(ApiPaginationConfigCodec.class);

    private final ObjectMapper objectMapper;

    String write(ApiPaginationConfig config) {
        return objectMapper.writeValueAsString(config);
    }

    /** {@code owner} names the row in the warning, so an operator can find an unusable config. */
    Optional<ApiPaginationConfig> read(String json, String owner) {
        if (json == null || json.isBlank()) {
            return Optional.empty();
        }
        try {
            var config = objectMapper.readValue(json, ApiPaginationConfig.class);
            if (config == null || config.strategy() == null) {
                log.warn("Ignoring the stored pagination config of {}: it has no strategy", owner);
                return Optional.empty();
            }
            return Optional.of(config);
        } catch (JacksonException ex) {
            log.warn("Ignoring the unreadable stored pagination config of {}: {}", owner, ex.getOriginalMessage());
            return Optional.empty();
        }
    }
}
