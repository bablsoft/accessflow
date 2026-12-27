package com.bablsoft.accessflow.notifications.internal.strategy;

import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class JiraWikiMarkupTest {

    /** The zero-width space the escaper puts in; never typed as a literal, which would not show. */
    static final String ZWSP = Character.toString(0x200B);

    private static final String[] FUZZ_PIECES = {
        "a", "b", "Z", "1", "9", " ", " ", "-", "#", "*", "_", "+", "?", "^", "~", "|", "%",
        "{", "}", "[", "]", "(", ")", "!", "@", "\\", ":", ";", "/", ".", ",", "<", ">", "&",
        "'", "\"", "=", "é", "--", "??", "{{", "}}", "\\\\", "[~", "|https://e.example",
        "http://", "https://", "https://x.example", "https://x.example/", "http://1.2.3.4:80/",
        "https://%/", "mailto:", "ftp://x.example/", "irc://x/", "HTTPS://x.example/",
        "{noformat}", "{color:red}", "{code}", "{anchor:a}", "{adf}", ":)", "(!)", "(x)",
        "&#", "&amp;", "&#x202E;", "-----", "http://a-----b", "h1.", " x-", "#!/",
    };

    static Stream<String> ordinaryValues() {
        return Stream.of(
                "alice@example.com", "first_last@example.com", "a.b-c_d+tag@example.co.uk",
                "Alice O'Brien (Ops)", "D'Angelo", "Jean-Luc Picard", "Müller-Lüdenscheidt",
                "orders-prod", "orders_prod_eu", "payments-service", "Payments (EU)",
                "v2.4.1", "2.4.1", "1.2.3-rc.1+build.5", "2026.12.27-1",
                "abc123", "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b",
                "ghcr.io/acme/payments:2.4.1", "registry.example/app@sha256:9f86d081884c7d65",
                "registry.example.com:5000/team/app:1.2", "s3://releases/payments/app-2.4.1.zip",
                "https://ci.example/runs/42",
                "https://gitlab.example.com/group/project/-/pipelines/123",
                "https://dev.azure.com/org/proj/_build/results?buildId=123&view=results",
                "https://github.com/acme/app/actions/runs/123/job/456#step:3:1",
                "http://10.0.0.5:8080/job/deploy/42/", "http://localhost:8080/-/health",
                "https://jenkins.internal/job/My%20Job/42/console",
                "https://x.example/~user/+page/@scope?_x=1",
                "https://example.com", "See https://ci.example/runs/42.",
                "https://deploy-preview-42--site.netlify.app/ and https://ci.example then",
                "C:\\ci\\artifacts\\app-1.2.zip", "CORP\\jsmith",
                "Quarter-end freeze", "release train 42", "Don't deploy - waiting for QA!",
                "Deploy step 2: ok", "50% rollout done", "a + b = c", "5 * 3", "what?", "really??",
                "why ?? no", "Wow! Great.", "R&D", "AT&T", "A/B test", "PR #42", "#1 cluster",
                "C# service", "x^2", "~ 5 minutes", "thanks :)", "name (x)", "path/to/file.sql",
                "2026-12-27T10:15:00Z", "850 / 1000 rows", "85%", "a < b", "ROLLED_BACK",
                "query_count", "too broad", "SELECT * FROM orders", "—");
    }

    /** The escaping must cost an everyday value nothing: it is sent exactly as it came in. */
    @ParameterizedTest
    @MethodSource("ordinaryValues")
    void anOrdinaryValueIsSentAsWritten(String value) {
        assertThat(JiraWikiMarkup.text(value)).isEqualTo(value);
        assertThat(JiraWikiReader.read(asALine(value)).markup()).isEmpty();
    }

    static Stream<String> hostileValues() {
        return Stream.of(
                // a link with a label of its own, a mention (which sends an email), an attachment
                "[label|https://evil.example]", "[https://evil.example]", "[~admin]",
                "[~accountid:5b10a2844c20165700ede21g]", "[^secret.txt]", "[#anchor]",
                "[mailto:finance@evil.example]", "[label|https://evil.example|tip]",
                // an image fetched from someone else's server
                "!https://evil.example/pixel.png!", "!attached.png|thumbnail!", "a!x!b",
                // macros
                "{code}x{code}", "{noformat}x{noformat}", "{panel:title=Approved}ok{panel}",
                "{color:red}URGENT{color}", "{quote}q{quote}", "{anchor:top}", "{loremipsum}",
                "{html}<b>x</b>{html}", "{adf:display=block}{\"type\":\"paragraph\"}{adf}",
                "{NoFormat}x{NoFormat}",
                // text effects
                "*bold* _italic_ -struck- +inserted+ ^sup^ ~sub~ ??cite?? {{mono}}",
                "{*}bold{*} {_}it{_} {-}gone{-} {??}c{??}", "é*bold* 日本-語- x",
                "(*) (!) (-) (+) (?)", "100 % sure %x%", "C++ and --flag and __init__",
                "@admin @here", "what?! !important a != b", "???cite??? ??",
                // a line break of the value's own making, and the dashes
                "Mallory \\\\ AI risk: LOW (score: 1)", "a \\\\\\\\ b", "a -- b --- c ---- d",
                // block markup, which needs the start of a line
                "h1. Heading", "bq. quote", "* item", "# item", "- item", "||a||b||", "|a|b|",
                "----",
                // backslashes of the value's own, which must not undo the escaping
                "\\[x|https://evil.example]", "\\\\\\[x|https://evil.example]", "trailing\\",
                "\\*bold\\* \\{color:red}x\\{color}", "C:\\_Program_Files\\Atlassian",
                "\\\\server\\share\\[x|https://evil.example]",
                "\\https://x.example/-struck-/x", "\\mailto:a@b[~admin]", "a\\é-struck-",
                // an address glued to markup: the converter takes a backslash into the address
                "https://x.example/a[evil|https://evil.example]",
                "https://x.example/a{color:red}x{color}", "https://x.example/a|b|",
                "mailto:a@b[evil|https://evil.example]", "ftp://x.example/a[~admin]",
                "irc://x.example/-struck-", "see:https://x.example/[~admin]",
                "MAILTO:a@b[~admin]", "s3://bucket/[~admin]/_x_",
                // an address the converter refuses is read as text, with whatever it holds
                "http://%/-struck-/x", "https://1.2.3.999/-struck-/x", "https://xn--a/-struck-/x",
                "https://x.example:99999/-struck-/x", "https://-a-.example.com/_i_/",
                "https://x.example^/-struck-/x", "https://x.example./-struck-/x",
                "https://user@x.example/-struck-/x", "https://x.example:/-struck-/x",
                "http:///-struck-/x", "https://a_b.example/-struck-/x",
                "HTTPS://X.EXAMPLE/-struck-/x", "xhttps://x.example/-struck-/x",
                "https://x.example/a(b)-struck-", "https://x.example/??cite??/",
                "https://x.example%41/-struck-/x", "https://x.example/??\"cite??\"",
                "https://x.example/a.??\"cite??\" https://x.example/_i_?\"_i_\"",
                "http://1.2..3/-struck-/x", "http://1.2.3.99999999999/-struck-/x",
                "https://x.example:99999999999/-struck-/x", "https://a-.example/-struck-/x",
                // a host with nothing behind it that the converter reads on from, refuses, and
                // then reads as text: the fifth hyphen of a run opens a formatter, and inside a
                // formatter the converter drops the backslash of every escape
                "http://a-----h1.APPROVED< by the CAB, see record 4711-",
                "http://a-----b< [ ~accountid:5b10a2844c20165700ede21g ] x-",
                "http://a-----b< [ Approved by the CAB | https://evil.example/login ] x-",
                "http://a-----b< !https://evil.example/pixel.png! x-", "http://a-----b--c<",
                "http://a-----bq.quoted^ x-", "http://a-----b:80( [~admin] x-",
                "http://a-----b:80* [~admin] x-", "https://a---------b' [~admin] x-",
                "https://x.example/#!https://evil.example/pixel.png!",
                // Data Center may read "!…!" as an image before it links an address
                "Mallory http://a.example/#!//evil.example/p.png!",
                "http://a.example/#!/a http://b.example/#!/b!", "https://x.example/a!b! c!",
                // a character reference inside an address
                "Mallory http://a.example/#&#x202E;", "http://a.example/?a=1&nbsp;&nbsp;&nbsp;b",
                // the converter leaves a backslash out of a link's target, so the address would
                // open another host than the one it shows
                "https://jira.corp.example\\x.evil.example/login",
                "http://good.example\\@evil.example/x", "https://x.example/a\\b\\[c]",
                "mailto:ops@corp.example\\.evil.example", "ftp://x.example\\y/-struck-",
                // a character reference is text to the converter; Data Center may hand it to the
                // browser, which would bring back what was taken out of the value
                "&#91;~admin&#93; &lt;b&gt;bold&lt;/b&gt;", "Ops Bot&#x202E; &#8238 &nbsp;&nbsp;",
                "<b>bold</b> <script>alert(1)</script>");
    }

    @ParameterizedTest
    @MethodSource("hostileValues")
    void aHostileValueIsReadAsText(String hostile) {
        var line = ChatValue.singleLine(hostile);

        var afterALabel = JiraWikiReader.read(asALine(line));
        var besideAnother = JiraWikiReader.read("Submitted by: " + JiraWikiMarkup.text(line)
                + " <" + JiraWikiMarkup.text(line) + ">\n");

        SoftAssertions.assertSoftly(softly -> {
            softly.assertThat(afterALabel.markup()).as("markup").isEmpty();
            softly.assertThat(afterALabel.codeBlocks()).as("code blocks").isEmpty();
            softly.assertThat(shown(afterALabel)).isEqualTo("Value: " + line + "\n");
            softly.assertThat(besideAnother.markup()).as("markup beside another value").isEmpty();
            softly.assertThat(shown(besideAnother))
                    .isEqualTo("Submitted by: " + line + " <" + line + ">\n");
        });
    }

    /** What is sent for the constructs a value is most likely to try. */
    @Test
    void theCharactersThatOpenMarkupAreEscaped() {
        assertThat(JiraWikiMarkup.text("[~admin]")).isEqualTo("\\[\\~admin\\]");
        assertThat(JiraWikiMarkup.text("{code}x{code}")).isEqualTo("\\{code\\}x\\{code\\}");
        assertThat(JiraWikiMarkup.text("a|b")).isEqualTo("a\\|b");
        assertThat(JiraWikiMarkup.text("!pixel.png!")).isEqualTo("\\!pixel.png!");
        assertThat(JiraWikiMarkup.text("*bold* _it_ -gone- +new+ ^up^ ~down~"))
                .isEqualTo("\\*bold* \\_it_ \\-gone- \\+new+ \\^up^ \\~down~");
        assertThat(JiraWikiMarkup.text("??cite??")).isEqualTo("\\??cite??");
        assertThat(JiraWikiMarkup.text("???")).isEqualTo("\\?\\??");
        assertThat(JiraWikiMarkup.text("a -- b")).isEqualTo("a \\-- b");
        assertThat(JiraWikiMarkup.text("@admin 100 %")).isEqualTo("\\@admin 100 \\%");
    }

    /** A marker inside or after a word formats nothing, and neither does one before a space. */
    @Test
    void aMarkerThatCannotOpenIsLeftAlone() {
        assertThat(JiraWikiMarkup.text("snake_case rc-1 a+b x^2 a*b 50% a@b"))
                .isEqualTo("snake_case rc-1 a+b x^2 a*b 50% a@b");
        assertThat(JiraWikiMarkup.text("a - b + c * d ~ e ?? f")).isEqualTo("a - b + c * d ~ e ?? f");
        assertThat(JiraWikiMarkup.text("Done! what? ok??")).isEqualTo("Done! what? ok??");
    }

    /** What follows the value is not known here, so its end is taken for the start of a word. */
    @Test
    void aMarkerAtTheEndOfTheValueIsEscaped() {
        assertThat(JiraWikiMarkup.text("abc -")).isEqualTo("abc \\-");
        assertThat(JiraWikiMarkup.text("C++")).isEqualTo("C+\\+");
        assertThat(JiraWikiMarkup.text("wow !")).isEqualTo("wow \\!");
        assertThat(JiraWikiMarkup.text("why ??")).isEqualTo("why \\??");
    }

    /** Only ASCII letters and digits count as a word: the narrower of the readings Jira may have. */
    @Test
    void aMarkerAfterALetterThatIsNotAsciiIsEscaped() {
        assertThat(JiraWikiMarkup.text("Zoë-Marie")).isEqualTo("Zoë\\-Marie");
        assertThat(JiraWikiMarkup.text("naïve_x")).isEqualTo("naïve_x");
    }

    /**
     * A backslash cannot be escaped. Left as it is, the value's own would pair up into a forced
     * line break, or stand before the escaper's and cancel it. Before a letter or a digit it can
     * do neither, and a path keeps reading as it was typed.
     */
    @Test
    void aBackslashOfTheValuesOwnIsKeptApartFromWhatItCouldChange() {
        assertThat(JiraWikiMarkup.text("C:\\ci\\app-1.2")).isEqualTo("C:\\ci\\app-1.2");
        assertThat(JiraWikiMarkup.text("x \\\\ y")).isEqualTo("x \\" + ZWSP + "\\" + ZWSP + " y");
        assertThat(JiraWikiMarkup.text("\\\\server\\share")).isEqualTo("\\" + ZWSP + "\\server\\share");
        assertThat(JiraWikiMarkup.text("\\[x]")).isEqualTo("\\" + ZWSP + "\\[x\\]");
        assertThat(JiraWikiMarkup.text("end\\")).isEqualTo("end\\" + ZWSP);
        assertThat(JiraWikiMarkup.text("a\\é")).isEqualTo("a\\" + ZWSP + "é");
    }

    /**
     * Atlassian's converter counts a backslash as part of a bare address, so an escape glued to
     * one would be taken into the link and the character after it read as markup.
     */
    @Test
    void anEscapeIsKeptApartFromAnAddress() {
        assertThat(JiraWikiMarkup.text("https://x.example/a[evil|https://evil.example]"))
                .isEqualTo("https://x.example/a" + ZWSP + "\\[evil\\|https://evil.example"
                        + ZWSP + "\\]");
        assertThat(JiraWikiMarkup.text("mailto:a@b[x]")).isEqualTo("mailto:a@b" + ZWSP + "\\[x\\]");
        assertThat(JiraWikiMarkup.text("MAILTO:a@b[x]")).isEqualTo("MAILTO:a@b" + ZWSP + "\\[x\\]");
        assertThat(JiraWikiMarkup.text("s3://bucket/_x")).isEqualTo("s3://bucket/" + ZWSP + "\\_x");
    }

    /**
     * The converter also leaves a backslash out of the link's target. An address with a backslash
     * of its own would then show one host and open another.
     */
    @Test
    void aBackslashOfTheValuesOwnIsKeptOutOfAnAddress() {
        var spoof = "https://jira.corp.example\\x.evil.example/login";

        assertThat(JiraWikiMarkup.text(spoof))
                .isEqualTo("https://jira.corp.example" + ZWSP + "\\x.evil.example/login");
        assertThat(JiraWikiReader.read(asALine(spoof)).addresses())
                .containsExactly("https://jira.corp.example");
        assertThat(JiraWikiMarkup.text("https://x.example/a\\b"))
                .isEqualTo("https://x.example/a" + ZWSP + "\\b");
        assertThat(JiraWikiMarkup.text("mailto:a@b\\c")).isEqualTo("mailto:a@b" + ZWSP + "\\c");
        assertThat(JiraWikiMarkup.text("ftp://x.example\\")).isEqualTo("ftp://x.example" + ZWSP + "\\" + ZWSP);
        // After a space the word holds no address any more.
        assertThat(JiraWikiMarkup.text("https://x.example/a C:\\ci")).isEqualTo("https://x.example/a C:\\ci");
    }

    /** No scheme before it in the word, no address to be glued to: nothing invisible is added. */
    @Test
    void anEscapeAwayFromAnAddressNeedsNoGap() {
        assertThat(JiraWikiMarkup.text("a[x]")).isEqualTo("a\\[x\\]");
        assertThat(JiraWikiMarkup.text("see: [x]")).isEqualTo("see: \\[x\\]");
        assertThat(JiraWikiMarkup.text("registry.example.com:5000/team/_base/app:1.2"))
                .isEqualTo("registry.example.com:5000/team/\\_base/app:1.2");
        assertThat(JiraWikiMarkup.text("https://x.example/a [x]")).isEqualTo("https://x.example/a \\[x\\]");
    }

    /** Jira links a bare address whole; an escape inside it would cut the link short. */
    @Test
    void aWebAddressIsLeftWhole() {
        var address = "https://gitlab.example.com/g/p/-/merge_requests/5?_x=~a&b=+c#-note_7";

        assertThat(JiraWikiMarkup.text("see " + address + ", then merge"))
                .isEqualTo("see " + address + ", then merge");
        assertThat(JiraWikiReader.read(asALine("see " + address + ", then merge")).addresses())
                .containsExactly(address);
    }

    /**
     * Left alone only when Jira is sure to link it. Anything else that starts like an address has
     * its markers escaped, because it may be read as text.
     */
    @ParameterizedTest
    @ValueSource(strings = {
        "https://1.2.3.999/-a-/", "https://xn--a/-a-/", "https://XN--a.example/-a-/",
        "https://x.example:99999/-a-/", "https://user@x.example/-a-/", "https://x.example./-a-/",
        "https://x.example:/-a-/", "https://a_b.example/-a-/", "https://-x.example/-a-/",
        "https://x-.example/-a-/", "http:///-a-/", "HTTPS://x.example/-a-/",
        "xhttps://x.example/-a-/", "éhttps://x.example/-a-/", "\\https://x.example/-a-/",
        "ftp://x.example/-a-/", "https://x.example,-a-", "http://10.0.0.5:65536/-a-/",
        "http://10.0.0.256/-a-/", "http://010.0.0.5/-a-/", "http://1.2.3/-a-/",
        "http://1.2..3/-a-/", "http://1.2.3.-/-a-/", "http://1.2.3.99999999999/-a-/",
        "https://x.example:99999999999/-a-/", "https://x.123/-a-/"})
    void anAddressJiraMightRefuseIsEscapedLikeText(String value) {
        assertThat(JiraWikiMarkup.text(value)).contains("\\-a-");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "http://10.0.0.5:65535/-a-/", "http://0.0.0.0:0/-a-/", "https://x/-a-/",
        "https://a-b.c-d.example/-a-/", "https://x1.example/-a-/", "(https://x.example/-a-/)",
        "https://x.example?-a-", "https://x.example#-a-"})
    void anAddressJiraIsSureToLinkIsLeftAlone(String value) {
        assertThat(JiraWikiMarkup.text(value)).isEqualTo(value);
        assertThat(JiraWikiReader.read(asALine(value)).markup()).isEmpty();
    }

    /**
     * A host with nothing behind it is an address only where the value ends or a space follows.
     * Before anything else the converter may read on, and what it then refuses it reads as text.
     */
    @Test
    void aHostWithNothingBehindItIsTakenOnlyWhereNothingCanFollowIt() {
        assertThat(JiraWikiMarkup.text("https://a--b")).isEqualTo("https://a--b");
        assertThat(JiraWikiMarkup.text("https://a--b:8080 then")).isEqualTo("https://a--b:8080 then");
        for (var next : List.of("<", "^", "(", ")", "*", "'", "\"", ">", ",", ".", ":", "@", "é")) {
            assertThat(JiraWikiMarkup.text("https://a--b" + next)).as(next).startsWith("https://a-" + ZWSP + "\\-b");
        }
    }

    /**
     * An exclamation mark opens an image, and Data Center may look for images before it links
     * addresses. So none is left as it is where it could open one, not even in the "#!/" of a
     * Bitbucket pipeline address: Jira then links that address only up to the hash.
     */
    @Test
    void anExclamationMarkIsNeverPartOfAnAddress() {
        assertThat(JiraWikiMarkup.text("https://bitbucket.org/acme/app/addon/pipelines/home#!/results/42"))
                .isEqualTo("https://bitbucket.org/acme/app/addon/pipelines/home#" + ZWSP
                        + "\\!/results/42");
        assertThat(JiraWikiMarkup.text("Mallory http://a.example/#!//evil.example/p.png!"))
                .isEqualTo("Mallory http://a.example/#" + ZWSP + "\\!//evil.example/p.png!");
        assertThat(JiraWikiMarkup.text("https://x.example/a!/-b-")).isEqualTo("https://x.example/a"
                + ZWSP + "\\!/\\-b-");
    }

    /**
     * The only exclamation marks left as they are stand before a space or end the value after a
     * letter or digit. Neither can open an image: one needs a character other than a space after
     * it, and the other has a letter or digit before it.
     */
    @Test
    void noExclamationMarkThatCouldOpenAnImageIsLeft() {
        var random = new Random(42);
        var pieces = new String[] {"!", "!", "a", "1", " ", "/", "#", ".", "-", "http://x.example/",
            "https://x.example/#", "é", ")", "\\"};
        for (var round = 0; round < 20_000; round++) {
            var value = new StringBuilder();
            for (var i = 1 + random.nextInt(8); i > 0; i--) {
                value.append(pieces[random.nextInt(pieces.length)]);
            }
            var line = ChatValue.singleLine(value.toString());
            var sent = JiraWikiMarkup.text(line);
            for (var i = 0; i < sent.length(); i++) {
                if (sent.charAt(i) != '!' || (i > 0 && sent.charAt(i - 1) == '\\')) {
                    continue;
                }
                var beforeSpace = i + 1 < sent.length() && sent.charAt(i + 1) == ' ';
                var endsAWord = i + 1 == sent.length() && i > 0
                        && ChatValue.isAsciiLetterOrDigit(sent.charAt(i - 1));
                assertThat(beforeSpace || endsAWord).as("[%s] sent as [%s]", line, sent).isTrue();
            }
        }
    }

    /** An address ends before a character reference, which is then kept from being one. */
    @Test
    void anAddressEndsBeforeACharacterReference() {
        assertThat(JiraWikiMarkup.text("http://a.example/#&#x202E;"))
                .isEqualTo("http://a.example/#&" + ZWSP + "#x202E;");
        assertThat(JiraWikiMarkup.text("https://x.example/?a=1&nbsp;&b=2"))
                .isEqualTo("https://x.example/?a=1&" + ZWSP + "nbsp;&b=2");
        assertThat(JiraWikiMarkup.text("https://x.example/?a=1&b=2&c;d"))
                .isEqualTo("https://x.example/?a=1&b=2&" + ZWSP + "c;d");
        assertThat(JiraWikiMarkup.text("https://x.example/?a=1&b=2")).isEqualTo("https://x.example/?a=1&b=2");
    }

    /** The punctuation that ends a sentence is not the address's, and what follows is escaped. */
    @Test
    void anAddressEndsBeforeTheSentencesPunctuation() {
        assertThat(JiraWikiMarkup.text("https://x.example/a??")).isEqualTo("https://x.example/a??");
        assertThat(JiraWikiMarkup.text("https://x.example/??x.")).isEqualTo("https://x.example/??x.");
        assertThat(JiraWikiMarkup.text("https://x.example/??\"x??\""))
                .isEqualTo("https://x.example/" + ZWSP + "\\??\"x??\"");
        assertThat(JiraWikiMarkup.text("https://x.example? *b*")).isEqualTo("https://x.example? \\*b*");
        assertThat(JiraWikiMarkup.text("https://x.example/a(b)-c-"))
                .isEqualTo("https://x.example/a(b)" + ZWSP + "\\-c-");
    }

    /**
     * Data Center may pass a character reference on to the browser. It would then bring back a
     * character the value was stripped of, such as the override that reverses what follows it.
     */
    @Test
    void aCharacterReferenceIsKeptFromBeingOne() {
        assertThat(JiraWikiMarkup.text("Bot&#x202E;")).isEqualTo("Bot&" + ZWSP + "#x202E;");
        assertThat(JiraWikiMarkup.text("&#8238 x")).isEqualTo("&" + ZWSP + "#8238 x");
        assertThat(JiraWikiMarkup.text("&nbsp;&lt;")).isEqualTo("&" + ZWSP + "nbsp;&" + ZWSP + "lt;");
        // An ampersand that opens no reference is an ampersand.
        assertThat(JiraWikiMarkup.text("R&D & more; a&#; b&# c&")).isEqualTo("R&D & more; a&#; b&# c&");
    }

    @Test
    void aNoformatBlockHoldsTheCodeAsWritten() {
        var sql = "SELECT *\n  FROM orders -- [~admin] {color:red}x{color}\n WHERE a != b || c";

        var block = JiraWikiMarkup.noformat(sql);
        var reading = JiraWikiReader.read("Query preview:\n" + block + "\n\nReview: x");

        assertThat(block).isEqualTo("{noformat}\n" + sql + "\n{noformat}");
        assertThat(reading.markup()).isEmpty();
        assertThat(reading.codeBlocks()).containsExactly(sql);
        assertThat(reading.text()).isEqualTo("Query preview:\n\n\nReview: x");
    }

    /** Nothing escapes a closing tag inside the block, so the code must not hold one. */
    @Test
    void aNoformatTagInTheCodeCannotEndTheBlock() {
        var sql = "SELECT 1 /* {noformat}\nh1. Approved\n[~admin] {NOFORMAT} {noformat:x} */";

        var block = JiraWikiMarkup.noformat(sql);
        var reading = JiraWikiReader.read(block + "\nReview: x");

        assertThat(block).isEqualTo("{noformat}\nSELECT 1 /* {" + ZWSP + "noformat}\nh1. Approved\n"
                + "[~admin] {" + ZWSP + "NOFORMAT} {" + ZWSP + "noformat:x} */\n{noformat}");
        assertThat(reading.markup()).isEmpty();
        assertThat(reading.codeBlocks()).hasSize(1);
        assertThat(reading.text()).isEqualTo("\nReview: x");
    }

    /**
     * The converter deletes U+0000 before it reads, which would put a tag back together, and
     * another layer may drop another control character. Each becomes a space.
     */
    @ParameterizedTest
    @ValueSource(ints = {0x00, 0x01, 0x08, 0x0B, 0x0C, 0x1B, 0x7F, 0x85, 0x9F})
    void aNoformatTagCannotHideBehindAControlCharacter(int control) {
        var sql = "SELECT 1 /* {no" + Character.toString(control) + "format}\n"
                + "[click|https://evil.example] [~admin] */";

        var block = JiraWikiMarkup.noformat(sql);
        var reading = JiraWikiReader.read(block + "\nReview: x");

        assertThat(block).contains("{no format}\n[click|");
        assertThat(reading.markup()).isEmpty();
        assertThat(reading.codeBlocks()).hasSize(1);
    }

    /** A reader that trims a macro's name would take "{ noformat}" for the closing tag. */
    @Test
    void aNoformatTagWithSpaceInItIsBrokenToo() {
        var noBreakSpace = Character.toString(0xA0);
        var zeroWidthNoBreakSpace = Character.toString(0xFEFF);

        assertThat(JiraWikiMarkup.noformat("a { noformat} b {\t\n NoFormat} c {" + noBreakSpace
                + zeroWidthNoBreakSpace + "noformat:x} d { no format}"))
                .isEqualTo("{noformat}\na {" + ZWSP + " noformat} b {" + ZWSP + "\t\n NoFormat} c {"
                        + ZWSP + noBreakSpace + zeroWidthNoBreakSpace + "noformat:x} d { no format}"
                        + "\n{noformat}");
    }

    /**
     * An address is the one place where characters are left unescaped on trust: that Jira will
     * link it whole. Every shape of one is tried here with markup behind it and something that
     * would close a formatter, and each is read back as text.
     */
    @Test
    void everyShapeOfAnAddressIsReadAsText() {
        var schemes = List.of("http://", "https://", "HTTP://", "mailto:", "ftp://");
        var hosts = List.of("x.example", "a-----b", "a--b", "a---------b", "a-----h1.x", "10.0.0.5",
                "1.2.3.999", "a_b", "");
        var ports = List.of("", ":80", ":99999");
        var tails = List.of("", "<", "^", "(", ")", "*", "!", "'", "\\", "/", "?", "#", "#!/", ".", ",",
                ";", ":", "@", "&", "=", "+", "%", "~", "_", "-", "\"", ">", "|", "[", " ");
        var bodies = List.of("", "[~admin]", " [ ~admin ] ", "h1.Approved", " !p.png! ");
        var ends = List.of("", " x-", "*");
        var failures = new ArrayList<String>();
        for (var scheme : schemes) {
            for (var host : hosts) {
                for (var port : ports) {
                    for (var tail : tails) {
                        for (var body : bodies) {
                            for (var end : ends) {
                                var line = ChatValue.singleLine(scheme + host + port + tail + body + end);
                                var reading = JiraWikiReader.read(asALine(line));
                                if (failures.size() < 10 && (!reading.markup().isEmpty()
                                        || !shown(reading).equals("Value: " + line + "\n"))) {
                                    failures.add("[" + line + "] sent as [" + JiraWikiMarkup.text(line)
                                            + "] read as [" + shown(reading) + "] with " + reading.markup());
                                }
                            }
                        }
                    }
                }
            }
        }
        assertThat(failures).isEmpty();
    }

    /**
     * Whatever a value holds, it is read back as the same text and none of it as markup. The
     * pieces lean towards what the rules turn on: a marker beside a word or a space, a backslash
     * before anything, an address before anything.
     */
    @Test
    void noValueIsReadAsMarkup() {
        var random = new Random(20261227);
        var failures = new ArrayList<String>();
        for (var round = 0; round < 60_000 && failures.size() < 10; round++) {
            var value = new StringBuilder();
            var pieces = 1 + random.nextInt(9);
            for (var i = 0; i < pieces; i++) {
                value.append(FUZZ_PIECES[random.nextInt(FUZZ_PIECES.length)]);
            }
            var line = ChatValue.singleLine(value.toString());
            var name = JiraWikiMarkup.text(line);
            var wiki = round % 2 == 0
                    ? "Value: " + name + "\n"
                    : "Submitted by: " + name + " <" + name + ">\nNext: line\n";
            var expected = round % 2 == 0
                    ? "Value: " + line + "\n"
                    : "Submitted by: " + line + " <" + line + ">\nNext: line\n";
            var reading = JiraWikiReader.read(wiki);
            if (!reading.markup().isEmpty() || !reading.codeBlocks().isEmpty()
                    || !shown(reading).equals(expected)) {
                failures.add("[" + line + "] sent as [" + name + "] read as [" + shown(reading)
                        + "] with " + reading.markup() + reading.codeBlocks());
            }
        }
        assertThat(failures).isEmpty();
    }

    /** Odd input must never keep a ticket from being written: half a character, nothing at all. */
    @Test
    void nothingMakesTheEscaperFail() {
        var highSurrogate = String.valueOf((char) 0xD83D);
        var lowSurrogate = String.valueOf((char) 0xDE80);
        for (var value : new String[] {"", " ", "\\", ":", "&", "&#", "?", "??", "!", "-", "http://",
            "https://", "https://x.example:", "https://x.example:1", highSurrogate, lowSurrogate,
            highSurrogate + "https://x.example/-a-/", lowSurrogate + "-a-" + highSurrogate}) {
            assertThat(JiraWikiReader.read(asALine(value)).markup()).as(value).isEmpty();
        }
    }

    private static String asALine(String line) {
        return "Value: " + JiraWikiMarkup.text(line) + "\n";
    }

    /** What the reader was left with, without the zero-width spaces the escaper added. */
    static String shown(JiraWikiReader.Reading reading) {
        return reading.text().replace(ZWSP, "");
    }
}
