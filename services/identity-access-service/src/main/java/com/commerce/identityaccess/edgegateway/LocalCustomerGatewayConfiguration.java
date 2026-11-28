package com.commerce.identityaccess.edgegateway;

import static org.springframework.cloud.gateway.server.mvc.filter.AfterFilterFunctions.removeResponseHeader;
import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.uri;
import static org.springframework.cloud.gateway.server.mvc.handler.GatewayRouterFunctions.route;
import static org.springframework.cloud.gateway.server.mvc.handler.HandlerFunctions.http;
import static org.springframework.web.servlet.function.RequestPredicates.method;
import static org.springframework.web.servlet.function.RequestPredicates.path;

import com.commerce.identityaccess.edgegateway.config.GatewayRouteSpec;
import com.commerce.identityaccess.edgegateway.config.LocalCustomerBearerProperties;
import com.commerce.identityaccess.edgegateway.filters.GatewayAdmissionFilter;
import com.commerce.identityaccess.edgegateway.filters.GatewayRequestPolicy;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "commerce.local-bearer.customer.enabled", havingValue = "true")
class LocalCustomerGatewayConfiguration {
    @Bean
    RouterFunction<ServerResponse> localCustomerRoutes(
            GatewayRouteRegistry registry, LocalCustomerAccess access, LocalCustomerBearerProperties properties) {
        return registry.routes().stream()
                .filter(specification -> specification.access() == GatewayRouteSpec.AccessClass.CUSTOMER)
                .map(specification -> customerRoute(specification, access, properties.mockIngressKey()))
                .reduce(RouterFunction::and)
                .orElseThrow();
    }

    private static RouterFunction<ServerResponse> customerRoute(
            GatewayRouteSpec specification, LocalCustomerAccess access, String ingressKey) {
        HttpMethod httpMethod = HttpMethod.valueOf(specification.method());
        return route(specification.id())
                .route(method(httpMethod).and(path(specification.path())), http())
                .filter(new GatewayAdmissionFilter(specification.admissionCapacity()))
                .before(request -> {
                    boolean isWrite = HttpMethod.PUT.equals(httpMethod);
                    GatewayRequestPolicy.enforceLimits(request, specification, isWrite);
                    if (isWrite
                            && request.headers()
                                    .contentType()
                                    .filter(MediaType.APPLICATION_JSON::includes)
                                    .isEmpty()) {
                        throw new GatewayRequestRejectedException(
                                HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE");
                    }
                    String accessToken = access.admittedToken(request.servletRequest());
                    HttpHeaders headers = GatewayRequestPolicy.relayHeaders(request, specification, accessToken);
                    headers.set("X-Commerce-Local-Ingress", ingressKey);
                    return GatewayRequestPolicy.withHeaders(request, headers);
                })
                .before(uri(specification.target()))
                .after(removeResponseHeader("Set-Cookie"))
                .after(removeResponseHeader("Server"))
                .build();
    }
}
