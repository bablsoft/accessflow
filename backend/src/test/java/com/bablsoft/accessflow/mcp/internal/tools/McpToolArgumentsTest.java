package com.bablsoft.accessflow.mcp.internal.tools;

import com.bablsoft.accessflow.core.api.QueryStatus;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class McpToolArgumentsTest {

    @Test
    void parsesAnyCaseAndTrims() {
        assertThat(McpToolArguments.parseEnum(QueryStatus.class, "status", " approved "))
                .isEqualTo(QueryStatus.APPROVED);
    }

    @Test
    void blankMeansAbsent() {
        assertThat(McpToolArguments.parseEnum(QueryStatus.class, "status", null)).isNull();
        assertThat(McpToolArguments.parseEnum(QueryStatus.class, "status", " ")).isNull();
    }

    @Test
    void unknownValueNamesTheArgumentAndTheValue() {
        assertThatThrownBy(() -> McpToolArguments.parseEnum(QueryStatus.class, "status", "NOPE"))
                .isInstanceOfSatisfying(McpToolException.class, ex -> {
                    assertThat(ex.code()).isEqualTo("validation_failed");
                    assertThat(ex.messageKey()).isEqualTo("error.mcp.argument_unknown_value");
                    assertThat(ex.args()).containsExactly("status", "NOPE");
                });
    }
}
