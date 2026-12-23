package com.bablsoft.accessflow.apigov.internal.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class LinkHeaderParserTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "<https://a.test/p?page=2>; rel=\"next\"",
            "<https://a.test/p?page=2>; rel=next",
            "<https://a.test/p?page=2>;REL=\"Next\"",
            "<https://a.test/p?page=2>; title=\"x\"; rel=\"last next\"",
            "<https://a.test/p?page=1>; rel=\"prev\", <https://a.test/p?page=2>; rel=\"next\"",
            "<https://a.test/p?a=1,2>; rel=\"prev\", < https://a.test/p?page=2 >; rel=\"next\"",
            "<https://a.test/x>; title=\"a, b; rel=next\"; rel=\"prev\",<https://a.test/p?page=2>; rel=\"next\"",
            "<https://a.test/x>; title=\"quote \\\" ; rel=next\"; rel=prev, <https://a.test/p?page=2>; rel=next",
    })
    void findsTheNextTarget(String header) {
        assertThat(LinkHeaderParser.next(header)).contains("https://a.test/p?page=2");
    }

    @Test
    void keepsACommaInsideTheTarget() {
        assertThat(LinkHeaderParser.next("<https://a.test/p?ids=1,2;3>; rel=\"next\""))
                .contains("https://a.test/p?ids=1,2;3");
    }

    @Test
    void onlyTheFirstRelParameterCounts() {
        assertThat(LinkHeaderParser.next("<https://a.test/p>; rel=prev; rel=next")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", "garbage", "<https://a.test/p", "<https://a.test/p>", "<https://a.test/p>; rel=\"nextish\"",
            "<https://a.test/p>; rel=\"last\"", "<https://a.test/p>; next",
    })
    void isEmptyWithoutANextLink(String header) {
        assertThat(LinkHeaderParser.next(header)).isEmpty();
    }

    @Test
    void isEmptyWithoutAHeader() {
        assertThat(LinkHeaderParser.next(null)).isEmpty();
    }
}
