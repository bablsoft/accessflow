package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiMaskingMatcherType;
import com.bablsoft.accessflow.apigov.api.ResolvedApiMask;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ApiResponseMaskerTest {

    private final ApiResponseMasker masker = new ApiResponseMasker(JsonMapper.builder().build());

    private static ResolvedApiMask mask(ApiMaskingMatcherType type, String fieldRef,
                                        MaskingStrategy strategy, Map<String, String> params) {
        return new ResolvedApiMask(UUID.randomUUID(), type, null, fieldRef, strategy, params);
    }

    @Test
    void masksNestedDotPathLeaf() {
        var body = "{\"user\":{\"name\":\"Ada\",\"email\":\"ada@example.com\"}}";

        var masked = masker.mask(body, List.of("user.email"));

        assertThat(masked).contains("\"name\":\"Ada\"").contains("\"email\":\"***\"");
    }

    @Test
    void masksAcrossArrayElements() {
        var body = "{\"items\":[{\"ssn\":\"111\"},{\"ssn\":\"222\"}]}";

        var masked = masker.mask(body, List.of("items.ssn"));

        assertThat(masked).contains("\"ssn\":\"***\"").doesNotContain("111").doesNotContain("222");
    }

    @Test
    void masksWholeSubtreeWhenPathTargetsObject() {
        var body = "{\"profile\":{\"a\":\"1\",\"b\":\"2\"}}";

        var masked = masker.mask(body, List.of("profile"));

        assertThat(masked).contains("\"a\":\"***\"").contains("\"b\":\"***\"");
    }

    @Test
    void aBodyThatIsNotJsonIsRedactedUnderARestrictedField() {
        assertThat(masker.mask("plain text", List.of("a")))
                .isEqualTo(ApiResponseMasker.REDACTED_BODY);
    }

    @Test
    void emptyPathsReturnBodyUnchanged() {
        var body = "{\"a\":\"1\"}";
        assertThat(masker.mask(body, List.of())).isEqualTo(body);
        assertThat(masker.mask(body, null)).isEqualTo(body);
    }

    @Test
    void jsonPathAppliesPartialStrategy() {
        var body = "{\"user\":{\"ssn\":\"123456789\"}}";

        var masked = masker.mask(body, "application/json", List.of(
                mask(ApiMaskingMatcherType.JSON_PATH, "user.ssn", MaskingStrategy.PARTIAL,
                        Map.of("visible_suffix", "4"))));

        assertThat(masked).contains("6789").doesNotContain("12345");
    }

    @Test
    void schemaFieldBehavesAsJsonDotPath() {
        var body = "{\"email\":\"ada@example.com\"}";

        var masked = masker.mask(body, "application/json", List.of(
                new ResolvedApiMask(UUID.randomUUID(), ApiMaskingMatcherType.SCHEMA_FIELD,
                        "getUser", "email", MaskingStrategy.FULL, Map.of())));

        assertThat(masked).contains("\"email\":\"***\"");
    }

    @Test
    void regexMasksCapturingGroup() {
        var body = "{\"card\":\"4111111111111111\"}";

        var masked = masker.mask(body, "application/json", List.of(
                mask(ApiMaskingMatcherType.REGEX, "\"card\":\"(\\d+)\"", MaskingStrategy.FULL, Map.of())));

        assertThat(masked).contains("\"card\":\"***\"").doesNotContain("4111");
    }

    @Test
    void regexMasksWholeMatchWhenNoGroup() {
        var body = "token=abc123 end";

        var masked = masker.mask(body, "text/plain", List.of(
                mask(ApiMaskingMatcherType.REGEX, "abc123", MaskingStrategy.FULL, Map.of())));

        assertThat(masked).isEqualTo("token=*** end");
    }

    @Test
    void xmlPathMasksMatchedElement() {
        var body = "<account><ssn>111-22-3333</ssn><name>Ada</name></account>";

        var masked = masker.mask(body, "application/xml", List.of(
                mask(ApiMaskingMatcherType.XML_PATH, "//ssn", MaskingStrategy.FULL, Map.of())));

        assertThat(masked).contains("<ssn>***</ssn>").contains("<name>Ada</name>");
    }

    private static final String SOAP_BODY = "<soap:Envelope xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\""
            + " xmlns:ns2=\"urn:hr\"><soap:Body><ns2:getUserResponse><ns2:name>Ada</ns2:name>"
            + "<ns2:ssn>123-45-6789</ns2:ssn></ns2:getUserResponse></soap:Body></soap:Envelope>";

    @Test
    void anUnprefixedStepMasksAPrefixedElement() {
        // A prefixed step cannot be saved, so //ssn is how an admin names this field.
        var masked = masker.mask(SOAP_BODY, "text/xml", List.of(
                mask(ApiMaskingMatcherType.XML_PATH, "//ssn", MaskingStrategy.FULL, Map.of())));

        assertThat(masked).doesNotContain("123-45-6789").contains("<ns2:ssn>***</ns2:ssn>")
                .contains("<ns2:name>Ada</ns2:name>").contains("xmlns:ns2=\"urn:hr\"");
    }

    @Test
    void aPathOfUnprefixedStepsMasksPrefixedElements() {
        var masked = masker.mask(SOAP_BODY, "text/xml", List.of(mask(ApiMaskingMatcherType.XML_PATH,
                "/Envelope/Body/getUserResponse/ssn", MaskingStrategy.FULL, Map.of())));

        assertThat(masked).doesNotContain("123-45-6789").contains("<ns2:name>Ada</ns2:name>");
    }

    @Test
    void anElementInADefaultNamespaceIsStillMasked() {
        var body = "<user xmlns=\"urn:hr\"><name>Ada</name><ssn>123-45-6789</ssn></user>";

        var masked = masker.mask(body, "application/xml", List.of(
                mask(ApiMaskingMatcherType.XML_PATH, "/user/ssn", MaskingStrategy.FULL, Map.of())));

        assertThat(masked).doesNotContain("123-45-6789").contains("<name>Ada</name>")
                .contains("xmlns=\"urn:hr\"");
    }

    @Test
    void aStepThatNamesThePrefixedElementThroughNameStillWorks() {
        var masked = masker.mask(SOAP_BODY, "text/xml", List.of(mask(ApiMaskingMatcherType.XML_PATH,
                "//*[name()='ns2:ssn']", MaskingStrategy.FULL, Map.of())));

        assertThat(masked).doesNotContain("123-45-6789").contains("<ns2:name>Ada</ns2:name>");
    }

    @Test
    void aPrefixedAttributeIsMaskedByItsLocalName() {
        var body = "<a:user xmlns:a=\"urn:hr\" a:card=\"4111111111111111\" id=\"7\"><a:name>Ada</a:name></a:user>";

        var masked = masker.mask(body, "application/xml", List.of(
                mask(ApiMaskingMatcherType.XML_PATH, "//user/@card", MaskingStrategy.FULL, Map.of())));

        assertThat(masked).doesNotContain("4111111111111111").contains("id=\"7\"")
                .contains("<a:name>Ada</a:name>");
    }

    @Test
    void anElementMatchedBothWaysIsMaskedOnce() {
        var body = "<r><card>4111111111111111</card><x:card xmlns:x=\"urn:x\">5500000000000004</x:card></r>";

        var masked = masker.mask(body, "application/xml", List.of(mask(ApiMaskingMatcherType.XML_PATH,
                "//card", MaskingStrategy.PARTIAL, Map.of("visible_suffix", "4"))));

        // Masked twice, the first card would lose its visible suffix.
        assertThat(masked).contains("1111</card>").contains("0004</x:card>")
                .doesNotContain("4111111111111111").doesNotContain("5500000000000004");
    }

    @Test
    void twoPrefixedAttributesOfOneLocalNameRedactTheWholeBody() {
        var body = "<user xmlns:a=\"urn:a\" xmlns:b=\"urn:b\" a:card=\"4111111111111111\""
                + " b:card=\"5500000000000004\"/>";

        var masked = masker.mask(body, "application/xml", List.of(
                mask(ApiMaskingMatcherType.XML_PATH, "//ssn", MaskingStrategy.FULL, Map.of())));

        assertThat(masked).isEqualTo(ApiResponseMasker.REDACTED_BODY);
    }

    @Test
    void aPrefixedAndAnUnprefixedAttributeOfOneNameAreBothMasked() {
        var body = "<user xmlns:a=\"urn:a\" a:card=\"4111111111111111\" card=\"5500000000000004\" id=\"7\"/>";

        var masked = masker.mask(body, "application/xml", List.of(
                mask(ApiMaskingMatcherType.XML_PATH, "//@card", MaskingStrategy.FULL, Map.of())));

        assertThat(masked).doesNotContain("4111111111111111").doesNotContain("5500000000000004")
                .contains("id=\"7\"");
    }

    // ── Which policies matched ────────────────────────────────────────────────

    @Test
    void onlyThePoliciesThatMaskedSomethingAreReported() {
        var hit = mask(ApiMaskingMatcherType.JSON_PATH, "data.user.ssn", MaskingStrategy.FULL, Map.of());
        var miss = mask(ApiMaskingMatcherType.JSON_PATH, "data.user.card", MaskingStrategy.FULL, Map.of());
        var regexHit = mask(ApiMaskingMatcherType.REGEX, "Ada", MaskingStrategy.FULL, Map.of());
        var regexMiss = mask(ApiMaskingMatcherType.REGEX, "\\d{16}", MaskingStrategy.FULL, Map.of());

        var masked = masker.maskAndReport("{\"data\":{\"user\":{\"ssn\":\"123\",\"name\":\"Ada\"}}}",
                "application/json", List.of(hit, miss, regexHit, regexMiss), null);

        assertThat(masked.body()).doesNotContain("123").doesNotContain("Ada");
        assertThat(masked.matchedPolicyIds()).containsExactly(hit.policyId(), regexHit.policyId());
    }

    @Test
    void aRenamedKeyIsNotReportedAsMasked() {
        var policy = mask(ApiMaskingMatcherType.JSON_PATH, "data.user.ssn", MaskingStrategy.FULL, Map.of());

        var masked = masker.maskAndReport("{\"data\":{\"user\":{\"s\":\"123\"}}}", "application/json",
                List.of(policy), null);

        assertThat(masked.matchedPolicyIds()).isEmpty();
    }

    @Test
    void anXmlPolicyIsReportedOnlyWhenItMatched() {
        var hit = mask(ApiMaskingMatcherType.XML_PATH, "//ssn", MaskingStrategy.FULL, Map.of());
        var miss = mask(ApiMaskingMatcherType.XML_PATH, "//card", MaskingStrategy.FULL, Map.of());

        var masked = masker.maskAndReport("<a><ssn>1</ssn></a>", "application/xml", List.of(hit, miss), null);

        assertThat(masked.matchedPolicyIds()).containsExactly(hit.policyId());
    }

    @Test
    void aWholeBodyRedactionReportsEveryPolicyAndALegacyFieldReportsNone() {
        var broken = mask(ApiMaskingMatcherType.REGEX, "(", MaskingStrategy.FULL, Map.of());
        var other = mask(ApiMaskingMatcherType.JSON_PATH, "nowhere", MaskingStrategy.FULL, Map.of());

        var redacted = masker.maskAndReport("{\"a\":1}", "application/json", List.of(broken, other), null);
        var legacy = masker.maskAndReport("{\"a\":1}", "application/json",
                List.of(ResolvedApiMask.legacyRestrictedField("a")), null);

        assertThat(redacted.body()).isEqualTo(ApiResponseMasker.REDACTED_BODY);
        assertThat(redacted.matchedPolicyIds()).containsExactlyInAnyOrder(broken.policyId(), other.policyId());
        assertThat(legacy.body()).contains("***");
        assertThat(legacy.matchedPolicyIds()).isEmpty();
        assertThat(masker.maskAndReport(null, null, List.of(other), null).matchedPolicyIds()).isEmpty();
    }

    @Test
    void redactWholeReplacesTheBodyAndReportsEveryPolicy() {
        var first = mask(ApiMaskingMatcherType.JSON_PATH, "a", MaskingStrategy.FULL, Map.of());
        var second = mask(ApiMaskingMatcherType.XML_PATH, "//b", MaskingStrategy.FULL, Map.of());

        var redacted = masker.redactWhole(List.of(first, ResolvedApiMask.legacyRestrictedField("c"), second));

        assertThat(redacted.body()).isEqualTo(ApiResponseMasker.REDACTED_BODY);
        assertThat(redacted.matchedPolicyIds()).containsExactly(first.policyId(), second.policyId());
    }

    @Test
    void xmlDetectedByLeadingAngleBracketWithoutContentType() {
        var body = "<account><ssn>111</ssn></account>";

        var masked = masker.mask(body, null, List.of(
                mask(ApiMaskingMatcherType.XML_PATH, "//ssn", MaskingStrategy.FULL, Map.of())));

        assertThat(masked).contains("<ssn>***</ssn>");
    }

    @Test
    void invalidRegexRedactsWholeBodyInsteadOfSkippingThePolicy() {
        var body = "{\"a\":\"secret-1\",\"card\":\"4111111111111111\"}";

        var masked = masker.mask(body, "application/json", List.of(
                mask(ApiMaskingMatcherType.REGEX, "\"card\":\"(\\d+)\"", MaskingStrategy.FULL, Map.of()),
                mask(ApiMaskingMatcherType.REGEX, "[unclosed", MaskingStrategy.FULL, Map.of())));

        assertThat(masked).isEqualTo(ApiResponseMasker.REDACTED_BODY)
                .doesNotContain("secret-1").doesNotContain("4111");
    }

    @Test
    void unparseableXmlWithXmlMasksIsRedacted() {
        var body = "<broken><ssn>111-22-3333</ssn>";

        var masked = masker.mask(body, "application/xml", List.of(
                mask(ApiMaskingMatcherType.XML_PATH, "//ssn", MaskingStrategy.FULL, Map.of())));

        assertThat(masked).isEqualTo(ApiResponseMasker.REDACTED_BODY).doesNotContain("111-22-3333");
    }

    @Test
    void invalidXPathAlongsideValidOneRedactsWholeBody() {
        var body = "<account><ssn>111-22-3333</ssn><card>4111111111111111</card></account>";

        var masked = masker.mask(body, "application/xml", List.of(
                mask(ApiMaskingMatcherType.XML_PATH, "//ssn", MaskingStrategy.FULL, Map.of()),
                mask(ApiMaskingMatcherType.XML_PATH, "//card[", MaskingStrategy.FULL, Map.of())));

        assertThat(masked).isEqualTo(ApiResponseMasker.REDACTED_BODY)
                .doesNotContain("111-22-3333").doesNotContain("4111");
    }

    @Test
    void xPathNotSelectingNodesRedactsWholeBody() {
        var body = "<account><ssn>111-22-3333</ssn></account>";

        var masked = masker.mask(body, "application/xml", List.of(
                mask(ApiMaskingMatcherType.XML_PATH, "count(//ssn)", MaskingStrategy.FULL, Map.of())));

        assertThat(masked).isEqualTo(ApiResponseMasker.REDACTED_BODY).doesNotContain("111-22-3333");
    }

    @Test
    void validXPathsAreEachAppliedIndependently() {
        var body = "<account><ssn>111-22-3333</ssn><card>4111111111111111</card><name>Ada</name></account>";

        var masked = masker.mask(body, "application/xml", List.of(
                mask(ApiMaskingMatcherType.XML_PATH, "//ssn", MaskingStrategy.FULL, Map.of()),
                mask(ApiMaskingMatcherType.XML_PATH, "//missing", MaskingStrategy.FULL, Map.of()),
                mask(ApiMaskingMatcherType.XML_PATH, "//card", MaskingStrategy.PARTIAL,
                        Map.of("visible_suffix", "4"))));

        assertThat(masked).contains("<ssn>***</ssn>").contains("1111</card>").contains("<name>Ada</name>")
                .doesNotContain("111-22-3333").doesNotContain("411111");
    }

    @Test
    void xmlPathMasksAttributeValue() {
        var body = "<account ssn=\"111-22-3333\"><name>Ada</name></account>";

        var masked = masker.mask(body, "text/xml", List.of(
                mask(ApiMaskingMatcherType.XML_PATH, "/account/@ssn", MaskingStrategy.FULL, Map.of())));

        assertThat(masked).contains("ssn=\"***\"").doesNotContain("111-22-3333");
    }

    /** The submitter picks the format where the API negotiates it; the masks must not be skipped. */
    @Test
    void aBodyInTheFormatNoStructuralMaskTargetsIsRedacted() {
        var jsonMask = mask(ApiMaskingMatcherType.JSON_PATH, "ssn", MaskingStrategy.FULL, Map.of());
        var xmlMask = mask(ApiMaskingMatcherType.XML_PATH, "//ssn", MaskingStrategy.FULL, Map.of());

        assertThat(masker.mask("<user><ssn>111-22-3333</ssn></user>", "application/xml",
                List.of(jsonMask))).isEqualTo(ApiResponseMasker.REDACTED_BODY);
        assertThat(masker.mask("{\"ssn\":\"111-22-3333\"}", "application/json",
                List.of(xmlMask))).isEqualTo(ApiResponseMasker.REDACTED_BODY);
    }

    @Test
    void aConnectorWithMasksForBothFormatsAppliesTheOnesThatFit() {
        var masks = List.of(
                mask(ApiMaskingMatcherType.JSON_PATH, "ssn", MaskingStrategy.FULL, Map.of()),
                mask(ApiMaskingMatcherType.XML_PATH, "//ssn", MaskingStrategy.FULL, Map.of()));

        assertThat(masker.mask("{\"ssn\":\"111-22-3333\"}", "application/json", masks))
                .isEqualTo("{\"ssn\":\"***\"}");
        assertThat(masker.mask("<user><ssn>111-22-3333</ssn></user>", "application/xml", masks))
                .contains("<ssn>***</ssn>").doesNotContain("111-22-3333");
    }

    /** CSV, YAML or text from an API that honours the submitter's {@code Accept} header. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "'id,name,ssn\n7,Ada,111-22-3333' | text/csv",
        "'ssn: 111-22-3333' | application/yaml",
        "'ssn 111-22-3333' | text/plain",
        "'ssn=111-22-3333&name=Ada' | application/x-www-form-urlencoded",
        "'\"id\",\"ssn\"\n7,111-22-3333' | ",
        "'7,Ada,111-22-3333' | "})
    void aBodyThatIsNeitherJsonNorXmlIsRedactedUnderAStructuralMask(String body,
                                                                    String contentType) {
        var jsonMask = mask(ApiMaskingMatcherType.JSON_PATH, "ssn", MaskingStrategy.FULL, Map.of());
        var schemaMask =
                mask(ApiMaskingMatcherType.SCHEMA_FIELD, "ssn", MaskingStrategy.FULL, Map.of());
        var xmlMask = mask(ApiMaskingMatcherType.XML_PATH, "//ssn", MaskingStrategy.FULL, Map.of());

        for (var structural : List.of(jsonMask, schemaMask, xmlMask)) {
            assertThat(masker.mask(body, contentType, List.of(structural)))
                    .isEqualTo(ApiResponseMasker.REDACTED_BODY);
        }
        assertThat(masker.mask(body, contentType, List.of(ResolvedApiMask.legacyRestrictedField("ssn"))))
                .isEqualTo(ApiResponseMasker.REDACTED_BODY);
    }

    @Test
    void aRegexMaskDoesNotStandInForAStructuralOneOnSuchABody() {
        var body = "id,name,ssn\n7,Ada,111-22-3333";

        var masked = masker.maskAndReport(body, "text/csv", List.of(
                mask(ApiMaskingMatcherType.JSON_PATH, "name", MaskingStrategy.FULL, Map.of()),
                mask(ApiMaskingMatcherType.REGEX, "\\d{3}-\\d{2}-\\d{4}", MaskingStrategy.FULL,
                        Map.of())), null);

        assertThat(masked.body()).isEqualTo(ApiResponseMasker.REDACTED_BODY);
        assertThat(masked.matchedPolicyIds()).hasSize(2);
    }

    @Test
    void aBodyThatIsNeitherFormatIsLeftToTheRegexMasksWhenNoStructuralMaskApplies() {
        var regex = mask(ApiMaskingMatcherType.REGEX, "\\d{3}-\\d{2}-\\d{4}", MaskingStrategy.FULL,
                Map.of());

        assertThat(masker.mask("id,name,ssn\n7,Ada,111-22-3333", "text/csv", List.of(regex)))
                .isEqualTo("id,name,ssn\n7,Ada,***");
        assertThat(masker.mask("{\"ssn\":\"1\"}", "application/json", List.of(
                mask(ApiMaskingMatcherType.REGEX, "\"ssn\":\"(\\d+)\"", MaskingStrategy.FULL,
                        Map.of())))).isEqualTo("{\"ssn\":\"***\"}");
    }

    @Test
    void aBodyWithoutAnyMaskIsReturnedAsReceivedWhateverItsFormat() {
        assertThat(masker.mask("id,name,ssn\n7,Ada,111-22-3333", "text/csv", List.of()))
                .isEqualTo("id,name,ssn\n7,Ada,111-22-3333");
    }

    @Test
    void truncatedJsonWithJsonMasksIsRedacted() {
        var body = "{\"user\":{\"email\":\"ada@example.com\",\"ssn\":\"1234";

        var masked = masker.mask(body, "application/json", List.of(
                mask(ApiMaskingMatcherType.JSON_PATH, "user.ssn", MaskingStrategy.FULL, Map.of())));

        assertThat(masked).isEqualTo(ApiResponseMasker.REDACTED_BODY).doesNotContain("ada@example.com");
    }

    @Test
    void malformedJsonDetectedByLeadingBraceWithoutContentTypeIsRedacted() {
        var body = "[{\"ssn\":\"111\"},";

        var masked = masker.mask(body, null, List.of(ResolvedApiMask.legacyRestrictedField("ssn")));

        assertThat(masked).isEqualTo(ApiResponseMasker.REDACTED_BODY);
    }

    @Test
    void nullAndEmptyMasksReturnBodyUnchanged() {
        var body = "{\"a\":\"1\"}";
        assertThat(masker.mask(body, "application/json", null)).isEqualTo(body);
        assertThat(masker.mask(body, "application/json", List.of())).isEqualTo(body);
        assertThat(masker.mask(null, "application/json",
                List.of(mask(ApiMaskingMatcherType.JSON_PATH, "a", MaskingStrategy.FULL, Map.of())))).isNull();
    }

    @Test
    void nullifyYieldsJsonNull() {
        var body = "{\"user\":{\"ssn\":\"123456789\"}}";

        var masked = masker.mask(body, "application/json", List.of(
                mask(ApiMaskingMatcherType.JSON_PATH, "user.ssn", MaskingStrategy.NULLIFY, Map.of())));

        assertThat(masked).contains("\"ssn\":null").doesNotContain("123456789");
    }

    @Test
    void nullifyInsideRegexBodyBecomesEmptyText() {
        var body = "token=abc123 end";

        var masked = masker.mask(body, "text/plain", List.of(
                mask(ApiMaskingMatcherType.REGEX, "abc123", MaskingStrategy.NULLIFY, Map.of())));

        assertThat(masked).isEqualTo("token= end");
    }

    @Test
    void nullifyInsideRegexCapturingGroupKeepsSurroundingText() {
        var body = "{\"card\":\"4111111111111111\"}";

        var masked = masker.mask(body, "text/plain", List.of(
                mask(ApiMaskingMatcherType.REGEX, "\"card\":\"(\\d+)\"", MaskingStrategy.NULLIFY,
                        Map.of())));

        assertThat(masked).isEqualTo("{\"card\":\"\"}");
    }

    @Test
    void nullifyEmptiesXmlElement() {
        var body = "<user><ssn>123456789</ssn></user>";

        var masked = masker.mask(body, "application/xml", List.of(
                mask(ApiMaskingMatcherType.XML_PATH, "//ssn", MaskingStrategy.NULLIFY, Map.of())));

        assertThat(masked).doesNotContain("123456789");
    }

    @Test
    void extremeNumericValueInXmlKeepsEveryOtherFieldMasked() {
        var body = "<user><ssn>123456789</ssn><salary>1E+999999999</salary></user>";

        var masked = masker.mask(body, "application/xml", List.of(
                mask(ApiMaskingMatcherType.XML_PATH, "//salary", MaskingStrategy.NUMERIC_BUCKET,
                        Map.of("bucket_size", "10000")),
                mask(ApiMaskingMatcherType.XML_PATH, "//ssn", MaskingStrategy.FULL, Map.of())));

        assertThat(masked).doesNotContain("123456789").doesNotContain("1E+999999999");
    }

    @Test
    void keepFirstAppliesToJsonLeaf() {
        var body = "{\"phone\":\"0912345678\"}";

        var masked = masker.mask(body, "application/json", List.of(
                mask(ApiMaskingMatcherType.JSON_PATH, "phone", MaskingStrategy.KEEP_FIRST,
                        Map.of("visible_prefix", "4"))));

        assertThat(masked).contains("\"phone\":\"0912******\"");
    }

    @Test
    void legacyRestrictedFieldHelperFullMasks() {
        var body = "{\"ssn\":\"123\"}";

        var masked = masker.mask(body, "application/json",
                List.of(ResolvedApiMask.legacyRestrictedField("ssn")));

        assertThat(masked).contains("\"ssn\":\"***\"");
    }

    // ---- #980: items lifted out of their page envelope ----

    private static final String MERGED = "[{\"email\":\"a@x.io\",\"name\":\"Ada\"},{\"email\":\"b@x.io\",\"name\":\"Bob\"}]";

    private String maskMerged(String fieldRef, String itemsPath) {
        return masker.mask(MERGED, "application/json",
                List.of(mask(ApiMaskingMatcherType.JSON_PATH, fieldRef, MaskingStrategy.FULL, Map.of())),
                itemsPath);
    }

    @Test
    void aPathWrittenForOnePageStillMasksTheMergedItems() {
        assertThat(maskMerged("data.email", "data")).doesNotContain("@x.io").contains("Ada").contains("Bob");
        assertThat(maskMerged("result.data.email", "result.data")).doesNotContain("@x.io").contains("Ada");
    }

    @Test
    void aPathToTheItemArrayOrAboveItMasksEveryLeaf() {
        for (var path : List.of("result.data", "result")) {
            assertThat(maskMerged(path, "result.data")).as(path)
                    .doesNotContain("@x.io").doesNotContain("Ada").doesNotContain("Bob");
        }
    }

    @Test
    void scalarElementsOfAnArrayAreMaskedToo() {
        var masks = List.of(mask(ApiMaskingMatcherType.JSON_PATH, "data", MaskingStrategy.FULL, Map.of()));

        assertThat(masker.mask("{\"data\":[\"a@x.io\",null,[7]]}", "application/json", masks))
                .isEqualTo("{\"data\":[\"***\",null,[\"***\"]]}");
        assertThat(masker.mask("[\"a@x.io\",\"b@x.io\"]", "application/json", masks, "data"))
                .isEqualTo("[\"***\",\"***\"]");
        assertThat(masker.mask("[{\"emails\":[\"a@x.io\"]}]", "application/json", masks, "data"))
                .isEqualTo("[{\"emails\":[\"***\"]}]");
    }

    @Test
    void aTrailingDotDoesNotTurnAPathToTheItemsIntoANoOp() {
        assertThat(maskMerged("data.", "data")).doesNotContain("@x.io").doesNotContain("Ada");
    }

    @Test
    void aPathRelativeToTheItemsAlsoApplies() {
        assertThat(maskMerged("email", "data")).doesNotContain("@x.io").contains("Ada");
    }

    @Test
    void aPathThatOnlySharesAPrefixWithTheItemsPathMasksNothing() {
        assertThat(maskMerged("database.email", "data")).isEqualTo(MERGED);
        assertThat(maskMerged("dat", "data")).isEqualTo(MERGED);
        assertThat(maskMerged("meta.email", "data")).isEqualTo(MERGED);
    }

    @Test
    void withoutAnItemsPathNothingIsRewritten() {
        assertThat(maskMerged("data.email", null)).isEqualTo(MERGED);
    }
}
