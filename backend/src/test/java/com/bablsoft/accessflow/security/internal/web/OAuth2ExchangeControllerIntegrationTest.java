package com.bablsoft.accessflow.security.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.PrincipalType;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.security.internal.oauth2.OAuth2ExchangeCodeStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.web.context.WebApplicationContext;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class OAuth2ExchangeControllerIntegrationTest {

    @Autowired WebApplicationContext context;
    @Autowired UserRepository userRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired OAuth2ExchangeCodeStore codeStore;

    private MockMvcTester mvc;
    private OrganizationEntity org;
    private UserEntity user;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        userRepository.deleteAll();
        organizationRepository.deleteAll();

        org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Primary");
        org.setSlug("primary-" + UUID.randomUUID());
        org.setOffersErasureRequests(false);
        organizationRepository.save(org);

        user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail("u@example.com");
        user.setDisplayName("U");
        user.setRole(UserRoleType.ANALYST);
        user.setAuthProvider(AuthProviderType.OAUTH2);
        user.setActive(true);
        user.setOrganization(org);
        userRepository.save(user);
    }

    @AfterEach
    void cleanup() {
        userRepository.deleteAll();
    }

    @Test
    void exchangeReturnsLoginPayloadAndSetsRefreshCookie() {
        var code = codeStore.issue(user.getId());

        var result = mvc.post().uri("/api/v1/auth/oauth2/exchange")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + code + "\"}")
                .exchange();

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.access_token").asString().isNotBlank();
        assertThat(result).bodyJson().extractingPath("$.user.email").asString().isEqualTo("u@example.com");
        // Self-service surfaces ride on the session payload: one left at its default, one switched off.
        assertThat(result).bodyJson().extractingPath("$.user.offers_access_requests").asBoolean().isTrue();
        assertThat(result).bodyJson().extractingPath("$.user.offers_erasure_requests").asBoolean()
                .isFalse();
        assertThat(result.getResponse().getHeader("Set-Cookie")).startsWith("refresh_token=");
    }

    // #869: even a code minted for a service account never becomes a session.
    @Test
    void exchangeForServiceAccountReturns401WithDistinctCodeAndNoCookie() {
        var bot = new UserEntity();
        bot.setId(UUID.randomUUID());
        bot.setEmail("ci-bot@example.com");
        bot.setDisplayName("CI bot");
        bot.setRole(UserRoleType.ADMIN);
        bot.setAuthProvider(AuthProviderType.OAUTH2);
        bot.setActive(true);
        bot.setOrganization(org);
        bot.setPrincipalType(PrincipalType.SERVICE_ACCOUNT);
        userRepository.save(bot);
        var code = codeStore.issue(bot.getId());

        var result = mvc.post().uri("/api/v1/auth/oauth2/exchange")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + code + "\"}")
                .exchange();

        assertThat(result).hasStatus(401);
        assertThat(result).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("SERVICE_ACCOUNT_SIGN_IN_BLOCKED");
        assertThat(result.getResponse().getHeader("Set-Cookie")).isNull();
    }

    @Test
    void exchangeReturns401ForUnknownCode() {
        var result = mvc.post().uri("/api/v1/auth/oauth2/exchange")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"never-issued\"}")
                .exchange();

        assertThat(result).hasStatus(401);
    }

    @Test
    void exchangeReturns400ForBlankCode() {
        var result = mvc.post().uri("/api/v1/auth/oauth2/exchange")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"\"}")
                .exchange();

        assertThat(result).hasStatus(400);
    }

    @Test
    void exchangeReturns401WhenCodeAlreadyConsumed() {
        var code = codeStore.issue(user.getId());
        mvc.post().uri("/api/v1/auth/oauth2/exchange")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + code + "\"}")
                .exchange();

        var second = mvc.post().uri("/api/v1/auth/oauth2/exchange")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + code + "\"}")
                .exchange();
        assertThat(second).hasStatus(401);
    }
}
