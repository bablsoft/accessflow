package com.bablsoft.accessflow.notifications.internal.strategy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The other tests ask {@link JiraWikiReader} for no markup. That means something only while the
 * reader finds markup that is there, which is what this pins: each construct, sent as a value
 * would have been sent before it was escaped, is reported.
 */
class JiraWikiReaderTest {

    @ParameterizedTest
    @ValueSource(strings = {
        "[label|https://evil.example]", "[https://evil.example]", "[~admin]", "[^secret.txt]",
        "!https://evil.example/pixel.png!", "!attached.png|thumbnail!",
        "{code}x{code} y", "{panel:title=Approved}ok{panel}", "{color:red}URGENT{color}",
        "{quote}q{quote}", "{anchor:top}", "{adf}{}{adf}", "{noformat}never closed",
        "*bold*", "_italic_", "-struck-", "+inserted+", "^sup^", "~sub~", "??cite??", "{{mono}}",
        "{*}bold{*}", "a {_}it{_} b", "(*bold*)", "a \\\\ b", "-x{loremipsum}y-",
        // an address that takes in the backslash of an escape leaves the bracket after it live
        "https://x.example/a\\[evil|https://evil.example]", "mailto:a@b\\[~admin]",
        // an address the URL parser refuses is read as text
        "http://%/-struck-/x", "https://1.2.3.999/_i_/", "https://x.example:99999/*b*/",
        "https://xn--a/-struck-/"})
    void markupInAValueIsReported(String value) {
        var reading = JiraWikiReader.read("Value: " + value + "\n");

        assertThat(reading.markup().size() + reading.codeBlocks().size()).isPositive();
    }

    @ParameterizedTest
    @ValueSource(strings = {"h1. Heading", "bq. quote", "* item", "# item", "- item", "|a|b|",
        "||a||b||", "----", "  * indented item"})
    void blockMarkupAtTheStartOfALineIsReported(String line) {
        assertThat(JiraWikiReader.read("Value: x\n" + line + "\n").markup()).hasSize(1);
        // After a label the same text starts no line, and is text.
        assertThat(JiraWikiReader.read("Value: " + line.strip() + "\n").markup()).isEmpty();
    }

    @Test
    void whatIsShownLeavesOutTheMarkupThatWasActedOn() {
        var reading = JiraWikiReader.read("a *bold* [label|https://evil.example] \\*kept\\* b");

        assertThat(reading.markup()).hasSize(2);
        assertThat(reading.text()).isEqualTo("a bold label|https://evil.example *kept* b");
    }

    /**
     * A backslash before a character it does not escape is kept, and two are no line break when
     * another follows in the same word, which is what spares a network path.
     */
    @Test
    void aBackslashIsDroppedOnlyBeforeACharacterItEscapes() {
        var reading = JiraWikiReader.read("\\*a \\:b \\\\server\\share \\");

        assertThat(reading.text()).isEqualTo("*a \\:b \\\\server\\share \\");
        assertThat(reading.markup()).isEmpty();
    }

    @Test
    void dashesBetweenSpacesBecomeTypography() {
        assertThat(JiraWikiReader.read("a -- b --- c --d").text()).isEqualTo("a – b — c --d");
    }

    @Test
    void aBareAddressIsLinkedToItselfAndReportedApart() {
        var reading = JiraWikiReader.read("see https://x.example/-/a_b_c, mailto:a@b.example.");

        assertThat(reading.markup()).isEmpty();
        assertThat(reading.addresses()).containsExactly("https://x.example/-/a_b_c", "mailto:a@b.example");
        assertThat(reading.text()).isEqualTo("see https://x.example/-/a_b_c, mailto:a@b.example.");
    }

    /** Each of these is linked whole by Atlassian's converter, which was run on them to find out. */
    @ParameterizedTest
    @ValueSource(strings = {
        "irc://x.example/room", "irc://u:p@x/", "irc://x:6667/", "ftps://x.example/a", "ftps://a_b/",
        "mailto://x.example", "mailto:a@b.example", "mailto:/x",
        "http://1", "http://0x7f.1/", "http://1.2.3", "http://1.2.3.4./", "https://010.1/",
        "http://0x/", "http://x:000080/", "http://x.example:/"})
    void anAddressTheUrlParserTakesIsLinked(String address) {
        assertThat(JiraWikiReader.read("Value: " + address + " end\n").addresses())
                .containsExactly(address);
    }

    /**
     * The converter links none of these, and nothing inside them. The last is the one place the
     * reader is narrower than the converter, which does link a host with a percent sign.
     */
    @ParameterizedTest
    @ValueSource(strings = {
        "mailto:", "mailto:)", "mailto://a<b", "mailto://a^b/x",
        "irc://a^b/", "irc://a<b", "irc://:80/", "irc://u@/x",
        "ftps://x:99999/", "ftps://x:8a/", "ftps://a\\\\b/",
        "http://", "http://x:65536/", "http://x:8a/", "http://xn--a/",
        "http://1.2.3.4.5/", "http://256.1.1.1/", "http://1.2.3.256/", "http://1.2.65536/",
        "http://1.16777216/", "http://4294967296/", "http://0x100000000/", "http://1.2.3.08/",
        "http://09/",
        "https://x.example%41/"})
    void anAddressTheUrlParserRefusesIsReadAsText(String address) {
        assertThat(JiraWikiReader.read("Value: " + address + " end\n").addresses()).isEmpty();
    }

    /**
     * The reader does not decode a percent sign or a punycode label in a host, so it cannot say
     * whether the converter links such an address (it does link the first of these). It reads the
     * address as text, and reports the backslash that a link would have taken in.
     */
    @ParameterizedTest
    @ValueSource(strings = {"https://x.example%41/", "http://xn--bcher-kva.example/"})
    void anAddressTheReaderCannotDecideIsHeldToBothReadings(String address) {
        var asText = JiraWikiReader.read("Value: " + address + "-struck-/ end\n");
        var asALink = JiraWikiReader.read("Value: " + address + "\\[~admin\\] end\n");

        assertThat(asText.markup()).containsExactly("formatting: -struck-");
        assertThat(asALink.markup())
                .containsExactly("an address that takes in a backslash if it is linked: " + address + "\\");
        assertThat(JiraWikiReader.read("Value: " + address + " end\n").markup()).isEmpty();
    }

    /** The converter knows the keyword and has nothing that reads it: the brace is text. */
    @Test
    void loremipsumIsNoMacro() {
        var reading = JiraWikiReader.read("Value: {loremipsum} {LOREMIPSUM} end\n");

        assertThat(reading.markup()).isEmpty();
        assertThat(reading.text()).isEqualTo("Value: {loremipsum} {LOREMIPSUM} end\n");
    }

    /**
     * White space is JavaScript's: U+FEFF and the no-break space are, the next-line control is
     * not. So two backslashes break the line before a U+FEFF, and a row of hyphens before a
     * no-break space is a rule.
     */
    @Test
    void whiteSpaceIsWhatJavaScriptTakesForIt() {
        var zeroWidthNoBreakSpace = Character.toString(0xFEFF);
        var nextLine = Character.toString(0x85);
        var noBreakSpace = Character.toString(0xA0);

        assertThat(JiraWikiReader.read("a\\\\" + zeroWidthNoBreakSpace + "b\\c").markup())
                .containsExactly("a forced line break");
        assertThat(JiraWikiReader.read("a\\\\" + nextLine + "b\\c").markup()).isEmpty();
        assertThat(JiraWikiReader.read("Value: x\n-----" + noBreakSpace + "y\n").markup()).hasSize(1);
        assertThat(JiraWikiReader.read("a --" + noBreakSpace + "b").text()).isEqualTo("a –" + noBreakSpace + "b");
    }

    /** With no link made of it, the colon of {@code mailto:} is free to start an emoticon. */
    @Test
    void aMailAddressWithNothingToShowIsNoLink() {
        var reading = JiraWikiReader.read("Value: mailto:) end\n");

        assertThat(reading.emoticons()).containsExactly(":)");
        assertThat(reading.text()).isEqualTo("Value: mailto:) end\n");
    }

    /**
     * The converter keeps a backslash in the text of a link and leaves it out of the target: run
     * on the first of these, it links to the host {@code good.exampleevil.example}.
     */
    @ParameterizedTest
    @ValueSource(strings = {"https://good.example\\evil.example/login", "https://x.example/a\\b",
        "mailto:a@b\\c"})
    void anAddressThatTakesInABackslashIsReported(String address) {
        var reading = JiraWikiReader.read("Value: " + address + " end\n");

        assertThat(reading.addresses()).containsExactly(address);
        assertThat(reading.markup()).containsExactly("an address that takes in a backslash: " + address);
    }

    @Test
    void aBlockHoldsItsContentAsWrittenUpToTheFirstClosingTag() {
        var reading = JiraWikiReader.read("{noformat}\n*a* [~b]\n{noformat}\n*c*{noformat}");

        assertThat(reading.codeBlocks()).containsExactly("*a* [~b]", "");
        assertThat(reading.markup()).containsExactly("formatting: *c*", "a {noformat} that is never closed");
    }

    @Test
    void emoticonsAreReportedApartFromMarkup() {
        var reading = JiraWikiReader.read("ok :) (x) (!) :Production (xy)");

        assertThat(reading.emoticons()).containsExactly(":)", "(x)", "(!)");
        assertThat(reading.markup()).isEmpty();
    }
}
