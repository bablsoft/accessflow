package com.bablsoft.accessflow;

import ch.qos.logback.classic.PatternLayout;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

class LogLineEnvironmentPostProcessorTest {

    private final LogLineEnvironmentPostProcessor processor = new LogLineEnvironmentPostProcessor();

    // The word and the converter behind it come together: a word logback does not know prints a
    // parser error where the stack trace should be.
    @Test
    void namesTheConverterAndMakesItKnownToLogback() {
        // Any application context started earlier in this JVM has put it there already.
        PatternLayout.DEFAULT_CONVERTER_SUPPLIER_MAP.remove(OneLineThrowableProxyConverter.CONVERSION_WORD);
        var environment = new MockEnvironment();

        processor.postProcessEnvironment(environment, new SpringApplication());

        assertThat(environment.getProperty("logging.exception-conversion-word")).isEqualTo("%lineSafeEx");
        assertThat(PatternLayout.DEFAULT_CONVERTER_SUPPLIER_MAP.get("lineSafeEx").get())
                .isInstanceOf(OneLineThrowableProxyConverter.class);
    }

    @Test
    void leavesAWordTheOperatorSet() {
        var environment = new MockEnvironment().withProperty("logging.exception-conversion-word", "%rEx");

        processor.postProcessEnvironment(environment, new SpringApplication());
        processor.postProcessEnvironment(environment, new SpringApplication());

        assertThat(environment.getProperty("logging.exception-conversion-word")).isEqualTo("%rEx");
        assertThat(environment.getPropertySources().stream()
                .filter(source -> source.getName().equals(LogLineEnvironmentPostProcessor.PROPERTY_SOURCE_NAME)))
                .hasSize(1);
    }
}
