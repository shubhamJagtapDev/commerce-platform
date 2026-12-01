package com.commerce.identityaccess.edgegateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import com.commerce.identityaccess.edgegateway.config.GatewayRouteSpec;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(
        properties = {
            "commerce.local-bearer.enabled=false",
            "IDENTITY_OIDC_CLIENT_SECRET=test-client-secret",
            "IDENTITY_AUTH_ENCRYPTION_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
            "IDENTITY_AUTH_HMAC_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
            "IDENTITY_REGISTRATION_INTENT_HMAC_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        })
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class MaintainerRouteSecurityTest {
    /** The security chain's problem type. The gateway filter's own 401 uses {@code authentication-required}. */
    private static final String SECURITY_LAYER_REJECTION = "urn:commerce:problem:missing-session";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

    @Autowired
    private MockMvc mvc;

    @Autowired
    private GatewayRouteRegistry registry;

    @Test
    void securityRulesRejectAnonymousCallsToEveryMaintainerRoute() throws Exception {
        var maintainerRoutes = registry.routes().stream()
                .filter(route -> route.access() == GatewayRouteSpec.AccessClass.MAINTAINER)
                .toList();
        assertThat(maintainerRoutes).isNotEmpty();

        for (GatewayRouteSpec route : maintainerRoutes) {
            String path = route.path().replaceAll("\\{[^}]+}", UUID.randomUUID().toString());
            var anonymous = request(HttpMethod.valueOf(route.method()), path);
            if (!"GET".equals(route.method())) {
                // A valid CSRF token, so that the CSRF check cannot hide a missing authorization rule.
                anonymous.with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{}");
            }

            var response = mvc.perform(anonymous).andReturn().getResponse();

            assertThat(response.getStatus()).as(route.id()).isEqualTo(401);
            assertThat(response.getContentAsString())
                    .as("Add %s %s to the maintainer rules in SecurityConfiguration", route.method(), route.path())
                    .contains(SECURITY_LAYER_REJECTION);
        }
    }
}
