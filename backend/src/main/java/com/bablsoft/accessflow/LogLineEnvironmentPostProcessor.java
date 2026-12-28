package com.bablsoft.accessflow;

import ch.qos.logback.classic.PatternLayout;
import ch.qos.logback.core.pattern.DynamicConverter;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Has the log print messages through {@link LineSafeMessageConverter} and stack traces through
 * {@link OneLineThrowableProxyConverter}. Runs before Spring Boot sets logging up. The message
 * converter takes the place of logback's own under the three words a pattern names a message by,
 * so it serves every pattern, an operator's included. The stack trace converter is made known
 * under its own word, which is named as the default of {@code logging.exception-conversion-word}
 * in the same step, so that the word is never set without a converter behind it; the property is
 * added last, so a value an operator sets wins. The JSON formats of
 * {@code logging.structured.format.*} use no pattern and escape line breaks themselves.
 */
public class LogLineEnvironmentPostProcessor implements EnvironmentPostProcessor {

    static final String PROPERTY_SOURCE_NAME = "accessflow-log-line";
    static final String EXCEPTION_WORD_PROPERTY = "logging.exception-conversion-word";
    static final List<String> MESSAGE_WORDS = List.of("m", "msg", "message");

    private static final Supplier<DynamicConverter> MESSAGE = LineSafeMessageConverter::new;
    private static final Supplier<DynamicConverter> STACK_TRACE = OneLineThrowableProxyConverter::new;

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        // Logback's maps are plain ones that every pattern reads: written when a word is not
        // already ours, which after the first application context is never.
        var converters = PatternLayout.DEFAULT_CONVERTER_SUPPLIER_MAP;
        synchronized (converters) {
            for (var word : MESSAGE_WORDS) {
                if (converters.get(word) != MESSAGE) {
                    converters.put(word, MESSAGE);
                }
            }
            if (converters.get(OneLineThrowableProxyConverter.CONVERSION_WORD) != STACK_TRACE) {
                converters.put(OneLineThrowableProxyConverter.CONVERSION_WORD, STACK_TRACE);
            }
            // %prefix names its children by this map, and would print the message without its key.
            PatternLayout.CONVERTER_CLASS_TO_KEY_MAP.putIfAbsent(LineSafeMessageConverter.class.getName(), "message");
        }
        if (!environment.getPropertySources().contains(PROPERTY_SOURCE_NAME)) {
            environment.getPropertySources().addLast(new MapPropertySource(PROPERTY_SOURCE_NAME,
                    Map.of(EXCEPTION_WORD_PROPERTY, "%" + OneLineThrowableProxyConverter.CONVERSION_WORD)));
        }
    }
}
