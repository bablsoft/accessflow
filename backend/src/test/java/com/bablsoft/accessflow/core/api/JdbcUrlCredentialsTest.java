package com.bablsoft.accessflow.core.api;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class JdbcUrlCredentialsTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "jdbc:vendor://user:s3cret@host/db|jdbc:vendor://user:<redacted>@host/db",
        "neo4j+s://neo4j:s3cret@x.databases.neo4j.io|neo4j+s://neo4j:<redacted>@x.databases.neo4j.io",
        "jdbc:mysql://u:p@h1,h2/db|jdbc:mysql://u:<redacted>@h1,h2/db",
        "jdbc:oracle:thin:scott/tiger@//db:1521/svc|jdbc:oracle:thin:scott/<redacted>@//db:1521/svc",
        "jdbc:postgresql://h/db?user=u&password=s3cret&ssl=true|jdbc:postgresql://h/db?user=u&password=<redacted>&ssl=true",
        "jdbc:sqlserver://h:1433;user=u;Password=s3cret;encrypt=true|jdbc:sqlserver://h:1433;user=u;Password=<redacted>;encrypt=true",
        "jdbc:sqlserver://h;password={a;b}|jdbc:sqlserver://h;password=<redacted>",
        "jdbc:vendor://h/db?PWD=x|jdbc:vendor://h/db?PWD=<redacted>",
        "jdbc:snowflake://a.snowflakecomputing.com/?authenticator=oauth&token=abc|jdbc:snowflake://a.snowflakecomputing.com/?authenticator=oauth&token=<redacted>",
        "jdbc:snowflake://a/?private_key_file_pwd=x|jdbc:snowflake://a/?private_key_file_pwd=<redacted>",
        "jdbc:vendor://h/db?client_secret=x&api-key=y|jdbc:vendor://h/db?client_secret=<redacted>&api-key=<redacted>",
        "jdbc:oracle:thin:@(DESCRIPTION=(PASSWORD=x)(HOST=h))|jdbc:oracle:thin:@(DESCRIPTION=(PASSWORD=<redacted>)(HOST=h))",
        "https://h/sql?access_token=x|https://h/sql?access_token=<redacted>",
        "jdbc:mysql://u:p@ss@h1,h2/db|jdbc:mysql://u:<redacted>@h1,h2/db",
        "jdbc:oracle:thin:scott/ti@ger@db:1521:ORCL|jdbc:oracle:thin:scott/<redacted>@db:1521:ORCL",
        "jdbc:vendor://h/db?pass_word=x&x-api-key=y|jdbc:vendor://h/db?pass_word=<redacted>&x-api-key=<redacted>",
    })
    void masksEveryEmbeddedCredential(String url, String expected) {
        assertThat(JdbcUrlCredentials.containsCredentials(url)).isTrue();
        assertThat(JdbcUrlCredentials.redact(url)).isEqualTo(expected);
        assertThat(JdbcUrlCredentials.redact(expected)).isEqualTo(expected);
        assertThat(JdbcUrlCredentials.containsCredentials(expected)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "jdbc:postgresql://db.example.com:5432/app?sslmode=require",
        "jdbc:vendor://user@host/db",
        "jdbc:sqlserver://h:1433;databaseName=d;user=a@example.com",
        "jdbc:postgresql://[::1]:5432/app",
        "/sql/1.0/warehouses/abc123",
        "http://localhost:8000",
        "jdbc:snowflake://a/?private_key_file=/keys/k.p8&token_type=x",
        "jdbc:postgresql://h/db?password=",
        "jdbc:oracle:thin:@//db:1521/svc",
        "jdbc:mysql://h/db?passwordCharacterEncoding=UTF-8",
        "jdbc:postgresql://h/db?sslpasswordcallback=com.acme.Cb",
        "jdbc:sqlserver://h;useDefaultGSSCredential=true;accessTokenCallbackClass=com.acme.T",
        "jdbc:mysql://h/db?allowPublicKeyRetrieval=true&defaultAuthenticationPlugin=x",
    })
    void leavesCredentialFreeUrlsUntouched(String url) {
        assertThat(JdbcUrlCredentials.containsCredentials(url)).isFalse();
        assertThat(JdbcUrlCredentials.redact(url)).isEqualTo(url);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "  ")
    void nullAndBlankAreNotCredentials(String url) {
        assertThat(JdbcUrlCredentials.containsCredentials(url)).isFalse();
        assertThat(JdbcUrlCredentials.redact(url)).isEqualTo(url);
    }
}
