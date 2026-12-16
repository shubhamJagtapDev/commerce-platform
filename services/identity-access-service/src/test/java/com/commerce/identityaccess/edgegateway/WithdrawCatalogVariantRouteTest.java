package com.commerce.identityaccess.edgegateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import com.commerce.identityaccess.auth.filters.BffSessionAuthenticationFilter;
import com.commerce.identityaccess.auth.models.PrincipalContext;
import com.commerce.identityaccess.auth.models.PrincipalKind;
import com.commerce.identityaccess.auth.models.ResolvedBffSession;
import com.commerce.identityaccess.auth.services.BffSessionService;
import com.commerce.identityaccess.edgegateway.config.GatewayRouteSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.cloud.gateway.server.mvc.handler.GatewayServerResponse;
import org.springframework.cloud.gateway.server.mvc.handler.ProxyExchange;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** The route that withdraws a catalog variant: its configuration, its security, and what the gateway forwards. */
@SpringBootTest(
        properties = {
            "commerce.local-bearer.enabled=false",
            "commerce.auth.public-origin=http://localhost:8080",
            "IDENTITY_OIDC_CLIENT_SECRET=test-client-secret",
            "IDENTITY_AUTH_ENCRYPTION_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
            "IDENTITY_AUTH_HMAC_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
            "IDENTITY_REGISTRATION_INTENT_HMAC_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        })
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class WithdrawCatalogVariantRouteTest {
    private static final String ORIGIN = "http://localhost:8080";
    private static final String CSRF_TOKEN = "session-csrf-token";
    private static final String WITHDRAW_PATH =
            "/api/v1/catalog/maintenance/products/{productId}/variants/{variantId}/withdraw";
    private static final String KEY = "0123456789abcdef";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

    @Autowired
    private MockMvc mvc;

    @Autowired
    private GatewayRouteRegistry registry;

    @MockitoBean
    private BffSessionService sessionService;

    @MockitoBean
    private ProxyExchange catalog;

    @BeforeEach
    void catalogAcceptsEveryForwardedRequest() {
        when(catalog.request(any())).thenCallRealMethod();
        when(catalog.exchange(any())).thenReturn(GatewayServerResponse.ok().build());
        when(sessionService.resolveMaintainerAccessToken(any())).thenReturn("server-held-token");
    }

    @Test
    void routeIsAMaintainerPostWithTheWriteLimits() {
        GatewayRouteSpec route = registry.routes().stream()
                .filter(candidate -> "withdraw-catalog-variant".equals(candidate.id()))
                .findFirst()
                .orElseThrow();

        assertThat(route.method()).isEqualTo("POST");
        assertThat(route.path()).isEqualTo(WITHDRAW_PATH);
        assertThat(route.access()).isEqualTo(GatewayRouteSpec.AccessClass.MAINTAINER);
        assertThat(route.deadline()).isEqualTo(Duration.ofSeconds(1));
        assertThat(route.maxRequestBytes()).isEqualTo(262_144);
        assertThat(route.admissionCapacity()).isEqualTo(20);
    }

    @Test
    void callWithoutASessionIsRejectedBeforeCatalog() throws Exception {
        var response = mvc.perform(withdraw().header("Origin", ORIGIN).header("X-CSRF-Token", CSRF_TOKEN))
                .andReturn()
                .getResponse();

        assertThat(response.getStatus()).isEqualTo(401);
        verify(catalog, never()).exchange(any());
    }

    @Test
    void sessionWithoutTheCsrfTokenIsRejectedBeforeCatalog() throws Exception {
        var response = mvc.perform(sessionWithdrawal()).andReturn().getResponse();

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).contains("CSRF_REJECTED");
        verify(catalog, never()).exchange(any());
    }

    @Test
    void sessionWithdrawalForwardsTheServerHeldTokenAndTheKeyToCatalog() throws Exception {
        var response = mvc.perform(sessionWithdrawal().header("X-CSRF-Token", CSRF_TOKEN))
                .andReturn()
                .getResponse();

        assertThat(response.getStatus()).isEqualTo(200);
        ArgumentCaptor<ProxyExchange.Request> forwarded = ArgumentCaptor.forClass(ProxyExchange.Request.class);
        verify(catalog).exchange(forwarded.capture());
        HttpHeaders headers = forwarded.getValue().getHeaders();
        assertThat(forwarded.getValue().getMethod()).isEqualTo(HttpMethod.POST);
        assertThat(headers.getFirst(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer server-held-token");
        assertThat(headers.getFirst("Idempotency-Key")).isEqualTo(KEY);
    }

    @Test
    void bodyOver256KibIsRejectedBeforeCatalog() throws Exception {
        var response = mvc.perform(
                        sessionWithdrawal().header("X-CSRF-Token", CSRF_TOKEN).content(" ".repeat(262_145)))
                .andReturn()
                .getResponse();

        assertThat(response.getStatus()).isEqualTo(413);
        verify(catalog, never()).exchange(any());
    }

    private static MockHttpServletRequestBuilder sessionWithdrawal() {
        return withdraw()
                .requestAttr(BffSessionAuthenticationFilter.RESOLVED_SESSION_ATTRIBUTE, session())
                .header("Origin", ORIGIN);
    }

    private static MockHttpServletRequestBuilder withdraw() {
        return request(
                        HttpMethod.POST,
                        WITHDRAW_PATH
                                .replace("{productId}", UUID.randomUUID().toString())
                                .replace("{variantId}", UUID.randomUUID().toString()))
                .header("Idempotency-Key", KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"expectedVersion\":0}");
    }

    private static ResolvedBffSession session() {
        return new ResolvedBffSession(
                new PrincipalContext(
                        UUID.randomUUID(),
                        "http://issuer.example",
                        "maintainer",
                        PrincipalKind.CATALOG_MAINTAINER,
                        null,
                        null,
                        Instant.now(),
                        Set.of("ROLE_CATALOG_MAINTAINER")),
                CSRF_TOKEN);
    }
}
