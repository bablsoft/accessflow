package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiOperation;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.internal.ApiOperationMatcher.SentCall;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ApiOperationMatcherTest {

    private static final String BASE = "https://api.test/v1";
    private static final ApiOperation GET_CUSTOMER =
            new ApiOperation("getCustomer", "GET", "/customers/{id}", null, false, null, null);
    private static final ApiOperation USERS =
            new ApiOperation("users", "query", "users", null, false, null, null);
    private static final ApiOperation GET_USER =
            new ApiOperation("GetUser", "GetUser", "GetUser", null, false, null, null);

    private static SentCall rest(String verb, String path) {
        return new SentCall(BASE, verb, path, Map.of(), Map.of(), ApiBodyType.NONE, null, null);
    }

    private static SentCall graphQl(String body) {
        return new SentCall(BASE, "query", "", Map.of(), Map.of(), ApiBodyType.RAW, null, body);
    }

    private static SentCall soap(String body, Map<String, String> headers) {
        return new SentCall(BASE, "POST", "", headers, Map.of(), ApiBodyType.RAW, null, body);
    }

    private static String envelope(String payload) {
        return "<soap:Envelope xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\">"
                + "<soap:Header/><soap:Body>" + payload + "</soap:Body></soap:Envelope>";
    }

    // ---- REST -------------------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {
        "/customers/42", "customers/42", "/customers/42/", "/customers/42?expand=orders",
        "/customers/{{customerId}}", "/customers/a%20b", "https://api.test/v1/customers/42"
    })
    void aRestCallOnTheOperationsVerbAndPathMatches(String path) {
        assertThat(ApiOperationMatcher.matches(ApiProtocol.REST, GET_CUSTOMER, List.of(GET_CUSTOMER), rest("get", path))).isTrue();
    }

    @Test
    void aMissingVerbIsTheGetTheExecutorSends() {
        assertThat(ApiOperationMatcher.matches(ApiProtocol.REST, GET_CUSTOMER, List.of(GET_CUSTOMER), rest(null, "/customers/42")))
                .isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"DELETE", "POST", "MERGE", "TRACE"})
    void aRestCallOnAnotherVerbDoesNotMatch(String verb) {
        assertThat(ApiOperationMatcher.matches(ApiProtocol.REST, GET_CUSTOMER, List.of(GET_CUSTOMER), rest(verb, "/customers/42")))
                .isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "/admin/users/export", "/customers", "/customers/42/orders", "/Customers/42", "/customers/",
        "/customers/..", "/customers/%2e%2e", "/customers/42%2Forders", "/customers/a%5Cb",
        "/customers/%252e%252e", "/customers/;x=1", "/customers//42", "/customers/42/../../admin",
        "https://api.test/v2/customers/42", "https://api.test/v1x/customers/42", "/customers/a%0Ab",
        "/customers/%zz"
    })
    void aRestCallOnAnotherPathDoesNotMatch(String path) {
        assertThat(ApiOperationMatcher.matches(ApiProtocol.REST, GET_CUSTOMER, List.of(GET_CUSTOMER), rest("GET", path))).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
        "/files/{name}.json, /files/report.json, true",
        "/files/{name}.json, /files/report.xml, false",
        "/users/{id}:activate, /users/7:activate, true",
        "/users/{id}:activate, /users/7:delete, false",
        "/{a}-{b}/x, /1-2/x, true",
        "/, '', true",
        "/, /anything, false"
    })
    void aParameterMayBePartOfASegment(String template, String path, boolean expected) {
        var operation = new ApiOperation("op", "GET", template, null, false, null, null);

        assertThat(ApiOperationMatcher.matches(ApiProtocol.REST, operation, List.of(operation), rest("GET", path)))
                .isEqualTo(expected);
    }

    @Test
    void aMoreSpecificOperationOfTheSameVerbOwnsThePathItAlsoMatches() {
        var export = new ApiOperation("exportCustomers", "GET", "/customers/export", null, false, null, null);
        var delete = new ApiOperation("deleteCustomer", "DELETE", "/customers/{id}", null, true, null, null);
        var twin = new ApiOperation("getCustomerAgain", "GET", "/customers/{customerId}", null, false, null, null);
        var catalog = List.of(GET_CUSTOMER, export, delete, twin);

        // A router sends /customers/export to the literal route, not to /customers/{id}.
        assertThat(ApiOperationMatcher.matches(ApiProtocol.REST, GET_CUSTOMER, catalog,
                rest("GET", "/customers/export"))).isFalse();
        assertThat(ApiOperationMatcher.matches(ApiProtocol.REST, export, catalog,
                rest("GET", "/customers/export"))).isTrue();
        // Another verb, or an equally specific template, takes nothing away.
        assertThat(ApiOperationMatcher.matches(ApiProtocol.REST, GET_CUSTOMER, catalog,
                rest("GET", "/customers/42"))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/customers/..;", "/customers/..;x=1", "/customers/%2e%2e;", "/customers/.;"})
    void aDotSegmentCarryingAPathParameterDoesNotMatch(String path) {
        assertThat(ApiOperationMatcher.matches(ApiProtocol.REST, GET_CUSTOMER, List.of(GET_CUSTOMER),
                rest("GET", path))).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "https://api.test/v1/customers/{{customerId}}", "/customers/50%25", "/customers/a;v=1"
    })
    void ordinaryParameterValuesMatch(String path) {
        assertThat(ApiOperationMatcher.matches(ApiProtocol.REST, GET_CUSTOMER, List.of(GET_CUSTOMER),
                rest("GET", path))).isTrue();
    }

    @Test
    void aRestCallThatAsksTheServerToRunAnotherMethodDoesNotMatch() {
        var update = new ApiOperation("updateUser", "POST", "/users/{id}", null, true, null, null);

        assertThat(ApiOperationMatcher.matches(ApiProtocol.REST, update, List.of(update),
                new SentCall(BASE, "POST", "/users/7", Map.of("X-HTTP-Method-Override", "DELETE"), Map.of(),
                        ApiBodyType.NONE, null, null))).isFalse();
        assertThat(ApiOperationMatcher.matches(ApiProtocol.REST, update, List.of(update),
                new SentCall(BASE, "POST", "/users/7", Map.of(), Map.of("_method", "DELETE"),
                        ApiBodyType.NONE, null, null))).isFalse();
        assertThat(ApiOperationMatcher.matches(ApiProtocol.REST, update, List.of(update),
                new SentCall(BASE, "POST", "/users/7?_METHOD=DELETE", Map.of(), Map.of(),
                        ApiBodyType.NONE, null, null))).isFalse();
        assertThat(ApiOperationMatcher.matches(ApiProtocol.REST, update, List.of(update),
                new SentCall(BASE, "POST", "/users/7", Map.of("Accept", "*/*"), Map.of("expand", "x"),
                        ApiBodyType.NONE, null, null))).isTrue();
    }

    // ---- GraphQL ----------------------------------------------------------------------------------

    @Test
    void aGraphQlDocumentSelectingOnlyTheOperationsFieldMatches() {
        assertThat(ApiOperationMatcher.matches(ApiProtocol.GRAPHQL, USERS, List.of(USERS),
                graphQl("{\"query\":\"query { a: users { id } users { name } }\",\"variables\":{}}"))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"query\":\"mutation { deleteUser(id: 1) { id } }\"}",
        "{\"query\":\"mutation { users { id } }\"}",
        "{\"query\":\"{ users { id } orders { id } }\"}",
        "{\"query\":\"{ users: deleteUser(id: 1) { id } }\"}",
        "{\"query\":\"{ users { id } }\",\"query\":\"mutation { deleteUser(id: 1) { id } }\"}",
        "[{\"query\":\"{ users { id } }\"}]",
        "{\"extensions\":{\"persistedQuery\":{\"sha256Hash\":\"abc\"}}}",
        "{\"query\":{\"nested\":true}}",
        "{ users { id } }",
        "not json"
    })
    void aGraphQlBodyThatIsNotOnlyTheOperationDoesNotMatch(String body) {
        assertThat(ApiOperationMatcher.matches(ApiProtocol.GRAPHQL, USERS, List.of(USERS), graphQl(body))).isFalse();
    }

    @Test
    void aGraphQlCallMustUseTheOperationsOwnType() {
        var call = new SentCall(BASE, "mutation", "", Map.of(), Map.of(), ApiBodyType.RAW, null,
                "{\"query\":\"{ users { id } }\"}");

        assertThat(ApiOperationMatcher.matches(ApiProtocol.GRAPHQL, USERS, List.of(USERS), call)).isFalse();
    }

    @Test
    void aGraphQlDocumentInTheUrlDoesNotMatch() {
        var body = "{\"query\":\"{ users { id } }\"}";

        assertThat(ApiOperationMatcher.matches(ApiProtocol.GRAPHQL, USERS, List.of(USERS),
                new SentCall(BASE, "query", "", Map.of(), Map.of("Query", "mutation{x}"), ApiBodyType.RAW, null, body)))
                .isFalse();
        assertThat(ApiOperationMatcher.matches(ApiProtocol.GRAPHQL, USERS, List.of(USERS),
                new SentCall(BASE, "query", "?a=1&qu%65ry=mutation%7Bx%7D", Map.of(), Map.of(),
                        ApiBodyType.RAW, null, body))).isFalse();
        assertThat(ApiOperationMatcher.matches(ApiProtocol.GRAPHQL, USERS, List.of(USERS),
                new SentCall(BASE, "query", "?a=1", Map.of(), Map.of("variables", "{}"),
                        ApiBodyType.RAW, null, body))).isTrue();
    }

    @Test
    void aGraphQlFormBodyDoesNotMatch() {
        assertThat(ApiOperationMatcher.matches(ApiProtocol.GRAPHQL, USERS, List.of(USERS),
                new SentCall(BASE, "query", "", Map.of(), Map.of(), ApiBodyType.FORM_URLENCODED, null,
                        "{\"query\":\"{ users { id } }\"}"))).isFalse();
    }

    @Test
    void aGraphQlBodyTheServerCouldReadAsAFormDoesNotMatch() {
        // Valid JSON for us; a form-decoding server splits it on & and finds a mutation.
        var body = "{\"x\":\"&query=mutation%7BdeleteUser(id%3A1)%7Bid%7D%7D&y=\",\"query\":\"{ users { id } }\"}";

        assertThat(ApiOperationMatcher.matches(ApiProtocol.GRAPHQL, USERS, List.of(USERS),
                new SentCall(BASE, "query", "", Map.of("content-type", "application/x-www-form-urlencoded"),
                        Map.of(), ApiBodyType.RAW, null, body))).isFalse();
        assertThat(ApiOperationMatcher.matches(ApiProtocol.GRAPHQL, USERS, List.of(USERS),
                new SentCall(BASE, "query", "", Map.of(), Map.of(), ApiBodyType.RAW,
                        "application/x-www-form-urlencoded", body))).isFalse();
        assertThat(ApiOperationMatcher.matches(ApiProtocol.GRAPHQL, USERS, List.of(USERS),
                new SentCall(BASE, "query", "", Map.of("Content-Type", "Application/JSON; charset=\"UTF-8\""),
                        Map.of(), ApiBodyType.RAW, "application/json", "{\"query\":\"{ users { id } }\"}")))
                .isTrue();
        // Another charset would let the server decode bytes this read as plain text.
        assertThat(ApiOperationMatcher.matches(ApiProtocol.GRAPHQL, USERS, List.of(USERS),
                new SentCall(BASE, "query", "", Map.of(), Map.of(), ApiBodyType.RAW,
                        "application/json; charset=utf-7", "{\"query\":\"{ users { id } }\"}"))).isFalse();
    }

    @Test
    void aGraphQlEnvelopeKeyThatCouldSelectAStoredDocumentDoesNotMatch() {
        assertThat(ApiOperationMatcher.matches(ApiProtocol.GRAPHQL, USERS, List.of(USERS),
                graphQl("{\"query\":\"{ users { id } }\",\"doc_id\":\"123\"}"))).isFalse();
        assertThat(ApiOperationMatcher.matches(ApiProtocol.GRAPHQL, USERS, List.of(USERS),
                graphQl("{\"query\":\"{ users { id } }\",\"QUERY\":\"mutation { deleteUser }\"}"))).isFalse();
        assertThat(ApiOperationMatcher.matches(ApiProtocol.GRAPHQL, USERS, List.of(USERS),
                graphQl("{\"query\":\"{ users { id } }\",\"extensions\":{\"persistedQuery\":{}}}"))).isFalse();
        assertThat(ApiOperationMatcher.matches(ApiProtocol.GRAPHQL, USERS, List.of(USERS),
                graphQl("{\"query\":\"{ users { id } }\",\"operationName\":null,\"variables\":{}}")))
                .isTrue();
    }

    @ParameterizedTest
    @CsvSource({
        "'', true", "/, true", "https://api.test/v1, true", "https://api.test/v1/, true",
        "/admin/users, false", "users, false", "https://api.test/api/admin, false", "/../admin, false"
    })
    void aGraphQlOrSoapCallGoesToTheBaseUrlAndNowhereElse(String path, boolean expected) {
        assertThat(ApiOperationMatcher.matches(ApiProtocol.GRAPHQL, USERS, List.of(USERS),
                new SentCall(BASE, "query", path, Map.of(), Map.of(), ApiBodyType.RAW, null,
                        "{\"query\":\"{ users { id } }\"}"))).isEqualTo(expected);
        assertThat(ApiOperationMatcher.matches(ApiProtocol.SOAP, GET_USER, List.of(GET_USER),
                new SentCall(BASE, "POST", path, Map.of(), Map.of(), ApiBodyType.RAW, null,
                        envelope("<GetUser/>")))).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Content-Encoding", "transfer-encoding", "X-Original-URL", "X-Rewrite-Url"})
    void aHeaderThatChangesWhatTheServerReadsDoesNotMatch(String header) {
        assertThat(ApiOperationMatcher.matches(ApiProtocol.REST, GET_CUSTOMER, List.of(GET_CUSTOMER),
                new SentCall(BASE, "GET", "/customers/42", Map.of(header, "x"), Map.of(), ApiBodyType.NONE,
                        null, null))).isFalse();
        assertThat(ApiOperationMatcher.matches(ApiProtocol.GRAPHQL, USERS, List.of(USERS),
                new SentCall(BASE, "query", "", Map.of(header, "x"), Map.of(), ApiBodyType.RAW, null,
                        "{\"query\":\"{ users { id } }\"}"))).isFalse();
    }

    @Test
    void aLongSegmentAgainstSeveralParametersIsDecidedQuickly() {
        var operation = new ApiOperation("op", "GET", "/{a}-{b}-{c}-{d}.json", null, false, null, null);
        var path = "/" + "a-".repeat(20_000) + "x";

        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(2),
                () -> assertThat(ApiOperationMatcher.matches(ApiProtocol.REST, operation, List.of(operation),
                        rest("GET", path))).isFalse());
    }

    // ---- SOAP -------------------------------------------------------------------------------------

    @Test
    void aSoapBodyWhoseOnlyPayloadIsTheOperationMatches() {
        assertThat(ApiOperationMatcher.matches(ApiProtocol.SOAP, GET_USER, List.of(GET_USER),
                soap(envelope("<m:GetUser xmlns:m=\"urn:x\"><m:id>1</m:id></m:GetUser>"), Map.of()))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "<m:DeleteUser xmlns:m=\"urn:x\"/>",
        "<m:GetUser xmlns:m=\"urn:x\"/><m:DeleteUser xmlns:m=\"urn:x\"/>",
        "<m:getuser xmlns:m=\"urn:x\"/>",
        ""
    })
    void aSoapBodyCarryingAnotherPayloadDoesNotMatch(String payload) {
        assertThat(ApiOperationMatcher.matches(ApiProtocol.SOAP, GET_USER, List.of(GET_USER), soap(envelope(payload), Map.of())))
                .isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "<GetUser/>",
        "<Envelope><Body><GetUser/></Body><Body><DeleteUser/></Body></Envelope>",
        "<Envelope><Other/><Body><GetUser/></Body></Envelope>",
        "<!DOCTYPE x [<!ENTITY e \"y\">]><Envelope><Body><GetUser/></Body></Envelope>",
        "<Envelope><Body><GetUser/></Body>",
        "   "
    })
    void aSoapBodyThatIsNotOneEnvelopeDoesNotMatch(String body) {
        assertThat(ApiOperationMatcher.matches(ApiProtocol.SOAP, GET_USER, List.of(GET_USER), soap(body, Map.of()))).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
        "urn:svc/GetUser, true",
        "'\"http://tempuri.org/IService#GetUser\"', true",
        "GetUser, true",
        "urn:svc:GetUser, true",
        "urn:svc/DeleteUser, false",
        "'\"DeleteUser\"', false",
        "'', true",
        "'\"\"', true"
    })
    void aSoapActionTheSubmitterSetMustNameTheOperation(String action, boolean expected) {
        var body = envelope("<GetUser/>");

        assertThat(ApiOperationMatcher.matches(ApiProtocol.SOAP, GET_USER, List.of(GET_USER),
                soap(body, Map.of("soapaction", action)))).isEqualTo(expected);
    }

    @Test
    void aSoapActionInTheEnvelopeOrTheContentTypeMustNameTheOperationToo() {
        var addressed = "<s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\" "
                + "xmlns:a=\"http://www.w3.org/2005/08/addressing\"><s:Header><a:Action>%s</a:Action>"
                + "</s:Header><s:Body><GetUser/></s:Body></s:Envelope>";

        assertThat(ApiOperationMatcher.matches(ApiProtocol.SOAP, GET_USER, List.of(GET_USER),
                soap(addressed.formatted("http://tempuri.org/IService/DeleteUser"), Map.of()))).isFalse();
        assertThat(ApiOperationMatcher.matches(ApiProtocol.SOAP, GET_USER, List.of(GET_USER),
                soap(addressed.formatted("http://tempuri.org/IService/GetUser"), Map.of()))).isTrue();
        assertThat(ApiOperationMatcher.matches(ApiProtocol.SOAP, GET_USER, List.of(GET_USER),
                soap(envelope("<GetUser/>"),
                        Map.of("Content-Type", "application/soap+xml; action=\"urn:svc/DeleteUser\"")))).isFalse();
        assertThat(ApiOperationMatcher.matches(ApiProtocol.SOAP, GET_USER, List.of(GET_USER),
                new SentCall(BASE, "POST", "", Map.of(), Map.of(), ApiBodyType.RAW,
                        "application/soap+xml; charset=utf-8; action=\"urn:svc/GetUser\"",
                        envelope("<GetUser/>")))).isTrue();
    }

    @Test
    void aSoapBodyTheServerCouldDecodeDifferentlyDoesNotMatch() {
        var body = envelope("<GetUser/>");

        assertThat(ApiOperationMatcher.matches(ApiProtocol.SOAP, GET_USER, List.of(GET_USER),
                soap(body, Map.of("Content-Type", "multipart/related; boundary=B")))).isFalse();
        assertThat(ApiOperationMatcher.matches(ApiProtocol.SOAP, GET_USER, List.of(GET_USER),
                soap(body, Map.of("Content-Type", "text/xml; charset=utf-16")))).isFalse();
        assertThat(ApiOperationMatcher.matches(ApiProtocol.SOAP, GET_USER, List.of(GET_USER),
                soap("<?xml version=\"1.0\" encoding=\"UTF-7\"?>" + body, Map.of()))).isFalse();
        assertThat(ApiOperationMatcher.matches(ApiProtocol.SOAP, GET_USER, List.of(GET_USER),
                soap("<?xml version=\"1.0\" encoding=\"UTF-8\"?>" + body,
                        Map.of("Content-Type", "text/xml; charset=utf-8")))).isTrue();
        // An action that is two tokens: a server may read the first.
        assertThat(ApiOperationMatcher.matches(ApiProtocol.SOAP, GET_USER, List.of(GET_USER),
                soap(body, Map.of("SOAPAction", "\"urn:svc/DeleteUser\" x/GetUser")))).isFalse();
    }

    @Test
    void aSoapCallWithNoHeadersMatchesOnItsBodyAlone() {
        assertThat(ApiOperationMatcher.matches(ApiProtocol.SOAP, GET_USER, List.of(GET_USER), soap(envelope("<GetUser/>"), null)))
                .isTrue();
    }

    @Test
    void grpcIsNotChecked() {
        var operation = new ApiOperation("svc.Get", "svc.Get", "Get", null, false, null, null);

        assertThat(ApiOperationMatcher.matches(ApiProtocol.GRPC, operation, List.of(operation), rest("anything", "/x"))).isTrue();
    }
}
