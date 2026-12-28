package com.bablsoft.accessflow;

import ch.qos.logback.classic.PatternLayout;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.util.Map;

/**
 * Has the log print stack traces through {@link OneLineThrowableProxyConverter}. Runs before
 * Spring Boot sets logging up: it makes the converter known to logback under its word and names
 * that word as the default of {@code logging.exception-conversion-word}, the two together so
 * that the word is never set without a converter behind it. The property is added last, so a
 * value an operator sets wins; the JSON formats of {@code logging.structured.format.*} use no
 * pattern and escape line breaks themselves.
 */
public class LogLineEnvironmentPostProcessor implements EnvironmentPostProcessor {

    static final String PROPERTY_SOURCE_NAME = "accessflow-log-line";
    static final String EXCEPTION_WORD_PROPERTY = "logging.exception-conversion-word";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        // Logback's map is a plain one that every pattern reads: written once, not per context.
        synchronized (PatternLayout.DEFAULT_CONVERTER_SUPPLIER_MAP) {
            PatternLayout.DEFAULT_CONVERTER_SUPPLIER_MAP.putIfAbsent(OneLineThrowableProxyConverter.CONVERSION_WORD,
                    OneLineThrowableProxyConverter::new);
        }
        if (!environment.getPropertySources().contains(PROPERTY_SOURCE_NAME)) {
            environment.getPropertySources().addLast(new MapPropertySource(PROPERTY_SOURCE_NAME,
                    Map.of(EXCEPTION_WORD_PROPERTY, "%" + OneLineThrowableProxyConverter.CONVERSION_WORD)));
        }
    }
}
