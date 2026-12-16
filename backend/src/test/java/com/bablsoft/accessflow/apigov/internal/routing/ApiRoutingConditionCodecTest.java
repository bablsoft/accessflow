package com.bablsoft.accessflow.apigov.internal.routing;

import com.bablsoft.accessflow.apigov.api.ApiRoutingConditions;
import com.bablsoft.accessflow.core.api.RiskLevel;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ApiRoutingConditionCodecTest {

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final ApiRoutingConditionCodec codec = new ApiRoutingConditionCodec(mapper);

    @Test
    void writesExactlyTheKeysTheEngineReads() {
        var json = codec.toJson(new ApiRoutingConditions(true, List.of("POST", "DELETE"),
                List.of("createInvoice"), RiskLevel.HIGH, true, 80));

        var node = mapper.readTree(json);
        assertThat(node.propertyNames()).containsExactlyInAnyOrder("write", "verbs", "operations",
                "minRiskLevel", "budgetExhausted", "minBudgetUsedPercent");
        assertThat(node.get("write").booleanValue()).isTrue();
        assertThat(node.get("verbs").get(1).stringValue()).isEqualTo("DELETE");
        assertThat(node.get("operations").get(0).stringValue()).isEqualTo("createInvoice");
        assertThat(node.get("minRiskLevel").stringValue()).isEqualTo("HIGH");
        assertThat(node.get("budgetExhausted").booleanValue()).isTrue();
        assertThat(node.get("minBudgetUsedPercent").intValue()).isEqualTo(80);
    }

    @Test
    void omitsUnsetComponents() {
        assertThat(codec.toJson(ApiRoutingConditions.NONE)).isEqualTo("{}");
        assertThat(codec.toJson(null)).isEqualTo("{}");
    }

    @Test
    void keepsAnExplicitFalse() {
        var json = codec.toJson(new ApiRoutingConditions(false, null, null, null, false, null));

        assertThat(mapper.readTree(json).get("write").booleanValue()).isFalse();
        assertThat(mapper.readTree(json).get("budgetExhausted").booleanValue()).isFalse();
    }

    @Test
    void roundTrips() {
        var conditions = new ApiRoutingConditions(false, List.of("GET"), List.of("listPets", "getPet"),
                RiskLevel.MEDIUM, false, 50);

        var decoded = codec.fromJson(codec.toJson(conditions));

        assertThat(decoded.conditions()).isEqualTo(conditions);
        assertThat(decoded.unknownKeys()).isEmpty();
    }

    @Test
    void blankOrNullBlobIsUnconstrained() {
        assertThat(codec.fromJson(null).conditions()).isEqualTo(ApiRoutingConditions.NONE);
        assertThat(codec.fromJson("  ").conditions()).isEqualTo(ApiRoutingConditions.NONE);
        assertThat(codec.fromJson("{}").unknownKeys()).isEmpty();
    }

    @Test
    void reportsAMisspelledKey() {
        var decoded = codec.fromJson("{\"wirte\":true,\"verbs\":[\"POST\"]}");

        assertThat(decoded.unknownKeys()).containsExactly("wirte");
        assertThat(decoded.conditions().write()).isNull();
        assertThat(decoded.conditions().verbs()).containsExactly("POST");
    }

    @Test
    void reportsKnownKeysOfTheWrongShape() {
        var decoded = codec.fromJson("""
                {"write":"yes","verbs":"POST","operations":[1],"minRiskLevel":"SEVERE",
                 "budgetExhausted":1,"minBudgetUsedPercent":"80"}
                """);

        assertThat(decoded.unknownKeys()).containsExactlyInAnyOrder("write", "verbs", "operations",
                "minRiskLevel", "budgetExhausted", "minBudgetUsedPercent");
        assertThat(decoded.conditions()).isEqualTo(ApiRoutingConditions.NONE);
    }

    @Test
    void reportsANonTextRiskLevelAndAFractionalPercent() {
        var decoded = codec.fromJson("{\"minRiskLevel\":3,\"minBudgetUsedPercent\":80.5}");

        assertThat(decoded.unknownKeys()).containsExactlyInAnyOrder("minRiskLevel", "minBudgetUsedPercent");
    }

    @Test
    void readsALowerCaseRiskLevelAsTheEngineDoes() {
        assertThat(codec.fromJson("{\"minRiskLevel\":\"high\"}").conditions().minRiskLevel())
                .isEqualTo(RiskLevel.HIGH);
    }

    @Test
    void unparseableOrNonObjectBlobIsReportedWhole() {
        assertThat(codec.fromJson("{not json").unknownKeys())
                .containsExactly(ApiRoutingConditionCodec.WHOLE_BLOB);
        assertThat(codec.fromJson("[1,2]").unknownKeys())
                .containsExactly(ApiRoutingConditionCodec.WHOLE_BLOB);
        assertThat(codec.fromJson("{not json").conditions()).isEqualTo(ApiRoutingConditions.NONE);
    }
}
