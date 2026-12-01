package com.commerce.identityaccess.edgegateway;

import static org.springframework.cloud.gateway.server.mvc.filter.AfterFilterFunctions.removeResponseHeader;
import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.uri;
import static org.springframework.cloud.gateway.server.mvc.handler.GatewayRouterFunctions.route;
import static org.springframework.cloud.gateway.server.mvc.handler.HandlerFunctions.http;
import static org.springframework.web.servlet.function.RequestPredicates.method;
import static org.springframework.web.servlet.function.RequestPredicates.path;

import com.commerce.identityaccess.auth.services.BffSessionService;
import com.commerce.identityaccess.edgegateway.config.GatewayRouteSpec;
import com.commerce.identityaccess.edgegateway.config.LocalBearerProperties;
import com.commerce.identityaccess.edgegateway.config.LocalCustomerBearerProperties;
import com.commerce.identityaccess.edgegateway.filters.CatalogGatewayRequestFilter;
import com.commerce.identityaccess.edgegateway.filters.GatewayAdmissionFilter;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.gateway.server.mvc.config.GatewayMvcProperties;
import org.springframework.cloud.gateway.server.mvc.handler.ProxyExchange;
import org.springframework.cloud.gateway.server.mvc.handler.RestClientProxyExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({LocalBearerProperties.class, LocalCustomerBearerProperties.class})
public class CatalogGatewayConfiguration {
    @Bean
    ProxyExchange catalogGatewayProxyExchange(GatewayMvcProperties gatewayProperties) {
        Duration timeout = Duration.ofSeconds(1);
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(timeout);
        RestClient restClient =
                RestClient.builder().requestFactory(requestFactory).build();
        return new RestClientProxyExchange(restClient, gatewayProperties);
    }

    @Bean
    RouterFunction<ServerResponse> catalogMaintainerRoutes(
            GatewayRouteRegistry registry,
            BffSessionService sessionService,
            LocalMaintainerBearer localMaintainerBearer) {
        return registry.routes().stream()
                .filter(specification -> specification.access() == GatewayRouteSpec.AccessClass.MAINTAINER)
                .map(specification -> maintainerRoute(specification, sessionService, localMaintainerBearer))
                .reduce(RouterFunction::and)
                .orElseThrow();
    }

    private static RouterFunction<ServerResponse> maintainerRoute(
            GatewayRouteSpec specification, BffSessionService sessionService, LocalMaintainerBearer bearer) {
        HttpMethod httpMethod = HttpMethod.valueOf(specification.method());
        CatalogGatewayRequestFilter requestFilter =
                new CatalogGatewayRequestFilter(specification, sessionService, bearer);
        return route(specification.id())
                .route(method(httpMethod).and(path(specification.path())), http())
                .filter(new GatewayAdmissionFilter(specification.admissionCapacity()))
                .before(requestFilter)
                .before(uri(specification.target()))
                .after(removeResponseHeader("Set-Cookie"))
                .after(removeResponseHeader("Server"))
                .build();
    }
}
