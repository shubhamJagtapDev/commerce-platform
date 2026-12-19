package com.commerce.identityaccess.edgegateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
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
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.cloud.gateway.server.mvc.handler.GatewayServerResponse;
import org.springframework.cloud.gateway.server.mvc.handler.ProxyExchange;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Every maintainer write route: a session needs CSRF, and only a local bearer login can omit it. */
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
class MaintainerWriteCsrfTest {
    private static final String ORIGIN = "http://localhost:8080";
    private static final String CSRF_TOKEN = "session-csrf-token";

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
    private LocalMaintainerBearer bearer;

    @MockitoBean
    private ProxyExchange catalog;

    private List<GatewayRouteSpec> writeRoutes;

    @BeforeEach
    void catalogAcceptsEveryForwardedRequest() {
        when(catalog.request(any())).thenCallRealMethod();
        when(catalog.exchange(any())).thenReturn(GatewayServerResponse.ok().build());
        when(sessionService.resolveMaintainerAccessToken(any())).thenReturn("server-held-token");
        writeRoutes = registry.routes().stream()
                .filter(route -> route.access() == GatewayRouteSpec.AccessClass.MAINTAINER)
                .filter(route -> !"GET".equals(route.method()))
                .toList();
    }

    @Test
    void draftCreationReplacementPublishVariantWithdrawalAndDiscardAreWriteRoutes() {
        assertThat(writeRoutes)
                .extracting(route -> route.method() + " " + route.path())
                .contains(
                        "POST /api/v1/catalog/maintenance/products",
                        "PUT /api/v1/catalog/maintenance/products/{productId}/draft",
                        "POST /api/v1/catalog/maintenance/products/{productId}/publish",
                        "POST /api/v1/catalog/maintenance/products/{productId}/variants/{variantId}/withdraw",
                        "POST /api/v1/catalog/maintenance/products/{productId}/discard");
    }

    @Test
    void sessionWriteWithoutTheCsrfTokenIsRejected() throws Exception {
        for (GatewayRouteSpec route : writeRoutes) {
            for (String token : List.of("", "other-token")) {
                var response = mvc.perform(sessionWrite(route).header("X-CSRF-Token", token))
                        .andReturn()
                        .getResponse();

                assertThat(response.getStatus()).as(route.id()).isEqualTo(403);
                assertThat(response.getContentAsString()).contains("CSRF_REJECTED");
            }
        }
        verify(catalog, never()).exchange(any());
    }

    @Test
    void sessionWriteFromAnotherOriginIsRejected() throws Exception {
        for (GatewayRouteSpec route : writeRoutes) {
            var foreign = write(route)
                    .requestAttr(BffSessionAuthenticationFilter.RESOLVED_SESSION_ATTRIBUTE, session())
                    .header("Origin", "https://attacker.example")
                    .header("X-CSRF-Token", CSRF_TOKEN);

            assertThat(mvc.perform(foreign).andReturn().getResponse().getStatus())
                    .as(route.id())
                    .isEqualTo(403);
        }
        verify(catalog, never()).exchange(any());
    }

    @Test
    void sessionWriteWithTheCsrfTokenReachesCatalog() throws Exception {
        for (GatewayRouteSpec route : writeRoutes) {
            clearInvocations(catalog);

            var response = mvc.perform(sessionWrite(route).header("X-CSRF-Token", CSRF_TOKEN))
                    .andReturn()
                    .getResponse();

            assertThat(response.getStatus()).as(route.id()).isEqualTo(200);
            verify(catalog).exchange(any());
        }
    }

    @Test
    void localBearerWriteNeedsNoCsrfTokenInLocalMode() throws Exception {
        when(bearer.selects(any())).thenReturn(true);
        when(bearer.validatedToken(any())).thenReturn("local-token");

        for (GatewayRouteSpec route : writeRoutes) {
            clearInvocations(catalog);

            var response = mvc.perform(write(route).header("Authorization", "Bearer local-token"))
                    .andReturn()
                    .getResponse();

            assertThat(response.getStatus())
                    .as("Add %s %s to the CSRF rule in SecurityConfiguration", route.method(), route.path())
                    .isEqualTo(200);
            verify(catalog).exchange(any());
        }
    }

    @Test
    void bearerWriteOutsideLocalModeIsRejected() throws Exception {
        when(bearer.selects(any())).thenReturn(false);

        for (GatewayRouteSpec route : writeRoutes) {
            var response = mvc.perform(write(route).header("Authorization", "Bearer local-token"))
                    .andReturn()
                    .getResponse();

            assertThat(response.getStatus()).as(route.id()).isEqualTo(401);
        }
        verify(catalog, never()).exchange(any());
    }

    private static MockHttpServletRequestBuilder sessionWrite(GatewayRouteSpec route) {
        return write(route)
                .requestAttr(BffSessionAuthenticationFilter.RESOLVED_SESSION_ATTRIBUTE, session())
                .header("Origin", ORIGIN);
    }

    private static MockHttpServletRequestBuilder write(GatewayRouteSpec route) {
        String path = route.path().replaceAll("\\{[^}]+}", UUID.randomUUID().toString());
        return request(HttpMethod.valueOf(route.method()), path)
                .header("Idempotency-Key", "0123456789abcdef")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}");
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
