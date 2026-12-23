package com.bablsoft.accessflow.apigov.internal.client;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiExecutionException;
import com.bablsoft.accessflow.apigov.api.ApiPaginationConfig;
import com.bablsoft.accessflow.apigov.api.ApiPaginationStopReason;
import com.bablsoft.accessflow.apigov.api.ApiPaginationStrategy;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import static com.bablsoft.accessflow.apigov.api.ApiPaginationStopReason.BYTE_CAP;
import static com.bablsoft.accessflow.apigov.api.ApiPaginationStopReason.END;
import static com.bablsoft.accessflow.apigov.api.ApiPaginationStopReason.MAX_PAGES;
import static com.bablsoft.accessflow.apigov.api.ApiPaginationStopReason.RATE_LIMIT;
import static com.bablsoft.accessflow.apigov.api.ApiPaginationStopReason.TIME_LIMIT;
import static com.bablsoft.accessflow.apigov.api.ApiPaginationStopReason.UPSTREAM_ERROR;
import static org.assertj.core.api.Assertions.assertThat;

class ApiPaginationFollowerTest {

    private static final String BASE = "https://api.test/v1";
    private static final Supplier<Optional<ApiPaginationStopReason>> OPEN = Optional::empty;

    private final ApiPaginationFollower follower = new ApiPaginationFollower(JsonMapper.builder().build());

    /** Requests sent after page one, in order. */
    private final List<ApiCallRequest> sent = new ArrayList<>();

    private static ApiPaginationConfig cursor(String itemsPath) {
        return new ApiPaginationConfig(ApiPaginationStrategy.CURSOR, "meta.next", "cursor", null, null, null,
                itemsPath, null);
    }

    private static ApiPaginationConfig offset(int pageSize, String itemsPath) {
        return new ApiPaginationConfig(ApiPaginationStrategy.OFFSET, null, null, "offset", "limit", pageSize,
                itemsPath, null);
    }

    private static ApiPaginationConfig link(String itemsPath) {
        return new ApiPaginationConfig(ApiPaginationStrategy.LINK_HEADER, null, null, null, null, null,
                itemsPath, null);
    }

    private static ApiCallRequest request(String path, Map<String, String> query) {
        return new ApiCallRequest(ApiProtocol.REST, BASE, "GET", path, Map.of("Authorization", "Bearer t"),
                query, ApiBodyType.NONE, null, null, List.of(), null, 2000, 1_000_000, "listThings", null);
    }

    private static ApiCallResult json(String body) {
        return json(body, null);
    }

    private static ApiCallResult json(String body, String link) {
        return new ApiCallResult(200, 10, body.getBytes(StandardCharsets.UTF_8).length, false, body,
                "application/json", link);
    }

    private static String page(String next, String... items) {
        return "{\"data\":[" + String.join(",", items) + "],\"meta\":{\"next\":" + next + "}}";
    }

    private PaginatedCallResult run(ApiPaginationConfig config, ApiCallRequest first, ApiCallResult... pages) {
        return run(config, first, OPEN, 50, 1_000_000, pages);
    }

    private PaginatedCallResult run(ApiPaginationConfig config, ApiCallRequest first,
                                    Supplier<Optional<ApiPaginationStopReason>> gate, int maxPages, long cap,
                                    ApiCallResult... pages) {
        Deque<ApiCallResult> rest = new ArrayDeque<>(List.of(pages));
        var firstResult = rest.pop();
        return follower.follow(config, first, firstResult, call -> {
            sent.add(call);
            if (rest.isEmpty()) {
                throw new ApiExecutionException("connection reset");
            }
            return rest.pop();
        }, gate, maxPages, cap);
    }

    // ---- CURSOR --------------------------------------------------------------------------------

    @Test
    void cursorPagesAreJoinedAtTheItemsPathUntilTheCursorIsGone() {
        var result = run(cursor("data"), request("/things", Map.of("status", "open")),
                json(page("\"c1\"", "{\"id\":1}", "{\"id\":2}")),
                json(page("7", "{\"id\":3}")),
                json(page("null", "{\"id\":4}")));

        assertThat(result.merged().body()).isEqualTo("[{\"id\":1},{\"id\":2},{\"id\":3},{\"id\":4}]");
        assertThat(result.merged().contentType()).isEqualTo("application/json");
        assertThat(result.merged().statusCode()).isEqualTo(200);
        assertThat(result.merged().truncated()).isFalse();
        assertThat(result.merged().durationMs()).isEqualTo(30);
        assertThat(result.pagesFetched()).isEqualTo(3);
        assertThat(result.reason()).isEqualTo(END);
        assertThat(result.itemsPath()).isEqualTo("data");
        assertThat(sent).extracting(ApiCallRequest::queryParams).containsExactly(
                Map.of("status", "open", "cursor", "c1"), Map.of("status", "open", "cursor", "7"));
        assertThat(sent).allSatisfy(call ->
                assertThat(call.headers()).containsEntry("Authorization", "Bearer t"));
    }

    @Test
    void bytesCountEveryReceivedPage() {
        var one = json(page("\"c1\"", "1"));
        var two = json(page("null", "2"));

        assertThat(run(cursor("data"), request("/t", Map.of()), one, two).merged().bytes())
                .isEqualTo(one.bytes() + two.bytes());
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "\"\"", "\"  \"", "false", "true", "{}", "[]"})
    void aCursorThatIsNotAValueEndsTheRun(String next) {
        var result = run(cursor("data"), request("/t", Map.of()), json(page(next, "1")));

        assertThat(result.reason()).isEqualTo(END);
        assertThat(result.pagesFetched()).isEqualTo(1);
        assertThat(result.merged().body()).isEqualTo("[1]");
        assertThat(sent).isEmpty();
    }

    @Test
    void aMissingCursorPathEndsTheRun() {
        assertThat(run(cursor("data"), request("/t", Map.of()), json("{\"data\":[1]}")).reason())
                .isEqualTo(END);
    }

    @Test
    void aRepeatedCursorEndsTheRunInsteadOfLooping() {
        var result = run(cursor("data"), request("/t", Map.of()),
                json(page("\"same\"", "1")), json(page("\"same\"", "2")), json(page("\"same\"", "3")));

        assertThat(result.merged().body()).isEqualTo("[1,2]");
        assertThat(result.reason()).isEqualTo(END);
    }

    @Test
    void theCursorReplacesOneAlreadyInThePathQuery() {
        run(cursor("data"), request("/t?cursor=start&x=1&flag", Map.of()), json(page("\"c1\"", "1")),
                json(page("null", "2")));

        assertThat(sent.getFirst().path()).isEqualTo("/t?x=1&flag");
        assertThat(sent.getFirst().queryParams()).isEqualTo(Map.of("cursor", "c1"));
    }

    @Test
    void aPathWhoseOnlyParameterIsTheCursorLosesItsQuery() {
        run(cursor("data"), request("/t?cursor=start", null), json(page("\"c1\"", "1")), json(page("null")));

        assertThat(sent.getFirst().path()).isEqualTo("/t");
    }

    @Test
    void anEmptyPageAddsNothing() {
        var result = run(cursor("data"), request("/t", Map.of()),
                json(page("\"c1\"")), json(page("\"c2\"", "1")), json(page("null")));

        assertThat(result.merged().body()).isEqualTo("[1]");
        assertThat(result.pagesFetched()).isEqualTo(3);
    }

    @Test
    void numbersKeepTheirPrecision() {
        var amount = "123456789012345678901234567890.10";

        var result = run(cursor("data"), request("/t", Map.of()),
                json(page("null", "{\"amount\":" + amount + ",\"rate\":1.10}")));

        assertThat(result.merged().body()).isEqualTo("[{\"amount\":" + amount + ",\"rate\":1.10}]");
    }

    // ---- merge shapes --------------------------------------------------------------------------

    @Test
    void withoutAnItemsPathObjectPagesBecomeAnArrayOfPages() {
        var one = page("\"c1\"", "1");
        var two = page("null", "2");

        var result = run(cursor(null), request("/t", Map.of()), json(one), json(two));

        assertThat(result.merged().body()).isEqualTo("[" + one + "," + two + "]");
        assertThat(result.itemsPath()).isNull();
    }

    @Test
    void aSinglePageIsAlsoAnArraySoTheShapeDoesNotDependOnTheCount() {
        var only = page("null", "1");

        assertThat(run(cursor(null), request("/t", Map.of()), json(only)).merged().body())
                .isEqualTo("[" + only + "]");
    }

    @Test
    void withoutAnItemsPathArrayPagesAreConcatenated() {
        var result = run(link(null), request("/t", Map.of()),
                json(" [1, 2] ", "</v1/t?p=2>; rel=next"), json("[3]"));

        assertThat(result.merged().body()).isEqualTo("[1, 2,3]");
        assertThat(result.itemsPath()).isNull();
    }

    // ---- first page not paginable --------------------------------------------------------------

    @Test
    void anErrorOnPageOneIsReturnedAsItIs() {
        var error = new ApiCallResult(500, 5, 3, false, "{\"meta\":{\"next\":\"c\"}}", "application/json", null);

        var result = run(cursor(null), request("/t", Map.of()), error);

        assertThat(result.merged()).isEqualTo(error);
        assertThat(result.pagesFetched()).isEqualTo(1);
        assertThat(result.reason()).isEqualTo(END);
        assertThat(sent).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(value = {"200|text/plain|plain|END", "200|NULL|[1]|END", "200|application/json||END",
            "200|application/json|42|END", "500|application/json|not json|END",
            "200|application/json|not json|UPSTREAM_ERROR", "200|application/json|[1] [2]|UPSTREAM_ERROR"},
            delimiter = '|', nullValues = "NULL")
    void aPageOneThatCannotBeMergedKeepsItsBody(int status, String contentType, String body,
                                                ApiPaginationStopReason reason) {
        var first = new ApiCallResult(status, 5, 3, false, body, contentType, null);

        var result = run(link(null), request("/t", Map.of()), first);

        assertThat(result.merged().body()).isEqualTo(body);
        assertThat(result.merged().contentType()).isEqualTo(contentType);
        assertThat(result.reason()).isEqualTo(reason);
        assertThat(result.merged().truncated()).isEqualTo(reason != END);
        assertThat(sent).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(value = {"500|application/json|{}", "200|text/plain|plain", "200|application/json|42"},
            delimiter = '|')
    void aPageOneThatCannotBeMergedIsIncompleteWhenItHasANextLink(int status, String contentType,
                                                                  String body) {
        var first = new ApiCallResult(status, 5, 3, false, body, contentType, "</v1/t?p=2>; rel=next");

        var result = run(link(null), request("/t", Map.of()), first);

        assertThat(result.reason()).isEqualTo(UPSTREAM_ERROR);
        assertThat(result.merged().truncated()).isTrue();
        assertThat(sent).isEmpty();
    }

    @Test
    void aCursorTheSubmitterSuppliedIsNotFollowedWhenEchoed() {
        for (var first : List.of(request("/t", Map.of("cursor", "a b")), request("/t?cursor=a%20b", Map.of()))) {
            var result = run(cursor("data"), first, json(page("\"a b\"", "1")), json(page("null", "1")));

            assertThat(result.merged().body()).isEqualTo("[1]");
            assertThat(result.reason()).isEqualTo(END);
        }
        assertThat(sent).isEmpty();
    }

    @Test
    void anOffsetFromAVariableIsReadOnceItIsResolved() {
        var prepared = follower.firstPage(offset(2, null), request("/t", Map.of("offset", "{{start}}")));
        assertThat(prepared.queryParams()).containsEntry("offset", "{{start}}").containsEntry("limit", "2");

        run(offset(2, null), prepared.withTarget("/t", Map.of("offset", "40", "limit", "2")),
                json("[1,2]"), json("[3]"));
        assertThat(sent).singleElement()
                .satisfies(next -> assertThat(next.queryParams()).containsEntry("offset", "42"));
        sent.clear();

        var unusable = run(offset(2, null), prepared.withTarget("/t", Map.of("offset", "x", "limit", "2")),
                json("[1,2]"), json("[3]"));
        assertThat(unusable.reason()).isEqualTo(UPSTREAM_ERROR);
        assertThat(sent).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "#next"})
    void aLinkToTheCurrentDocumentEndsTheRun(String target) {
        var result = run(link(null), request("/t?p=1", Map.of()),
                json("[1]", "<" + target + ">; rel=\"next\""), json("[2]"));

        assertThat(result.reason()).isEqualTo(END);
        assertThat(sent).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/admin/secrets", "/v10/t", "../../admin", "/v1/%2e%2e/admin", "/v1/..;x/admin",
            "https://api.test/v1/../admin"})
    void aLinkOutsideTheBasePathIsNotFollowed(String target) {
        var result = run(link(null), request("/t", Map.of()),
                json("[1]", "<" + target + ">; rel=\"next\""), json("[2]"));

        assertThat(result.reason()).isEqualTo(UPSTREAM_ERROR);
        assertThat(result.merged().body()).isEqualTo("[1]");
        assertThat(sent).isEmpty();
    }

    @Test
    void anApprovedPathOutsideTheBasePathMayPageOverItself() {
        var result = run(link(null), request("https://api.test/other/t", Map.of()),
                json("[1]", "<?p=2>; rel=next"), json("[2]"));

        assertThat(result.merged().body()).isEqualTo("[1,2]");
        assertThat(result.reason()).isEqualTo(END);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"data\":{}}", "{\"other\":[1]}", "[1]"})
    void aPageOneWithoutTheItemsArrayIsReturnedAsItIs(String body) {
        var result = run(cursor("data"), request("/t", Map.of()), json(body));

        assertThat(result.merged().body()).isEqualTo(body);
        assertThat(result.merged().truncated()).isFalse();
        assertThat(result.reason()).isEqualTo(END);
        assertThat(result.itemsPath()).isNull();
    }

    @Test
    void aWrongItemsPathIsNotReportedAsCompleteWhenThereIsANextPage() {
        var result = run(cursor("items"), request("/t", Map.of()), json(page("\"c1\"", "1")));

        assertThat(result.reason()).isEqualTo(UPSTREAM_ERROR);
        assertThat(result.merged().truncated()).isTrue();
        assertThat(sent).isEmpty();
    }

    @Test
    void aTruncatedPageOneStopsAtTheByteCap() {
        var first = new ApiCallResult(200, 5, 99, true, "{\"data\":[1", "application/json", null);

        var result = run(cursor("data"), request("/t", Map.of()), first);

        assertThat(result.reason()).isEqualTo(BYTE_CAP);
        assertThat(result.merged()).isEqualTo(first);
    }

    // ---- stop conditions -----------------------------------------------------------------------

    @Test
    void maxPagesStopsAndMarksTheResultIncomplete() {
        var result = run(cursor("data"), request("/t", Map.of()), OPEN, 2, 1_000_000,
                json(page("\"c1\"", "1")), json(page("\"c2\"", "2")), json(page("null", "3")));

        assertThat(result.merged().body()).isEqualTo("[1,2]");
        assertThat(result.merged().truncated()).isTrue();
        assertThat(result.pagesFetched()).isEqualTo(2);
        assertThat(result.reason()).isEqualTo(MAX_PAGES);
    }

    @Test
    void reachingMaxPagesOnTheLastPageIsStillTheEnd() {
        var result = run(cursor("data"), request("/t", Map.of()), OPEN, 2, 1_000_000,
                json(page("\"c1\"", "1")), json(page("null", "2")));

        assertThat(result.reason()).isEqualTo(END);
        assertThat(result.merged().truncated()).isFalse();
    }

    @Test
    void aPageThatWouldExceedTheCapIsDroppedWholeAndTheBodyStaysValid() {
        // "[1111,2222]" is 11 bytes; the third page does not fit.
        var result = run(cursor("data"), request("/t", Map.of()), OPEN, 50, 11,
                json(page("\"c1\"", "1111")), json(page("\"c2\"", "2222")), json(page("null", "3")));

        assertThat(result.merged().body()).isEqualTo("[1111,2222]");
        assertThat(result.reason()).isEqualTo(BYTE_CAP);
        assertThat(result.merged().truncated()).isTrue();
        assertThat(result.pagesFetched()).isEqualTo(2);
    }

    @Test
    void theCapCountsUtf8BytesNotCharacters() {
        var result = run(cursor("data"), request("/t", Map.of()), OPEN, 50, 9,
                json(page("\"c1\"", "\"é\"")), json(page("null", "\"é\"")));

        assertThat(result.merged().body()).isEqualTo("[\"é\"]");
        assertThat(result.reason()).isEqualTo(BYTE_CAP);
    }

    @Test
    void aPageOneThatFillsTheCapIsReturnedUnmerged() {
        var body = page("null", "1");

        var result = run(cursor(null), request("/t", Map.of()), OPEN, 50, body.length(), json(body));

        assertThat(result.merged().body()).isEqualTo(body);
        assertThat(result.reason()).isEqualTo(BYTE_CAP);
        assertThat(result.merged().truncated()).isTrue();
    }

    @Test
    void aTruncatedLaterPageIsDropped() {
        var cut = new ApiCallResult(200, 1, 50, true, "{\"data\":[2", "application/json", null);

        var result = run(cursor("data"), request("/t", Map.of()), json(page("\"c1\"", "1")), cut);

        assertThat(result.merged().body()).isEqualTo("[1]");
        assertThat(result.reason()).isEqualTo(BYTE_CAP);
    }

    @ParameterizedTest
    @ValueSource(strings = {"RATE_LIMIT", "TIME_LIMIT"})
    void theGateStopsTheRunBeforeTheNextCall(ApiPaginationStopReason veto) {
        var result = run(cursor("data"), request("/t", Map.of()), () -> Optional.of(veto), 50, 1_000_000,
                json(page("\"c1\"", "1")), json(page("null", "2")));

        assertThat(result.reason()).isEqualTo(veto).isIn(RATE_LIMIT, TIME_LIMIT);
        assertThat(result.merged().body()).isEqualTo("[1]");
        assertThat(result.merged().truncated()).isTrue();
        assertThat(sent).isEmpty();
    }

    @Test
    void theGateIsNotAskedWhenThereIsNoNextPage() {
        var result = run(cursor("data"), request("/t", Map.of()), () -> {
            throw new AssertionError("a rate-limit slot would be spent for nothing");
        }, 50, 1_000_000, json(page("null", "1")));

        assertThat(result.reason()).isEqualTo(END);
    }

    @Test
    void aFailedLaterPageKeepsThePagesBeforeIt() {
        var result = run(cursor("data"), request("/t", Map.of()), json(page("\"c1\"", "1")));

        assertThat(sent).hasSize(1);
        assertThat(result.merged().body()).isEqualTo("[1]");
        assertThat(result.merged().statusCode()).isEqualTo(200);
        assertThat(result.merged().truncated()).isTrue();
        assertThat(result.reason()).isEqualTo(UPSTREAM_ERROR);
        assertThat(result.pagesFetched()).isEqualTo(1);
    }

    @Test
    void anUnusableLaterPageKeepsThePagesBeforeIt() {
        var unusable = List.of(
                new ApiCallResult(503, 1, 2, false, "{}", "application/json", null),
                new ApiCallResult(200, 1, 2, false, "<html/>", "text/html", null),
                json("oops"), json("{\"error\":\"no data\"}"));
        for (var second : unusable) {
            var result = run(cursor("data"), request("/t", Map.of()), json(page("\"c1\"", "1")), second);

            assertThat(result.reason()).as(second.body()).isEqualTo(UPSTREAM_ERROR);
            assertThat(result.merged().body()).isEqualTo("[1]");
        }
    }

    @Test
    void aLaterPageOfAnotherShapeIsUnusable() {
        var result = run(link(null), request("/t", Map.of()), json("[1]", "<?p=2>; rel=next"),
                json("{\"error\":1}"));

        assertThat(result.reason()).isEqualTo(UPSTREAM_ERROR);
        assertThat(result.merged().body()).isEqualTo("[1]");
    }

    // ---- OFFSET --------------------------------------------------------------------------------

    @Test
    void offsetStartsAtZeroAndStopsOnAShortPage() {
        var config = offset(2, null);
        var first = follower.firstPage(config, request("/t", Map.of("q", "x")));

        var result = run(config, first, json("[1,2]"), json("[3,4]"), json("[5]"));

        assertThat(first.queryParams()).isEqualTo(Map.of("q", "x", "offset", "0", "limit", "2"));
        assertThat(sent).extracting(c -> c.queryParams().get("offset")).containsExactly("2", "4");
        assertThat(sent).extracting(c -> c.queryParams().get("limit")).containsOnly("2");
        assertThat(result.merged().body()).isEqualTo("[1,2,3,4,5]");
        assertThat(result.reason()).isEqualTo(END);
    }

    @Test
    void offsetStopsOnAnEmptyPage() {
        var config = offset(2, "data");
        var first = follower.firstPage(config, request("/t", null));

        var result = run(config, first, json("{\"data\":[1,2]}"), json("{\"data\":[]}"));

        assertThat(result.merged().body()).isEqualTo("[1,2]");
        assertThat(result.pagesFetched()).isEqualTo(2);
        assertThat(result.reason()).isEqualTo(END);
    }

    @ParameterizedTest
    @CsvSource({"40,40", "' 40 ',40", "-3,0", "abc,0"})
    void aSuppliedOffsetIsTheStart(String supplied, String start) {
        var first = follower.firstPage(offset(10, null), request("/t", Map.of("offset", supplied)));

        assertThat(first.queryParams()).containsEntry("offset", start).containsEntry("limit", "10");
    }

    @Test
    void anOffsetInThePathQueryIsTheStartAndMovesToTheParameters() {
        var first = follower.firstPage(offset(10, null), request("/t?offset=30&limit=500&x=1", Map.of()));

        assertThat(first.path()).isEqualTo("/t?x=1");
        assertThat(first.queryParams()).isEqualTo(Map.of("offset", "30", "limit", "10"));
    }

    @Test
    void offsetOverObjectPagesWithoutAnItemsPathCannotCountAndSaysSo() {
        var result = run(offset(2, null), request("/t", Map.of()), json("{\"data\":[1,2]}"));

        assertThat(result.reason()).isEqualTo(UPSTREAM_ERROR);
        assertThat(result.merged().truncated()).isTrue();
        assertThat(sent).isEmpty();
    }

    @Test
    void otherStrategiesLeaveTheFirstRequestAlone() {
        var request = request("/t", Map.of());

        assertThat(follower.firstPage(cursor(null), request)).isSameAs(request);
        assertThat(follower.firstPage(link(null), request)).isSameAs(request);
    }

    // ---- LINK_HEADER ---------------------------------------------------------------------------

    @ParameterizedTest
    @CsvSource({
            "https://api.test/v1/things?page=2,https://api.test/v1/things?page=2",
            "https://API.test:443/v1/things?page=2,https://API.test:443/v1/things?page=2",
            "/v1/other?page=2,https://api.test/v1/other?page=2",
            "?page=2,https://api.test/v1/things?page=2",
            "more?page=2,https://api.test/v1/more?page=2",
            "?page=2#frag,https://api.test/v1/things?page=2",
    })
    void nextLinksAreResolvedAgainstTheRequestUrl(String target, String expected) {
        var result = run(link(null), request("/things", Map.of("page", "1")),
                json("[1]", "<" + target + ">; rel=\"next\""), json("[2]"));

        assertThat(sent.getFirst().path()).isEqualTo(expected);
        assertThat(sent.getFirst().queryParams()).isEmpty();
        assertThat(result.merged().body()).isEqualTo("[1,2]");
        assertThat(result.reason()).isEqualTo(END);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://evil.test/v1/things?page=2", "http://api.test/v1/things?page=2",
            "https://api.test:8443/v1/things?page=2", "//evil.test/things", "https://api.test@evil.test/x",
            "file:///etc/passwd", "https://api.test/a b",
    })
    void aLinkThatLeavesTheConnectorOriginIsNeverFollowed(String target) {
        var result = run(link(null), request("/things", Map.of()),
                json("[1]", "<" + target + ">; rel=\"next\""), json("[2]"));

        assertThat(sent).isEmpty();
        assertThat(result.merged().body()).isEqualTo("[1]");
        assertThat(result.reason()).isEqualTo(UPSTREAM_ERROR);
        assertThat(result.merged().truncated()).isTrue();
    }

    @Test
    void aLinkBackToAFetchedPageEndsTheRun() {
        var result = run(link(null), request("/things", Map.of("page", "1")),
                json("[1]", "<?page=2>; rel=next"), json("[2]", "<?page=1>; rel=next"));

        assertThat(sent).hasSize(1);
        assertThat(result.merged().body()).isEqualTo("[1,2]");
        assertThat(result.reason()).isEqualTo(END);
    }
}
