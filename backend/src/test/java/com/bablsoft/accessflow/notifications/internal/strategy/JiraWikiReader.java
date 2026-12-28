package com.bablsoft.accessflow.notifications.internal.strategy;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Reads Jira wiki markup and says what in it is still markup. It restates, rule by rule, the
 * tokenizer of Atlassian's own wiki-markup-to-document converter
 * ({@code @atlaskit/editor-wikimarkup-transformer} 12.2.8: {@code parser/text.js},
 * {@code tokenize/keyword.js}, {@code tokenize/common-formatter.js},
 * {@code tokenize/common-macro.js}, {@code tokenize/link-text.js}, {@code utils/escape.js}), which
 * quotes Jira's own patterns for the escape, the forced line break and the dashes. So it finds a
 * rule {@link JiraWikiMarkup} got wrong or left out, and how the rules act on one another: an
 * address that takes in the backslash of an escape, an address the converter refuses and then
 * reads as text. It was compared with the converter itself, record by record, on what the
 * escaper sends. It is not the Data Center renderer, which is not open source.
 *
 * <p>A test wants two things of a {@link Reading}: no {@link Reading#markup() markup}, and a
 * {@link Reading#text() text} equal to what was meant to be shown. The second catches what the
 * first cannot, such as a backslash that was not consumed.
 */
final class JiraWikiReader {

    /**
     * What a reader is left with.
     *
     * @param text       what is shown, without the markup that was acted on; an address keeps
     *                   its {@code mailto:}, which Jira leaves out of the link's text
     * @param markup     everything that was acted on as markup, one entry each
     * @param addresses  the bare addresses that were linked to themselves
     * @param codeBlocks the contents of the {@code {noformat}} and {@code {code}} blocks
     * @param emoticons  the emoticon codes that were drawn as icons
     */
    record Reading(String text, List<String> markup, List<String> addresses,
                   List<String> codeBlocks, List<String> emoticons) {
    }

    private static final String ESCAPABLE = "-#*_+?^~|%{}[]()!@";
    private static final char NONE = 0;

    /** What JavaScript's {@code \s} matches, which is neither Java's nor Unicode's white space. */
    private static final String SPACES = "\\x09-\\x0D \\xA0\\x{1680}\\x{2000}-\\x{200A}\\x{2028}"
            + "\\x{2029}\\x{202F}\\x{205F}\\x{3000}\\x{FEFF}";
    private static final String SPACE = "[" + SPACES + "]";
    private static final Pattern ONE_SPACE = Pattern.compile(SPACE);

    private static final Pattern QUOTE = Pattern.compile("^bq\\.");
    private static final Pattern HEADING = Pattern.compile("^h[1-6]\\.");
    private static final Pattern RULER = Pattern.compile("^-{4,5}(" + SPACE + "|$)");
    private static final Pattern LEADING_TRIPLE_DASH = Pattern.compile("^-{3}" + SPACE);
    private static final Pattern LEADING_DOUBLE_DASH = Pattern.compile("^-{2}" + SPACE);
    private static final Pattern LIST = Pattern.compile("^([*#]{1,20}|-) ");
    private static final Pattern TABLE = Pattern.compile("^\\|{1,2}");
    private static final Pattern MULTI_DASH = Pattern.compile("^-{4,}(" + SPACE + "|$)");
    private static final Pattern FORCED_LINE_BREAK =
            Pattern.compile("^\\\\{2}(?![^" + SPACES + "]*\\\\)");
    private static final Pattern LINK = Pattern.compile("^\\[([^\\[\\]\\n]+)]");
    private static final Pattern ADDRESS = Pattern.compile(
            "^((?:(?:https?|ftps?)://)|irc://|mailto:)"
                    + "([\\w?!~^/\\\\#$%&'()*+,\\-./:;<=@]*[\\w~^/\\\\#$%&'()*+,\\-/:;<=@])",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern BAD_ADDRESS_END = Pattern.compile("[.,>)\\];}\"'!]*$");

    /**
     * Keyword and whether it is matched whatever its case, in the converter's order. The
     * converter also knows {@code {loremipsum}} as a keyword and then has nothing that reads it,
     * so there the brace is text.
     */
    private static final List<Map.Entry<String, Boolean>> MACROS = List.of(
            Map.entry("adf", true), Map.entry("anchor", true), Map.entry("code", true),
            Map.entry("quote", true), Map.entry("noformat", true), Map.entry("panel", true),
            Map.entry("color", false));
    private static final List<String> UNPAIRED_MACROS = List.of("anchor");

    /** The converter's keyword table, in its order: the first that the text starts with wins. */
    private static final List<String[]> KEYWORDS = List.of(
            new String[] {"[", "LINK"},
            new String[] {"http", "ADDRESS"}, new String[] {"ftp", "ADDRESS"},
            new String[] {"jamfselfservice", "ADDRESS"}, new String[] {"irc", "ADDRESS"},
            new String[] {"mailto", "ADDRESS"},
            new String[] {"\\\\", "FORCED_LINE_BREAK"},
            new String[] {"\r", "LINE_BREAK"}, new String[] {"\n", "LINE_BREAK"},
            new String[] {"!", "!"},
            new String[] {"----", "MULTI_DASH"}, new String[] {"---", "TRIPLE_DASH"},
            new String[] {"--", "DOUBLE_DASH"},
            new String[] {"{-}", "-"}, new String[] {"{+}", "+"}, new String[] {"{*}", "*"},
            new String[] {"{^}", "^"}, new String[] {"{~}", "~"}, new String[] {"{_}", "_"},
            new String[] {"{{{}", "{{"}, new String[] {"{??}", "??"},
            new String[] {"-", "-"}, new String[] {"+", "+"}, new String[] {"*", "*"},
            new String[] {"^", "^"}, new String[] {"~", "~"}, new String[] {"_", "_"},
            new String[] {"{{", "{{"}, new String[] {"??", "??"});

    private static final List<String> EMOTICONS = List.of(
            ":)", ":-)", ":(", ":-(", ":P", ":-P", ":p", ":-p", ":D", ":-D", ";)", ";-)",
            "(y)", "(n)", "(i)", "(/)", "(x)", "(!)", "(+)", "(-)", "(?)", "(on)", "(off)",
            "(*)", "(*y)", "(*r)", "(*g)", "(*b)", "(flag)", "(flagoff)");

    private final String input;
    private final StringBuilder text = new StringBuilder();
    private final List<String> markup = new ArrayList<>();
    private final List<String> addresses = new ArrayList<>();
    private final List<String> codeBlocks = new ArrayList<>();
    private final List<String> emoticons = new ArrayList<>();
    private String lastPiece = "";

    private JiraWikiReader(String input) {
        this.input = input;
    }

    static Reading read(String wiki) {
        // The converter deletes U+0000 before it reads anything.
        var reader = new JiraWikiReader(wiki.replace(String.valueOf((char) 0), ""));
        reader.parse();
        return new Reading(reader.text.toString(), List.copyOf(reader.markup),
                List.copyOf(reader.addresses), List.copyOf(reader.codeBlocks),
                List.copyOf(reader.emoticons));
    }

    private void parse() {
        var index = 0;
        var atLineStart = true;
        while (index < input.length()) {
            var c = input.charAt(index);
            var rest = input.substring(index);
            if (atLineStart) {
                if (c == ' ' || c == '\t') {
                    index++;
                    continue;
                }
                atLineStart = false;
                var block = leadingBlock(rest);
                if (block != null) {
                    var lineEnd = lineEnd(index);
                    markup.add(block + " at the start of a line: " + input.substring(index, lineEnd));
                    push(input.substring(index, lineEnd));
                    index = lineEnd;
                    continue;
                }
                var dash = leadingDash(rest);
                if (dash != null) {
                    index += token(dash, index);
                    continue;
                }
            }
            var macro = lastPiece.endsWith("{") ? null : macroKeyword(rest);
            if (macro != null) {
                index += macro(macro, index);
                continue;
            }
            var keyword = keyword(rest);
            if (keyword != null) {
                index += token(keyword, index);
                atLineStart = keyword.equals("LINE_BREAK");
                continue;
            }
            if (c == '\\') {
                index += escape(index);
                continue;
            }
            push(String.valueOf(c));
            index++;
        }
    }

    private int lineEnd(int from) {
        var end = from;
        while (end < input.length() && input.charAt(end) != '\n' && input.charAt(end) != '\r') {
            end++;
        }
        return end;
    }

    private static String leadingBlock(String rest) {
        if (QUOTE.matcher(rest).find()) {
            return "a quote";
        }
        if (HEADING.matcher(rest).find()) {
            return "a heading";
        }
        if (RULER.matcher(rest).find()) {
            return "a rule";
        }
        if (LEADING_TRIPLE_DASH.matcher(rest).find() || LEADING_DOUBLE_DASH.matcher(rest).find()) {
            return null;
        }
        if (LIST.matcher(rest).find()) {
            return "a list";
        }
        return TABLE.matcher(rest).find() ? "a table" : null;
    }

    private static String leadingDash(String rest) {
        if (LEADING_TRIPLE_DASH.matcher(rest).find()) {
            return "TRIPLE_DASH";
        }
        return LEADING_DOUBLE_DASH.matcher(rest).find() ? "DOUBLE_DASH" : null;
    }

    private static String macroKeyword(String rest) {
        if (!rest.startsWith("{")) {
            return null;
        }
        for (var macro : MACROS) {
            if (rest.regionMatches(macro.getValue(), 1, macro.getKey(), 0, macro.getKey().length())) {
                return macro.getKey();
            }
        }
        return null;
    }

    private static String keyword(String rest) {
        for (var keyword : KEYWORDS) {
            if (rest.startsWith(keyword[0])) {
                return keyword[1];
            }
        }
        var first = rest.charAt(0);
        return first == ':' || first == '(' || first == ';' ? "EMOTICON" : null;
    }

    private void push(String piece) {
        text.append(piece);
        lastPiece = piece;
    }

    private void acted(String what) {
        markup.add(what);
        lastPiece = "";
    }

    /** Reads the token at {@code position}; returns how many characters it took. */
    private int token(String type, int position) {
        var rest = input.substring(position);
        switch (type) {
            case "LINK" -> {
                var link = LINK.matcher(rest);
                if (!link.find()) {
                    push("[");
                    return 1;
                }
                acted("a link or mention: " + link.group());
                text.append(link.group(1));
                return link.end();
            }
            case "ADDRESS" -> {
                return address(rest);
            }
            case "FORCED_LINE_BREAK" -> {
                var afterBackslash = position > 0 && input.charAt(position - 1) == '\\';
                if (afterBackslash || !FORCED_LINE_BREAK.matcher(rest).find()) {
                    push(rest.substring(0, 2));
                } else {
                    acted("a forced line break");
                    text.append('\n');
                }
                return 2;
            }
            case "LINE_BREAK" -> {
                push("\n");
                return rest.startsWith("\r\n") ? 2 : 1;
            }
            case "MULTI_DASH" -> {
                var dashes = MULTI_DASH.matcher(rest);
                var taken = dashes.find() ? dashes.group() : "----";
                push(taken);
                return taken.length();
            }
            case "TRIPLE_DASH", "DOUBLE_DASH" -> {
                var length = type.equals("TRIPLE_DASH") ? 3 : 2;
                var spaceBefore = position == 0 || isSpace(input.charAt(position - 1));
                var spaceAfter = position + length >= input.length()
                        || isSpace(input.charAt(position + length));
                push(spaceBefore && spaceAfter ? (length == 3 ? "—" : "–") : rest.substring(0, length));
                return length;
            }
            case "EMOTICON" -> {
                for (var length = 2; length <= 9 && length <= rest.length(); length++) {
                    var candidate = rest.substring(0, length);
                    var endsThere = rest.length() == length || !isAsciiWord(rest.charAt(length));
                    if (EMOTICONS.contains(candidate) && endsThere) {
                        emoticons.add(candidate);
                        push(candidate);
                        return length;
                    }
                }
                push(rest.substring(0, 1));
                return 1;
            }
            default -> {
                return formatter(type, position);
            }
        }
    }

    private int address(String rest) {
        var address = ADDRESS.matcher(rest);
        if (!address.find()) {
            push(rest.substring(0, 1));
            return 1;
        }
        var taken = BAD_ADDRESS_END.matcher(address.group()).replaceAll("");
        // The converter drops the backslashes before it asks whether this is a URL at all.
        var url = taken.replaceAll("\\\\(.?)", "$1");
        // A mail link is shown without its "mailto:", and the converter makes no link with no text.
        var nothingToShow = address.group(1).equalsIgnoreCase("mailto:")
                && taken.length() == address.group(1).length();
        var linked = nothingToShow ? Linked.NO : linked(url);
        if (linked != Linked.YES) {
            // Read as text, an escape in the address counts. In a link its backslash would be
            // taken in. Where the reader cannot say which it is, neither may go wrong.
            if (linked == Linked.UNDECIDED && taken.indexOf('\\') >= 0) {
                markup.add("an address that takes in a backslash if it is linked: " + taken);
            }
            push(rest.substring(0, 1));
            return 1;
        }
        // A backslash stays in the text of the link and is left out of its target, so the link
        // opens another address than it shows. When it was the backslash of an escape, the
        // character after it is read as markup too.
        if (taken.indexOf('\\') >= 0) {
            markup.add("an address that takes in a backslash: " + taken);
        }
        addresses.add(taken);
        push(taken);
        return taken.length();
    }

    /** Whether the converter makes a link of a bare address: its URL parser has to accept it. */
    private enum Linked { YES, NO, UNDECIDED }

    /**
     * What the WHATWG URL parser accepts. After {@code http}, {@code https} and {@code ftp} the
     * reader does not decode a percent sign or a punycode label in a host, so there it cannot
     * decide; the caller then holds the address to both readings. The rest follows the parser,
     * and so does everything after the other schemes, for which it has few rules.
     */
    private static Linked linked(String url) {
        var lower = url.toLowerCase(Locale.ROOT);
        if (lower.startsWith("mailto:")) {
            // Without two slashes there is no host to refuse: "mailto://a<b" is refused.
            var rest = url.substring("mailto:".length());
            return yes(!rest.startsWith("//") || isPlainAuthority(rest.substring(2)));
        }
        if (lower.startsWith("irc://") || lower.startsWith("ftps://")) {
            return yes(isPlainAuthority(url.substring(url.indexOf("://") + 3)));
        }
        var authority = url.substring(url.indexOf("://") + 3);
        // After a special scheme the parser skips any further slashes and backslashes.
        authority = authority.replaceFirst("^[/\\\\]+", "");
        authority = authority.split("[/?#\\\\]", 2)[0];
        var host = authority.substring(authority.lastIndexOf('@') + 1);
        var colon = host.lastIndexOf(':');
        if (colon >= 0) {
            if (!isPort(host.substring(colon + 1))) {
                return Linked.NO;
            }
            host = host.substring(0, colon);
        }
        var labels = new ArrayList<>(List.of(host.split("\\.", -1)));
        if (host.indexOf('%') >= 0
                || labels.stream().anyMatch(label -> label.regionMatches(true, 0, "xn--", 0, 4))) {
            return Linked.UNDECIDED;
        }
        if (host.isEmpty() || !host.matches("[A-Za-z0-9._~!$&'()*+,;=-]+")) {
            return Linked.NO;
        }
        if (labels.getLast().isEmpty() && labels.size() > 1) {
            labels.removeLast();
        }
        // A host that ends in a number has to be an IPv4 address, in any of the ways to write one.
        var last = labels.getLast();
        return yes(!(last.matches("\\d+") || ipv4Number(last) >= 0) || isIpv4(labels));
    }

    private static Linked yes(boolean accepted) {
        return accepted ? Linked.YES : Linked.NO;
    }

    private static boolean isIpv4(List<String> parts) {
        if (parts.size() > 4) {
            return false;
        }
        for (var i = 0; i < parts.size(); i++) {
            var number = ipv4Number(parts.get(i));
            // The last part fills whatever the parts before it left of the four bytes.
            var limit = i < parts.size() - 1 ? 256 : 1L << (8 * (5 - parts.size()));
            if (number < 0 || number >= limit) {
                return false;
            }
        }
        return true;
    }

    /** One part of an IPv4 address: decimal, octal after a zero or hex after "0x"; -1 if neither. */
    private static long ipv4Number(String part) {
        var hex = part.length() >= 2 && part.regionMatches(true, 0, "0x", 0, 2);
        var octal = !hex && part.length() >= 2 && part.startsWith("0");
        var digits = part.substring(hex ? 2 : octal ? 1 : 0);
        if (digits.isEmpty()) {
            return part.isEmpty() ? -1 : 0;
        }
        if (!digits.matches(hex ? "[0-9A-Fa-f]+" : octal ? "[0-7]+" : "[0-9]+")) {
            return -1;
        }
        var number = new BigInteger(digits, hex ? 16 : octal ? 8 : 10);
        return number.bitLength() > 40 ? Long.MAX_VALUE : number.longValue();
    }

    /**
     * The host and port after a scheme the URL parser has no special rules for ({@code irc},
     * {@code ftps}, {@code mailto}): the host may be empty and may hold anything but the few
     * characters no host can hold, of which an address can carry {@code <}, {@code ^} and the
     * backslash.
     */
    private static boolean isPlainAuthority(String rest) {
        var authority = rest.split("[/?#]", 2)[0];
        var at = authority.lastIndexOf('@');
        var host = authority.substring(at + 1);
        if (at >= 0 && host.isEmpty()) {
            return false;
        }
        var colon = host.indexOf(':');
        if (colon == 0 || (colon > 0 && !isPort(host.substring(colon + 1)))) {
            return false;
        }
        var name = colon > 0 ? host.substring(0, colon) : host;
        return name.chars().noneMatch(c -> c == '<' || c == '^' || c == '\\');
    }

    private static boolean isPort(String port) {
        if (!port.matches("\\d*")) {
            return false;
        }
        var digits = port.replaceFirst("^0+", "");
        return digits.length() <= 5 && (digits.isEmpty() || Integer.parseInt(digits) <= 65_535);
    }

    private int escape(int position) {
        var next = position + 1 < input.length() ? input.charAt(position + 1) : NONE;
        var afterBackslash = position > 0 && input.charAt(position - 1) == '\\';
        if (next == NONE || ESCAPABLE.indexOf(next) < 0 || afterBackslash) {
            push("\\");
        }
        if (next != NONE) {
            push(String.valueOf(next));
        }
        return 2;
    }

    /** A macro tag at {@code position}; returns how many characters it took. */
    private int macro(String name, int position) {
        var rest = input.substring(position);
        var span = macroSpan(name, rest);
        if (span == null) {
            push("{");
            return 1;
        }
        if (name.equals("noformat") || name.equals("code")) {
            if (!span.closed()) {
                acted("a {" + name + "} that is never closed");
            } else {
                lastPiece = "";
            }
            codeBlocks.add(span.content().strip());
        } else {
            acted("a macro: " + rest.substring(0, span.openingLength()));
        }
        return span.length();
    }

    private record MacroSpan(int openingLength, String content, int length, boolean closed) {
    }

    private static MacroSpan macroSpan(String name, String rest) {
        var opening = Pattern.compile("^\\{(" + name + ")(?::([^{\\n}]*))?}",
                Pattern.CASE_INSENSITIVE).matcher(rest);
        if (!opening.find()) {
            return null;
        }
        var openingLength = opening.end();
        if (UNPAIRED_MACROS.contains(name)) {
            return new MacroSpan(openingLength, "", openingLength, true);
        }
        var closing = "{" + opening.group(1) + "}";
        var closingAt = rest.indexOf(closing, openingLength);
        if (closingAt < 0) {
            return new MacroSpan(openingLength, "", openingLength, false);
        }
        return new MacroSpan(openingLength, rest.substring(openingLength, closingAt),
                closingAt + closing.length(), true);
    }

    /**
     * Text between two markers: {@code *bold*}, {@code -struck-}, {@code !image!} and the rest.
     * Returns how many characters were taken; when the markers do not format, only the opening.
     */
    private int formatter(String marker, int position) {
        var rest = input.substring(position);
        var wrapped = "{" + marker + "}";
        var opening = rest.startsWith(wrapped) ? wrapped : marker;
        var closing = marker.equals("{{") ? "}}" : marker;
        if (!marker.equals("!")) {
            var closingAt = rest.indexOf(closing, opening.length());
            var inBraces = closingAt > 0 && rest.charAt(closingAt - 1) == '{'
                    && closingAt + closing.length() < rest.length()
                    && rest.charAt(closingAt + closing.length()) == '}';
            if (inBraces) {
                closing = "{" + closing + "}";
            }
        }
        var openingWrapped = opening.startsWith("{") && opening.endsWith("}");
        var closingWrapped = closing.startsWith("{") && closing.endsWith("}");
        if (position > 0 && !openingWrapped && isWordOrNonAscii(input.charAt(position - 1))) {
            return notAFormatter(position, opening);
        }
        var index = position + opening.length();
        if (!rest.startsWith(opening) || (index < input.length() && input.charAt(index) == ' ')) {
            return notAFormatter(position, opening);
        }
        var content = new StringBuilder();
        while (index < input.length()) {
            var c = input.charAt(index);
            if (c == '\n' || c == '\r') {
                return notAFormatter(position, opening);
            }
            if (input.startsWith(closing, index)) {
                var end = index + closing.length();
                if (content.isEmpty()) {
                    return notAFormatter(position, opening);
                }
                if (end < input.length() && !closingWrapped && isWordOrNonAscii(input.charAt(end))) {
                    content.append(closing);
                    index = end;
                    continue;
                }
                if (content.charAt(content.length() - 1) == ' ') {
                    return notAFormatter(position, opening);
                }
                acted("formatting: " + input.substring(position, end));
                text.append(content);
                return end - position;
            }
            if (input.startsWith("{{", index)) {
                content.append("{{");
                index += 2;
            } else if (c == '{') {
                var name = macroKeyword(input.substring(index));
                var span = name == null ? null : macroSpan(name, input.substring(index));
                if (span != null && !name.equals("color") && !name.equals("anchor")) {
                    return notAFormatter(position, opening);
                }
                var length = span == null ? 1 : span.length();
                if (span == null || name.equals("color")) {
                    content.append(input, index, index + length);
                }
                index += length;
            } else if (c == '[') {
                var link = LINK.matcher(input.substring(index));
                var length = link.find() ? link.end() : 1;
                content.append(input, index, index + length);
                index += length;
            } else if (c == '\\') {
                var next = index + 1 < input.length() ? input.charAt(index + 1) : NONE;
                if (next == NONE || ESCAPABLE.indexOf(next) < 0 || input.charAt(index - 1) == '\\') {
                    content.append('\\');
                }
                if (next != NONE) {
                    content.append(next);
                }
                index += 2;
            } else {
                content.append(c);
                index++;
            }
        }
        return notAFormatter(position, opening);
    }

    private int notAFormatter(int position, String opening) {
        push(input.substring(position, position + opening.length()));
        return opening.length();
    }

    private static boolean isWordOrNonAscii(char c) {
        return c != 0xA0 && (isAsciiWord(c) || c > 0x7F);
    }

    private static boolean isAsciiWord(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }

    /** White space as JavaScript's {@code \s} has it. */
    private static boolean isSpace(char c) {
        return ONE_SPACE.matcher(String.valueOf(c)).matches();
    }
}
