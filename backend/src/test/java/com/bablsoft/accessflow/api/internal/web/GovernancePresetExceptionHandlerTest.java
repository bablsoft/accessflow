package com.bablsoft.accessflow.api.internal.web;

import com.bablsoft.accessflow.api.internal.GovernancePresetNotFoundException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.StaticMessageSource;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

class GovernancePresetExceptionHandlerTest {

    @AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    void anUnknownPresetIsALocalized404() {
        var messages = new StaticMessageSource();
        messages.addMessage("error.governance_preset_not_found", Locale.GERMAN, "nicht gefunden");
        LocaleContextHolder.setLocale(Locale.GERMAN);

        var problem = new GovernancePresetExceptionHandler(messages)
                .handleNotFound(new GovernancePresetNotFoundException("NOPE"));

        assertThat(problem.getStatus()).isEqualTo(404);
        assertThat(problem.getDetail()).isEqualTo("nicht gefunden");
        assertThat(problem.getProperties()).containsEntry("error", "GOVERNANCE_PRESET_NOT_FOUND")
                .containsKey("timestamp");
    }
}
