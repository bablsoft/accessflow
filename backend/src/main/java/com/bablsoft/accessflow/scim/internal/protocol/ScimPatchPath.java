package com.bablsoft.accessflow.scim.internal.protocol;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * One PatchOp {@code path}, read the way RFC 7644 §3.5.2 writes it:
 * {@code attribute}, {@code attribute.sub}, {@code attribute[filterAttr eq value]} or
 * {@code attribute[filterAttr eq value].sub}, optionally behind the resource's core schema URN.
 * Names are lower-cased; the filter value keeps its case.
 *
 * <p>The parts are kept apart on purpose. A caller that reads only the attribute would treat
 * {@code emails[type eq "home"].value} and {@code emails[type eq "work"].primary} as "the email",
 * and write a second address or the text {@code true} over the one the user signs in with.
 *
 * @param attribute    the attribute name
 * @param filterAttribute the sub-attribute a value filter compares, or {@code null}
 * @param filterValue  the value it is compared with, or {@code null}
 * @param subAttribute the sub-attribute after the dot, or {@code null}
 */
public record ScimPatchPath(String attribute, String filterAttribute, String filterValue,
                            String subAttribute) {

    private static final String NAME = "[A-Za-z][A-Za-z0-9_$-]*";
    private static final Pattern PATH = Pattern.compile(
            "^(" + NAME + ")"
                    + "(?:\\[\\s*(" + NAME + ")\\s+eq\\s+(?:\"((?:[^\"\\\\]|\\\\.)*)\"|(true|false))\\s*\\])?"
                    + "(?:\\.(" + NAME + "))?$",
            Pattern.CASE_INSENSITIVE);

    /**
     * @param path        the operation's path
     * @param resourceUrn the core schema of the resource being patched ({@link ScimSchemas#USER}
     *                    or {@link ScimSchemas#GROUP})
     * @return the parsed path, or {@code null} when it is not one this server reads — another
     *         schema's attribute (an extension URN) or a form outside the grammar above
     */
    public static ScimPatchPath parse(String path, String resourceUrn) {
        var local = localName(path, resourceUrn);
        if (local == null) {
            return null;
        }
        var matcher = PATH.matcher(local);
        if (!matcher.matches()) {
            return null;
        }
        var quoted = matcher.group(3);
        var filterValue = quoted != null
                ? quoted.replace("\\\"", "\"").replace("\\\\", "\\")
                : lower(matcher.group(4));
        return new ScimPatchPath(lower(matcher.group(1)), lower(matcher.group(2)), filterValue,
                lower(matcher.group(5)));
    }

    /**
     * An attribute name without the resource's own schema URN, as written otherwise. {@code null}
     * for a blank name and for a name that belongs to another schema: an extension attribute
     * called {@code active} is not the user's {@code active}.
     */
    public static String localName(String name, String resourceUrn) {
        if (name == null || name.isBlank()) {
            return null;
        }
        var trimmed = name.trim();
        var prefix = resourceUrn + ":";
        if (trimmed.regionMatches(true, 0, prefix, 0, prefix.length())) {
            trimmed = trimmed.substring(prefix.length());
        }
        if (trimmed.isEmpty() || trimmed.regionMatches(true, 0, "urn:", 0, 4)) {
            return null;
        }
        return trimmed;
    }

    /** True for a path that names the attribute alone: no filter and no sub-attribute. */
    public boolean isPlain() {
        return filterAttribute == null && subAttribute == null;
    }

    /** True when the path is exactly {@code attribute.sub}, with no filter. */
    public boolean is(String attributeName, String subAttributeName) {
        return attribute.equals(attributeName) && filterAttribute == null
                && subAttributeName.equals(subAttribute);
    }

    private static String lower(String value) {
        return value == null ? null : value.toLowerCase(Locale.ROOT);
    }
}
