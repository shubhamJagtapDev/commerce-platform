package com.commerce.identityaccess.edgegateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.commerce.identityaccess.auth.configs.AuthProperties;
import com.commerce.identityaccess.edgegateway.config.LocalBearerProperties;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;

class LocalMaintainerBearerTest {
    private static final Instant NOW = Instant.parse("2026-08-23T10:15:30Z");
    private static final String ISSUER = "http://issuer.example/realms/commerce";
    private static final String SUBJECT = "fixture-subject";
    private static final String CLIENT = "identity-access-local-maintainer";
    private static final String COOKIE = "commerce-session";

    private final AuthProperties auth = mock(AuthProperties.class);
    private final AtomicInteger introspections = new AtomicInteger();
    private final AtomicReference<ProviderResponse> introspectionOverride = new AtomicReference<>();
    private HttpServer provider;
    private RSAKey key;
    private LocalMaintainerBearer bearer;

    @BeforeEach
    void startProvider() throws IOException, JOSEException {
        key = new RSAKeyGenerator(2048).keyID("test-key").generate();
        provider = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        provider.createContext(
                "/certs",
                exchange -> respond(exchange, new ProviderResponse(200, new JWKSet(key.toPublicJWK()).toString())));
        provider.createContext("/token/introspect", exchange -> {
            int calls = introspections.incrementAndGet();
            ProviderResponse override = introspectionOverride.get();
            respond(
                    exchange,
                    override == null ? new ProviderResponse(200, "{\"active\":" + (calls == 1) + "}") : override);
        });
        provider.start();
        when(auth.sessionCookieName()).thenReturn(COOKIE);
        when(auth.publicIssuer()).thenReturn(ISSUER);
        when(auth.privateJwksUri())
                .thenReturn("http://127.0.0.1:" + provider.getAddress().getPort() + "/certs");
        bearer = configure(true, "dev");
    }

    @AfterEach
    void stopProvider() {
        provider.stop(0);
    }

    @Test
    void validTokenIsAdmittedOnlyWhileItsSessionIsActive() throws JOSEException {
        String token = sign(validClaims(), JWSAlgorithm.RS256, key);
        MockHttpServletRequest request = request(token);

        assertThat(bearer.validatedToken(request).equals(token)).isTrue();
        assertDenied(request, HttpStatus.UNAUTHORIZED);
        assertThat(introspections.get()).isEqualTo(2);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidClaims")
    void incorrectlyScopedOrExpiredTokenIsRejectedBeforeIntrospection(
            String scenario, JWTClaimsSet claims, HttpStatus status) throws JOSEException {
        assertDenied(request(sign(claims, JWSAlgorithm.RS256, key)), status);
        assertThat(introspections.get()).isZero();
    }

    static Stream<Arguments> invalidClaims() {
        return Stream.of(
                Arguments.of(
                        "issuer", validClaims().issuer("http://other.example").build(), HttpStatus.UNAUTHORIZED),
                Arguments.of("audience", validClaims().audience("orders-api").build(), HttpStatus.UNAUTHORIZED),
                Arguments.of(
                        "authorized party",
                        validClaims().claim("azp", "identity-access-bff").build(),
                        HttpStatus.UNAUTHORIZED),
                Arguments.of(
                        "expiry", validClaims().expirationTime(Date.from(NOW)).build(), HttpStatus.UNAUTHORIZED),
                Arguments.of(
                        "not before",
                        validClaims()
                                .notBeforeTime(Date.from(NOW.plusSeconds(1)))
                                .build(),
                        HttpStatus.UNAUTHORIZED),
                Arguments.of(
                        "fixture subject",
                        validClaims().subject("other-subject").build(),
                        HttpStatus.UNAUTHORIZED),
                Arguments.of(
                        "unsupported actor",
                        validClaims()
                                .claim("realm_access", Map.of("roles", List.of("CUSTOMER")))
                                .build(),
                        HttpStatus.FORBIDDEN),
                Arguments.of(
                        "mixed actor",
                        validClaims()
                                .claim("realm_access", Map.of("roles", List.of("CATALOG_MAINTAINER", "CUSTOMER")))
                                .build(),
                        HttpStatus.FORBIDDEN));
    }

    @Test
    void wrongAlgorithmAndSignatureAreRejectedBeforeIntrospection() throws JOSEException {
        RSAKey otherKey = new RSAKeyGenerator(2048).keyID(key.getKeyID()).generate();

        assertDenied(request(sign(validClaims(), JWSAlgorithm.RS512, key)), HttpStatus.UNAUTHORIZED);
        assertDenied(request(sign(validClaims(), JWSAlgorithm.RS256, otherKey)), HttpStatus.UNAUTHORIZED);
        assertThat(introspections.get()).isZero();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unusableIntrospectionResponses")
    void unusableIntrospectionResponsePreventsAdmission(String scenario, int status, String body) throws JOSEException {
        introspectionOverride.set(new ProviderResponse(status, body));
        assertDenied(request(sign(validClaims(), JWSAlgorithm.RS256, key)), HttpStatus.SERVICE_UNAVAILABLE);
    }

    static Stream<Arguments> unusableIntrospectionResponses() {
        return Stream.of(
                Arguments.of("redirect", 302, "{\"active\":true}"),
                Arguments.of("mistyped active", 200, "{\"active\":\"true\"}"),
                Arguments.of("dependency unavailable", 503, "{}"));
    }

    @Test
    void bearerCredentialsCannotOverrideACookieOrEnableTheDefaultPath() {
        MockHttpServletRequest request = request("unused");
        assertThat(configure(false, "dev").selects(request)).isFalse();

        request.setCookies(new Cookie(COOKIE, "opaque"));
        assertThat(bearer.selects(request)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"stg", "prd"})
    void deploymentProfileRejectsEnablementEvenWhenDevIsAlsoActive(String profile) {
        new ApplicationContextRunner()
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("dev", profile))
                .withBean(AuthProperties.class, () -> auth)
                .withBean(Clock.class, Clock::systemUTC)
                .withBean(LocalBearerProperties.class, () -> new LocalBearerProperties(true, "test-fixture", SUBJECT))
                .withBean(LocalMaintainerBearer.class)
                .run(context -> assertThat(context.getStartupFailure())
                        .hasRootCauseMessage("Local bearer access requires development profiles"));
    }

    private void assertDenied(MockHttpServletRequest request, HttpStatus status) {
        assertThatExceptionOfType(GatewayRequestRejectedException.class)
                .isThrownBy(() -> bearer.validatedToken(request))
                .satisfies(failure -> assertThat(failure.status()).isEqualTo(status));
    }

    private LocalMaintainerBearer configure(boolean enabled, String... profiles) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profiles);
        return new LocalMaintainerBearer(
                auth,
                Clock.fixed(NOW, ZoneOffset.UTC),
                environment,
                new LocalBearerProperties(enabled, "test-fixture", SUBJECT));
    }

    private static JWTClaimsSet.Builder validClaims() {
        return new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .subject(SUBJECT)
                .audience("catalog-api")
                .expirationTime(Date.from(NOW.plusSeconds(60)))
                .claim("azp", CLIENT)
                .claim("typ", "Bearer")
                .claim("sid", "fixture-session")
                .claim("realm_access", Map.of("roles", List.of("CATALOG_MAINTAINER")));
    }

    private static String sign(JWTClaimsSet.Builder claims, JWSAlgorithm algorithm, RSAKey signingKey)
            throws JOSEException {
        return sign(claims.build(), algorithm, signingKey);
    }

    private static String sign(JWTClaimsSet claims, JWSAlgorithm algorithm, RSAKey signingKey) throws JOSEException {
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(algorithm).keyID(signingKey.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(signingKey));
        return jwt.serialize();
    }

    private static MockHttpServletRequest request(String token) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        return request;
    }

    private static void respond(HttpExchange exchange, ProviderResponse response) throws IOException {
        try (exchange) {
            byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, "application/json");
            exchange.sendResponseHeaders(response.status(), bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private record ProviderResponse(int status, String body) {}
}
