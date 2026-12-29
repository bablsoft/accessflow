package com.bablsoft.accessflow.security.internal.config;

import com.bablsoft.accessflow.security.internal.filter.ApiKeyAuthenticationFilter;
import com.bablsoft.accessflow.security.internal.filter.JwtAuthenticationFilter;
import com.bablsoft.accessflow.security.internal.oauth2.DynamicClientRegistrationRepository;
import com.bablsoft.accessflow.security.internal.oauth2.OAuth2LoginFailureHandler;
import com.bablsoft.accessflow.security.internal.oauth2.OAuth2LoginSuccessHandler;
import com.bablsoft.accessflow.security.internal.saml.DynamicRelyingPartyRegistrationRepository;
import com.bablsoft.accessflow.security.internal.saml.SamlLoginFailureHandler;
import com.bablsoft.accessflow.security.internal.saml.SamlLoginSuccessHandler;
import com.bablsoft.accessflow.security.internal.web.SecurityExceptionHandler;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.annotation.web.configurers.HeadersConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.firewall.HttpFirewall;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@RequiredArgsConstructor
class SecurityConfiguration {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final ApiKeyAuthenticationFilter apiKeyAuthenticationFilter;
    private final SecurityExceptionHandler securityExceptionHandler;
    private final CorsProperties corsProperties;

    /**
     * Dedicated chain for the SAML redirect dance. {@code /init/{registrationId}} builds an
     * AuthnRequest and 302s to the IdP; the IdP POSTs the signed SAMLResponse back to
     * {@code /acs}; Spring's filters validate the assertion and pass the {@code Saml2Authentication}
     * to {@link SamlLoginSuccessHandler}, which mints a one-time exchange code and redirects to
     * the frontend. {@code /metadata/{registrationId}} returns the SP descriptor XML.
     *
     * <p>CORS is intentionally NOT applied here. SAML endpoints are reached via top-level
     * browser navigations (init / metadata) and via a browser-issued cross-origin form POST
     * from the IdP (ACS) — both of which always carry an {@code Origin} header set to the
     * IdP's domain (which AccessFlow does not know in advance). Wiring the regular
     * {@code corsConfigurationSource()} (which only allows the configured frontend origin)
     * onto this chain causes Spring's {@code DefaultCorsProcessor} to return
     * {@code 403 "Invalid CORS request"} on the SAML POST and break the flow.
     */
    @Bean
    @Order(1)
    SecurityFilterChain samlFilterChain(HttpSecurity http,
                                        DynamicRelyingPartyRegistrationRepository relyingPartyRegistrations,
                                        SamlLoginSuccessHandler successHandler,
                                        SamlLoginFailureHandler failureHandler) throws Exception {
        http
                .securityMatcher("/api/v1/auth/saml/init/**",
                        "/api/v1/auth/saml/acs",
                        "/api/v1/auth/saml/acs/**",
                        "/api/v1/auth/saml/metadata/**")
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                .csrf(AbstractHttpConfigurer::disable)
                .cors(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .saml2Login(s -> s
                        .relyingPartyRegistrationRepository(relyingPartyRegistrations)
                        .authenticationRequestUriQuery("/api/v1/auth/saml/init/{registrationId}")
                        .loginProcessingUrl("/api/v1/auth/saml/acs/{registrationId}")
                        .successHandler(successHandler)
                        .failureHandler(failureHandler))
                .saml2Metadata(m -> m
                        .metadataUrl("/api/v1/auth/saml/metadata/{registrationId}"));
        return http.build();
    }

    /**
     * Dedicated chain for the OAuth2 redirect dance. The provider returns to {@code /callback/*}
     * with a code; Spring's OAuth2LoginAuthenticationFilter exchanges it, populates the
     * authentication, then our success handler issues a one-time exchange code and redirects to
     * the frontend. Sessions are needed transiently for the auth-request state — they're not
     * relied on for anything else.
     */
    @Bean
    @Order(2)
    SecurityFilterChain oauth2FilterChain(HttpSecurity http,
                                          DynamicClientRegistrationRepository clientRegistrationRepository,
                                          OAuth2LoginSuccessHandler successHandler,
                                          OAuth2LoginFailureHandler failureHandler) throws Exception {
        http
                .securityMatcher("/api/v1/auth/oauth2/authorize/**",
                        "/api/v1/auth/oauth2/callback/**")
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                .csrf(AbstractHttpConfigurer::disable)
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .oauth2Login(o -> o
                        .clientRegistrationRepository(clientRegistrationRepository)
                        .authorizationEndpoint(a -> a.baseUri("/api/v1/auth/oauth2/authorize"))
                        .redirectionEndpoint(r -> r.baseUri("/api/v1/auth/oauth2/callback/*"))
                        .successHandler(successHandler)
                        .failureHandler(failureHandler));
        return http.build();
    }

    @Bean
    @Order(3)
    SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable)
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .headers(headers -> headers
                        .contentTypeOptions(c -> {})
                        .frameOptions(HeadersConfigurer.FrameOptionsConfig::deny)
                        .httpStrictTransportSecurity(hsts -> hsts
                                .maxAgeInSeconds(31536000)
                                .includeSubDomains(true))
                        .contentSecurityPolicy(csp -> csp.policyDirectives("default-src 'self'"))
                )
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(securityExceptionHandler)
                        .accessDeniedHandler(securityExceptionHandler)
                )
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/api/v1/auth/login", "/api/v1/auth/refresh", "/api/v1/auth/logout",
                                "/api/v1/auth/setup", "/api/v1/auth/setup-status",
                                "/api/v1/auth/localization-config",
                                "/api/v1/auth/oauth2/providers", "/api/v1/auth/oauth2/exchange",
                                "/api/v1/auth/saml/enabled", "/api/v1/auth/saml/exchange",
                                "/api/v1/auth/invitations/*", "/api/v1/auth/invitations/*/accept",
                                "/api/v1/auth/password/forgot", "/api/v1/auth/password/reset/*").permitAll()
                        // Inbound Slack callbacks are authenticated by the X-Slack-Signature HMAC
                        // inside the controller (see docs/07-security.md), not by JWT — Slack
                        // cannot send an Authorization header on these server-to-server posts.
                        .requestMatchers("/api/v1/integrations/slack/actions",
                                "/api/v1/integrations/slack/commands").permitAll()
                        // Ticketing status callbacks (AF-453) authenticate via the
                        // X-AccessFlow-Signature HMAC keyed by the channel's webhook_secret.
                        .requestMatchers("/api/v1/integrations/servicenow/webhook/**",
                                "/api/v1/integrations/jira/webhook/**").permitAll()
                        .requestMatchers("/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        // Actuator health + info are consumed unauthenticated by k8s probes and
                        // by the frontend version footer (see docs/09-deployment.md). The exposure
                        // list in application.yml already limits what is reachable here.
                        // /actuator/prometheus is scraped in-cluster by Prometheus to back the
                        // Grafana dashboards (AF-454) — it carries no secrets; restrict it with a
                        // NetworkPolicy and do not route /actuator through the public ingress.
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info",
                                "/actuator/prometheus").permitAll()
                        // WebSocket handshake is authenticated by JwtHandshakeInterceptor via
                        // ?token= (browsers cannot set Authorization on the WS upgrade).
                        .requestMatchers("/ws").permitAll()
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .anyRequest().authenticated()
                )
                .addFilterBefore(apiKeyAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    @Bean
    HttpFirewall httpFirewall() {
        return new ApplicationFirewall();
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource() {
        var config = new CorsConfiguration();
        config.setAllowedOrigins(List.of(corsProperties.allowedOrigin()));
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("Authorization", "Content-Type", "X-Requested-With", "X-API-Key"));
        config.setAllowCredentials(true);
        config.setMaxAge(3600L);
        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }

}
