package com.commerce.catalog.catalogsecurity.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.oauth2.jwt.Jwt;

class LocalMaintainerSessionTest {
    private final CatalogSecurityProperties properties = mock(CatalogSecurityProperties.class);

    @Test
    void defaultConfigurationDoesNotAcceptTheLocalClient() {
        var session = new LocalMaintainerSession(
                properties, Clock.systemUTC(), new MockEnvironment(), new LocalBearerProperties(false, ""));
        Jwt token = Jwt.withTokenValue("fixture")
                .header("alg", "RS256")
                .claim("azp", LocalMaintainerSession.CLIENT_ID)
                .build();

        assertThat(session.isActive(token)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"stg", "prd"})
    void deploymentProfileRejectsEnablementEvenWhenDevIsAlsoActive(String profile) {
        new ApplicationContextRunner()
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("dev", profile))
                .withBean(CatalogSecurityProperties.class, () -> properties)
                .withBean(Clock.class, Clock::systemUTC)
                .withBean(LocalBearerProperties.class, () -> new LocalBearerProperties(true, "test-fixture"))
                .withBean(LocalMaintainerSession.class)
                .run(context -> assertThat(context.getStartupFailure())
                        .hasRootCauseMessage("Local bearer access requires development profiles"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("introspectionResponses")
    void onlyAnActiveBooleanFromASuccessfulAuthorityResponsePermitsTheToken(
            String scenario, int status, String body, boolean allowed) throws IOException {
        HttpServer provider = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        provider.createContext("/token/introspect", exchange -> {
            try (exchange) {
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        provider.start();
        try {
            when(properties.jwkSetUri())
                    .thenReturn("http://127.0.0.1:" + provider.getAddress().getPort() + "/certs");
            when(properties.fixtureSubject()).thenReturn("fixture-subject");
            MockEnvironment environment = new MockEnvironment();
            environment.setActiveProfiles("dev");
            var session = new LocalMaintainerSession(
                    properties, Clock.systemUTC(), environment, new LocalBearerProperties(true, "test-fixture"));
            Jwt token = Jwt.withTokenValue("fixture")
                    .header("alg", "RS256")
                    .subject("fixture-subject")
                    .expiresAt(Instant.now().plusSeconds(60))
                    .claim("azp", LocalMaintainerSession.CLIENT_ID)
                    .claim("sid", "fixture-session")
                    .claim("typ", "Bearer")
                    .claim("realm_access", Map.of("roles", List.of("CATALOG_MAINTAINER")))
                    .build();

            assertThat(session.isActive(token)).isEqualTo(allowed);
        } finally {
            provider.stop(0);
        }
    }

    static Stream<Arguments> introspectionResponses() {
        return Stream.of(
                Arguments.of("active", 200, "{\"active\":true}", true),
                Arguments.of("inactive", 200, "{\"active\":false}", false),
                Arguments.of("redirect", 302, "{\"active\":true}", false),
                Arguments.of("mistyped active", 200, "{\"active\":\"true\"}", false),
                Arguments.of("dependency unavailable", 503, "{}", false));
    }
}
