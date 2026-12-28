package com.bablsoft.accessflow.scim.internal.protocol;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ScimPatchPathTest {

    private static ScimPatchPath user(String path) {
        return ScimPatchPath.parse(path, ScimSchemas.USER);
    }

    @Test
    void readsAPlainAttribute() {
        var path = user(" Active ");

        assertThat(path).isEqualTo(new ScimPatchPath("active", null, null, null));
        assertThat(path.isPlain()).isTrue();
    }

    @Test
    void readsASubAttribute() {
        var path = user("name.Formatted");

        assertThat(path).isEqualTo(new ScimPatchPath("name", null, null, "formatted"));
        assertThat(path.isPlain()).isFalse();
        assertThat(path.is("name", "formatted")).isTrue();
        assertThat(path.is("name", "givenname")).isFalse();
        assertThat(path.is("emails", "formatted")).isFalse();
        assertThat(user("name").is("name", "formatted")).isFalse();
    }

    @Test
    void readsAValueFilterAndKeepsTheCaseOfItsValue() {
        assertThat(user("emails[type eq \"Work\"].value"))
                .isEqualTo(new ScimPatchPath("emails", "type", "Work", "value"));
        assertThat(user("Emails[ Type  EQ \"work\" ]"))
                .isEqualTo(new ScimPatchPath("emails", "type", "work", null));
        assertThat(user("emails[primary eq TRUE].value"))
                .isEqualTo(new ScimPatchPath("emails", "primary", "true", "value"));
        assertThat(user("emails[type eq \"work\"].value").is("emails", "value")).isFalse();
    }

    @Test
    void unescapesAQuotedFilterValue() {
        assertThat(user("emails[value eq \"a\\\"b\\\\c:d@example.com\"].value").filterValue())
                .isEqualTo("a\"b\\c:d@example.com");
    }

    @Test
    void stripsOnlyTheResourcesOwnSchemaUrn() {
        assertThat(user("urn:ietf:params:scim:schemas:core:2.0:User:active").attribute()).isEqualTo("active");
        assertThat(user("URN:IETF:PARAMS:SCIM:SCHEMAS:CORE:2.0:USER:emails[type eq \"work\"].value"))
                .isEqualTo(new ScimPatchPath("emails", "type", "work", "value"));
        assertThat(user("urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:manager")).isNull();
        assertThat(user("urn:ietf:params:scim:schemas:core:2.0:Group:members")).isNull();
        assertThat(ScimPatchPath.parse("urn:ietf:params:scim:schemas:core:2.0:Group:members", ScimSchemas.GROUP))
                .isEqualTo(new ScimPatchPath("members", null, null, null));
    }

    @Test
    void refusesFormsOutsideTheGrammar() {
        assertThat(user(null)).isNull();
        assertThat(user("  ")).isNull();
        assertThat(user("urn:ietf:params:scim:schemas:core:2.0:User:")).isNull();
        assertThat(user("emails[type eq \"work\" and primary eq true].value")).isNull();
        assertThat(user("emails[type ne \"work\"].value")).isNull();
        assertThat(user("emails[type eq work].value")).isNull();
        assertThat(user("emails[type eq \"work\"].value.extra")).isNull();
        assertThat(user("name..formatted")).isNull();
        assertThat(user("1name")).isNull();
    }

    @Test
    void localNameKeepsTheNameAsWritten() {
        assertThat(ScimPatchPath.localName("urn:ietf:params:scim:schemas:core:2.0:User:displayName",
                ScimSchemas.USER)).isEqualTo("displayName");
        assertThat(ScimPatchPath.localName(" Members ", ScimSchemas.GROUP)).isEqualTo("Members");
        assertThat(ScimPatchPath.localName("urn:x:y:active", ScimSchemas.USER)).isNull();
        assertThat(ScimPatchPath.localName("", ScimSchemas.USER)).isNull();
        assertThat(ScimPatchPath.localName(null, ScimSchemas.USER)).isNull();
    }
}
