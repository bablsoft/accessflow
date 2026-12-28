package com.bablsoft.accessflow;

import ch.qos.logback.classic.PatternLayout;
import ch.qos.logback.classic.pattern.MessageConverter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;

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

    // Under the words logback itself knows a message by, so that no pattern has to ask for it.
    @Test
    void putsTheMessageConverterInPlaceOfLogbacksOwn() {
        // As logback has them before anything of the application's has run.
        for (var word : List.of("m", "msg", "message")) {
            PatternLayout.DEFAULT_CONVERTER_SUPPLIER_MAP.put(word, MessageConverter::new);
        }

        processor.postProcessEnvironment(new MockEnvironment(), new SpringApplication());

        for (var word : List.of("m", "msg", "message")) {
            assertThat(PatternLayout.DEFAULT_CONVERTER_SUPPLIER_MAP.get(word).get()).as(word)
                    .isInstanceOf(LineSafeMessageConverter.class);
        }
    }

    // Each word is looked at by itself, so one that something else replaced is put back by the
    // next application context, whatever the others hold.
    @Test
    void putsBackAWordThatWasReplacedSinceItLastRan() {
        processor.postProcessEnvironment(new MockEnvironment(), new SpringApplication());
        PatternLayout.DEFAULT_CONVERTER_SUPPLIER_MAP.put("msg", MessageConverter::new);

        processor.postProcessEnvironment(new MockEnvironment(), new SpringApplication());

        assertThat(PatternLayout.DEFAULT_CONVERTER_SUPPLIER_MAP.get("msg").get())
                .isInstanceOf(LineSafeMessageConverter.class);
    }

    // %prefix(%m) prints "message=" by looking its child's class up in this map.
    @Test
    void tellsLogbackWhichWordTheMessageConverterAnswersTo() {
        processor.postProcessEnvironment(new MockEnvironment(), new SpringApplication());

        assertThat(PatternLayout.CONVERTER_CLASS_TO_KEY_MAP)
                .containsEntry(LineSafeMessageConverter.class.getName(), "message");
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
