package com.commerce.identityaccess.edgegateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commerce.identityaccess.auth.configs.AuthProperties;
import com.commerce.identityaccess.auth.filters.BffSessionAuthenticationFilter;
import com.commerce.identityaccess.auth.models.PrincipalContext;
import com.commerce.identityaccess.auth.models.PrincipalKind;
import com.commerce.identityaccess.auth.models.ResolvedBffSession;
import com.commerce.identityaccess.auth.services.BffSessionService;
import com.commerce.identityaccess.config.GlobalProblemHandler;
import com.commerce.identityaccess.customeraccount.services.CustomerAccountService;
import com.commerce.identityaccess.edgegateway.config.GatewayRouteProperties;
import com.commerce.identityaccess.edgegateway.config.GatewayRouteSpec;
import com.commerce.identityaccess.edgegateway.config.LocalBearerProperties;
import com.commerce.identityaccess.edgegateway.config.LocalCustomerBearerProperties;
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
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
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
import org.springframework.cloud.gateway.server.mvc.handler.GatewayServerResponse;
import org.springframework.cloud.gateway.server.mvc.handler.ProxyExchangeHandlerFunction;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.StaticWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver;

class LocalMaintainerBearerTest {
    private static final Instant NOW = Instant.parse("2026-08-23T10:15:30Z");
    private static final String ISSUER = "http://issuer.example/realms/commerce";
    private static final String SUBJECT = "fixture-subject";
    private static final String CLIENT = "identity-access-local-maintainer";
    private static final String BFF_CLIENT = "identity-access-bff";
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

    @ParameterizedTest
    @ValueSource(strings = {"stg", "prd"})
    void customerMockRoutesAreAbsentByDefaultAndForcedEnablementFails(String profile) {
        new ApplicationContextRunner()
                .withInitializer(context -> context.getEnvironment().setActiveProfiles(profile))
                .withUserConfiguration(LocalCustomerGatewayConfiguration.class)
                .run(context -> assertThat(context).doesNotHaveBean("localCustomerRoutes"));

        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("dev", profile);
        assertThatExceptionOfType(IllegalStateException.class)
                .isThrownBy(() -> new LocalCustomerAccess(
                        auth,
                        Clock.systemUTC(),
                        environment,
                        new LocalBearerProperties(true, "test-fixture", SUBJECT),
                        mock(CustomerAccountService.class),
                        customerProperties(),
                        mock(BffSessionService.class),
                        bffRegistrations()))
                .withMessage("Local bearer access requires development profiles");
    }

    @Test
    void customerAdmissionRequiresInitializationAndAnAvailableActiveAccount() throws JOSEException {
        CustomerAccountService accounts = mock(CustomerAccountService.class);
        LocalCustomerAccess customer = customerAccess(accounts);
        UUID accountId = UUID.randomUUID();
        String token =
                sign(customerClaims().claim("customer_account_id", accountId.toString()), JWSAlgorithm.RS256, key);

        assertCustomerDenied(customer, token, HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(introspections.get()).isZero();

        customer.completeInitialization(Set.of(SUBJECT));
        when(accounts.isActiveBinding(accountId, ISSUER, SUBJECT))
                .thenReturn(true, false)
                .thenThrow(new DataAccessResourceFailureException("test"));
        introspectionOverride.set(new ProviderResponse(200, "{\"active\":true}"));

        assertThat(customer.admittedToken(request(token)).equals(token)).isTrue();
        assertCustomerDenied(customer, token, HttpStatus.UNAUTHORIZED);
        assertCustomerDenied(customer, token, HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void customerGatewayDeniesWritesWhenTheAccountIsInactiveOrUnavailable() throws Exception {
        CustomerAccountService accounts = mock(CustomerAccountService.class);
        LocalCustomerAccess customer = customerAccess(accounts);
        customer.completeInitialization(Set.of(SUBJECT));
        UUID accountId = UUID.randomUUID();
        String token =
                sign(customerClaims().claim("customer_account_id", accountId.toString()), JWSAlgorithm.RS256, key);
        introspectionOverride.set(new ProviderResponse(200, "{\"active\":true}"));
        when(accounts.isActiveBinding(accountId, ISSUER, SUBJECT))
                .thenReturn(false)
                .thenThrow(new DataAccessResourceFailureException("test"))
                .thenReturn(true);

        var downstream = mock(ProxyExchangeHandlerFunction.class);
        try (StaticWebApplicationContext context = new StaticWebApplicationContext()) {
            MockMvc http = customerGateway(customer, context, downstream);
            http.perform(get(GatewayRouteRegistry.LOCAL_CUSTOMER_RESOURCE_PATH, accountId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                            .header(HttpHeaders.TRANSFER_ENCODING, "chunked"))
                    .andExpect(status().isContentTooLarge())
                    .andExpect(jsonPath("$.code").value("REQUEST_TOO_LARGE"));
            String mismatchedToken = sign(
                    customerClaims()
                            .claim("customer_account_id", UUID.randomUUID().toString()),
                    JWSAlgorithm.RS256,
                    key);
            replaceFixture(http, accountId, mismatchedToken)
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
            replaceFixture(http, accountId, token)
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
            replaceFixture(http, accountId, token)
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("DEPENDENCY_UNAVAILABLE"));
            verify(downstream, never()).handle(any());

            when(downstream.handle(any()))
                    .thenReturn(GatewayServerResponse.noContent().build());
            replaceFixture(http, accountId, token).andExpect(status().isNoContent());
            verify(downstream).handle(any());
        }
    }

    private static ResultActions replaceFixture(MockMvc http, UUID accountId, String token) throws Exception {
        return http.perform(put(GatewayRouteRegistry.LOCAL_CUSTOMER_RESOURCE_PATH, accountId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"value\":\"denied\"}"));
    }

    private static MockMvc customerGateway(
            LocalCustomerAccess customer,
            StaticWebApplicationContext context,
            ProxyExchangeHandlerFunction downstream) {
        var catalog = new GatewayRouteSpec(
                "catalog-authorization-probe",
                "POST",
                "/api/v1/catalog/authorization-probes",
                URI.create("http://catalog-service:8081"),
                GatewayRouteSpec.AccessClass.MAINTAINER,
                Duration.ofSeconds(1),
                1024,
                16384,
                20);
        var registry = new GatewayRouteRegistry(new GatewayRouteProperties(List.of(catalog)), customerProperties());
        registry.afterPropertiesSet();
        context.registerSingleton("globalProblemHandler", GlobalProblemHandler.class);
        context.getBeanFactory().registerSingleton("mockDownstream", downstream);
        context.refresh();
        var exceptions = new ExceptionHandlerExceptionResolver();
        exceptions.setApplicationContext(context);
        exceptions.setMessageConverters(List.of(new JacksonJsonHttpMessageConverter()));
        exceptions.afterPropertiesSet();
        return MockMvcBuilders.routerFunctions(new LocalCustomerGatewayConfiguration()
                        .localCustomerRoutes(registry, customer, customerProperties()))
                .addInterceptors(new HandlerInterceptor() {
                    @Override
                    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                        request.setAttribute(DispatcherServlet.WEB_APPLICATION_CONTEXT_ATTRIBUTE, context);
                        return true;
                    }
                })
                .setHandlerExceptionResolvers(exceptions)
                .build();
    }

    @Test
    void customerGatewayDeniesWritesWithInvalidClaims() throws Exception {
        LocalCustomerAccess customer = customerAccess(mock(CustomerAccountService.class));
        customer.completeInitialization(Set.of(SUBJECT));
        introspectionOverride.set(new ProviderResponse(200, "{\"active\":true}"));
        UUID accountId = UUID.randomUUID();
        var invalidClaims = List.of(
                customerClaims(),
                customerClaims().claim("customer_account_id", "not-a-uuid"),
                customerClaims()
                        .claim(
                                "customer_account_id",
                                List.of(accountId.toString(), UUID.randomUUID().toString())),
                customerClaims()
                        .claim("customer_account_id", accountId.toString())
                        .audience("catalog-api"),
                customerClaims()
                        .claim("customer_account_id", accountId.toString())
                        .claim("azp", CLIENT),
                customerClaims()
                        .claim("customer_account_id", accountId.toString())
                        .expirationTime(Date.from(NOW)));

        var downstream = mock(ProxyExchangeHandlerFunction.class);
        try (StaticWebApplicationContext context = new StaticWebApplicationContext()) {
            MockMvc http = customerGateway(customer, context, downstream);
            for (JWTClaimsSet.Builder claims : invalidClaims) {
                String token = sign(claims, JWSAlgorithm.RS256, key);
                replaceFixture(http, accountId, token)
                        .andExpect(status().isUnauthorized())
                        .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
            }
            verify(downstream, never()).handle(any());
        }
    }

    @Test
    void customerGatewayDeniesBffWritesWithInvalidClaimsOrAnInactiveAccount() throws Exception {
        var accounts = mock(CustomerAccountService.class);
        var sessions = mock(BffSessionService.class);
        LocalCustomerAccess customer = customerAccess(accounts, sessions);
        customer.completeInitialization(Set.of(SUBJECT));
        introspectionOverride.set(new ProviderResponse(200, "{\"active\":true}"));
        UUID accountId = UUID.randomUUID();
        PrincipalContext principal = new PrincipalContext(
                UUID.randomUUID(),
                ISSUER,
                SUBJECT,
                PrincipalKind.CUSTOMER,
                accountId,
                0L,
                NOW,
                Set.of("ROLE_CUSTOMER"));
        var invalidClaims = List.of(
                customerClaims(),
                customerClaims().claim("customer_account_id", "not-a-uuid"),
                customerClaims()
                        .claim(
                                "customer_account_id",
                                List.of(accountId.toString(), UUID.randomUUID().toString())),
                customerClaims().claim("customer_account_id", UUID.randomUUID().toString()),
                customerClaims().claim("customer_account_id", accountId.toString()));
        var downstream = mock(ProxyExchangeHandlerFunction.class);
        try (StaticWebApplicationContext context = new StaticWebApplicationContext()) {
            MockMvc http = customerGateway(customer, context, downstream);
            for (JWTClaimsSet.Builder claims : invalidClaims) {
                String token = sign(claims.claim("azp", BFF_CLIENT), JWSAlgorithm.RS256, key);
                when(sessions.resolveCustomerAccessToken(principal)).thenReturn(token);
                replaceBffFixture(http, accountId, principal).andExpect(status().isUnauthorized());
            }
            String unsupportedActor = sign(
                    customerClaims()
                            .claim("azp", BFF_CLIENT)
                            .claim("customer_account_id", accountId.toString())
                            .claim("realm_access", Map.of("roles", List.of("CUSTOMER", "CATALOG_MAINTAINER"))),
                    JWSAlgorithm.RS256,
                    key);
            when(sessions.resolveCustomerAccessToken(principal)).thenReturn(unsupportedActor);
            replaceBffFixture(http, accountId, principal).andExpect(status().isForbidden());
            verify(downstream, never()).handle(any());
        }
    }

    private static ResultActions replaceBffFixture(MockMvc http, UUID accountId, PrincipalContext principal)
            throws Exception {
        return http.perform(put(GatewayRouteRegistry.LOCAL_CUSTOMER_RESOURCE_PATH, accountId)
                .requestAttr(
                        BffSessionAuthenticationFilter.RESOLVED_SESSION_ATTRIBUTE,
                        new ResolvedBffSession(principal, "test-csrf"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"value\":\"denied\"}"));
    }

    private LocalCustomerAccess customerAccess(CustomerAccountService accounts) {
        return customerAccess(accounts, mock(BffSessionService.class));
    }

    private LocalCustomerAccess customerAccess(CustomerAccountService accounts, BffSessionService sessions) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("dev");
        return new LocalCustomerAccess(
                auth,
                Clock.fixed(NOW, ZoneOffset.UTC),
                environment,
                new LocalBearerProperties(true, "test-fixture", SUBJECT),
                accounts,
                customerProperties(),
                sessions,
                bffRegistrations());
    }

    private static InMemoryClientRegistrationRepository bffRegistrations() {
        return new InMemoryClientRegistrationRepository(ClientRegistration.withRegistrationId("keycloak")
                .clientId(BFF_CLIENT)
                .clientSecret("test-bff-secret")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .authorizationUri(ISSUER + "/auth")
                .tokenUri(ISSUER + "/token")
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .build());
    }

    private static LocalCustomerBearerProperties customerProperties() {
        return new LocalCustomerBearerProperties(
                true,
                "test-customer-fixture",
                "ingress",
                "admin",
                "admin-password",
                "customer-a-password",
                "customer-b-password");
    }

    private static void assertCustomerDenied(LocalCustomerAccess access, String token, HttpStatus status) {
        assertThatExceptionOfType(GatewayRequestRejectedException.class)
                .isThrownBy(() -> access.admittedToken(request(token)))
                .satisfies(failure -> assertThat(failure.status()).isEqualTo(status));
    }

    private static JWTClaimsSet.Builder customerClaims() {
        return validClaims()
                .audience("local-customer-mock")
                .claim("azp", LocalCustomerAccess.CLIENT_ID)
                .claim("realm_access", Map.of("roles", List.of("CUSTOMER")));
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
