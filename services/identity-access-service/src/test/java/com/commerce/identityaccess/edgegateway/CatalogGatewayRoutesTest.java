package com.commerce.identityaccess.edgegateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commerce.identityaccess.auth.services.BffSessionService;
import com.commerce.identityaccess.config.GlobalProblemHandler;
import com.commerce.identityaccess.edgegateway.config.GatewayRouteProperties;
import com.commerce.identityaccess.edgegateway.config.GatewayRouteSpec;
import com.commerce.identityaccess.edgegateway.config.LocalCustomerBearerProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.cloud.gateway.server.mvc.common.MvcUtils;
import org.springframework.cloud.gateway.server.mvc.handler.GatewayServerResponse;
import org.springframework.cloud.gateway.server.mvc.handler.ProxyExchangeHandlerFunction;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.StaticWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver;

class CatalogGatewayRoutesTest {
    private static final String CATEGORIES = "/api/v1/catalog/maintenance/categories";
    private static final String BRANDS = "/api/v1/catalog/maintenance/brands";
    private static final String PROBES = "/api/v1/catalog/authorization-probes";
    private static final URI CATALOG = URI.create("http://catalog-service:8081");

    private final LocalMaintainerBearer bearer = mock(LocalMaintainerBearer.class);
    private final ProxyExchangeHandlerFunction downstream = mock(ProxyExchangeHandlerFunction.class);

    @Test
    void registryAcceptsSeveralExplicitMaintainerRoutes() {
        GatewayRouteRegistry registry =
                registry(probe(), list("list-categories", CATEGORIES), list("list-brands", BRANDS));

        assertThat(registry.routes())
                .extracting(GatewayRouteSpec::id)
                .containsExactly("catalog-authorization-probe", "list-categories", "list-brands");
    }

    @Test
    void registryRejectsAnEmptyCatalogRouteList() {
        assertThatThrownBy(() -> registry()).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void registryRejectsAConfiguredRouteThatIsNotForMaintainers() {
        GatewayRouteSpec publicRoute = new GatewayRouteSpec(
                "public",
                "GET",
                CATEGORIES,
                CATALOG,
                GatewayRouteSpec.AccessClass.PUBLIC,
                Duration.ofSeconds(1),
                1,
                16384,
                20);

        assertThatThrownBy(() -> registry(probe(), publicRoute)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void bodylessGetPassesWithTheMaintainerTokenToTheCatalogTarget() throws Exception {
        when(bearer.selects(any())).thenReturn(true);
        when(bearer.validatedToken(any())).thenReturn("maintainer-token");
        when(downstream.handle(any())).thenReturn(GatewayServerResponse.ok().build());

        try (var context = new StaticWebApplicationContext()) {
            gateway(context).perform(get(CATEGORIES + "?limit=5&after=abc")).andExpect(status().isOk());
        }

        ArgumentCaptor<ServerRequest> forwarded = ArgumentCaptor.forClass(ServerRequest.class);
        verify(downstream).handle(forwarded.capture());
        assertThat(forwarded.getValue().headers().asHttpHeaders().getFirst(HttpHeaders.AUTHORIZATION))
                .isEqualTo("Bearer maintainer-token");
        assertThat(forwarded.getValue().attribute(MvcUtils.GATEWAY_REQUEST_URL_ATTR))
                .hasValueSatisfying(target -> assertThat(target).isEqualTo(CATALOG));
    }

    @Test
    void getWithAChunkedBodyIsRejected() throws Exception {
        when(bearer.selects(any())).thenReturn(true);
        when(bearer.validatedToken(any())).thenReturn("maintainer-token");

        try (var context = new StaticWebApplicationContext()) {
            gateway(context)
                    .perform(get(BRANDS).header(HttpHeaders.TRANSFER_ENCODING, "chunked"))
                    .andExpect(status().isContentTooLarge())
                    .andExpect(jsonPath("$.code").value("REQUEST_TOO_LARGE"));
        }

        verify(downstream, never()).handle(any());
    }

    @Test
    void getWithABodyIsRejected() throws Exception {
        when(bearer.selects(any())).thenReturn(true);
        when(bearer.validatedToken(any())).thenReturn("maintainer-token");

        try (var context = new StaticWebApplicationContext()) {
            gateway(context)
                    .perform(get(BRANDS).contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isContentTooLarge());
        }

        verify(downstream, never()).handle(any());
    }

    @Test
    void getWithoutCredentialsIsRejectedBeforeCatalog() throws Exception {
        try (var context = new StaticWebApplicationContext()) {
            gateway(context)
                    .perform(get(CATEGORIES))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
        }

        verify(downstream, never()).handle(any());
    }

    @Test
    void unlistedCatalogPathAndWrongMethodAreNotForwarded() throws Exception {
        when(bearer.selects(any())).thenReturn(true);
        when(bearer.validatedToken(any())).thenReturn("maintainer-token");

        try (var context = new StaticWebApplicationContext()) {
            MockMvc http = gateway(context);
            assertNotRouted(http, get("/api/v1/catalog/maintenance/products"));
            assertNotRouted(http, get(CATEGORIES + "/extra"));
            assertNotRouted(
                    http,
                    post(CATEGORIES).contentType(MediaType.APPLICATION_JSON).content("{}"));
        }

        verify(downstream, never()).handle(any());
    }

    @Test
    void probeStillRequiresABodyLength() throws Exception {
        when(bearer.selects(any())).thenReturn(true);
        when(bearer.validatedToken(any())).thenReturn("maintainer-token");
        when(downstream.handle(any())).thenReturn(GatewayServerResponse.ok().build());

        try (var context = new StaticWebApplicationContext()) {
            MockMvc http = gateway(context);
            http.perform(post(PROBES)
                            .contentType(MediaType.APPLICATION_JSON)
                            .header("Idempotency-Key", "0123456789abcdef")
                            .content("{\"purpose\":\"COM_46_AUTHORIZATION_GATE\"}"))
                    .andExpect(status().isOk());
            http.perform(post(PROBES)
                            .contentType(MediaType.APPLICATION_JSON)
                            .header(HttpHeaders.TRANSFER_ENCODING, "chunked"))
                    .andExpect(status().isContentTooLarge());
        }

        verify(downstream).handle(any());
    }

    private static void assertNotRouted(MockMvc http, RequestBuilder request) {
        assertThatThrownBy(() -> http.perform(request)).isInstanceOf(NoHandlerFoundException.class);
    }

    private MockMvc gateway(StaticWebApplicationContext context) throws Exception {
        GatewayRouteRegistry registry =
                registry(probe(), list("list-categories", CATEGORIES), list("list-brands", BRANDS));
        context.registerSingleton("globalProblemHandler", GlobalProblemHandler.class);
        context.getBeanFactory().registerSingleton("mockDownstream", downstream);
        context.refresh();
        var exceptions = new ExceptionHandlerExceptionResolver();
        exceptions.setApplicationContext(context);
        exceptions.setMessageConverters(List.of(new JacksonJsonHttpMessageConverter()));
        exceptions.afterPropertiesSet();
        return MockMvcBuilders.routerFunctions(new CatalogGatewayConfiguration()
                        .catalogMaintainerRoutes(registry, mock(BffSessionService.class), bearer))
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

    private static GatewayRouteRegistry registry(GatewayRouteSpec... routes) {
        return new GatewayRouteRegistry(
                new GatewayRouteProperties(List.of(routes)),
                new LocalCustomerBearerProperties(false, "", "", "", "", "", ""));
    }

    private static GatewayRouteSpec probe() {
        return new GatewayRouteSpec(
                "catalog-authorization-probe",
                "POST",
                PROBES,
                CATALOG,
                GatewayRouteSpec.AccessClass.MAINTAINER,
                Duration.ofSeconds(1),
                1024,
                16384,
                20);
    }

    private static GatewayRouteSpec list(String id, String path) {
        return new GatewayRouteSpec(
                id,
                "GET",
                path,
                CATALOG,
                GatewayRouteSpec.AccessClass.MAINTAINER,
                Duration.ofSeconds(1),
                262144,
                16384,
                20);
    }
}
