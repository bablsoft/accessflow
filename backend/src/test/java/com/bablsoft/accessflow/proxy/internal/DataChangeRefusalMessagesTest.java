package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.proxy.api.DataChangeUnrecordedReason;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.ResourceBundle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class DataChangeRefusalMessagesTest {

    @ParameterizedTest
    @EnumSource(mode = EnumSource.Mode.EXCLUDE, names = "READ_FAILED")
    void everyReasonASubmitterCanBeRefusedForHasAText(DataChangeUnrecordedReason reason) {
        assertThat(ResourceBundle.getBundle("i18n/messages")
                .containsKey(DataChangeRefusalMessages.key(reason))).isTrue();
    }

    @Test
    void aFailedReadNeverRefuses() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> DataChangeRefusalMessages.key(DataChangeUnrecordedReason.READ_FAILED));
    }
}
