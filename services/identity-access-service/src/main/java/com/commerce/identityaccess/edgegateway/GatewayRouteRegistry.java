package com.commerce.identityaccess.edgegateway;

import com.commerce.identityaccess.edgegateway.config.GatewayRouteProperties;
import com.commerce.identityaccess.edgegateway.config.GatewayRouteSpec;
import com.commerce.identityaccess.edgegateway.config.LocalCustomerBearerProperties;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Component;

@Component
public class GatewayRouteRegistry implements InitializingBean {

    public static final String LOCAL_CUSTOMER_RESOURCE_PATH = "/api/v1/local/customer-resources/{accountId}";
    static final String LOCAL_CUSTOMER_MOCK_HOST = "local-customer-mock";

    private final List<GatewayRouteSpec> routes;

    public GatewayRouteRegistry(GatewayRouteProperties properties, LocalCustomerBearerProperties customer) {
        List<GatewayRouteSpec> configuredRoutes = new ArrayList<>(properties.routes());
        if (configuredRoutes.isEmpty()
                || configuredRoutes.stream()
                        .anyMatch(route -> route.access() != GatewayRouteSpec.AccessClass.MAINTAINER)) {
            throw new IllegalStateException("Catalog gateway routes must be explicit and for maintainers only");
        }
        if (customer.enabled()) {
            configuredRoutes.add(localCustomerRoute("read-local-customer-resource", "GET"));
            configuredRoutes.add(localCustomerRoute("replace-local-customer-resource", "PUT"));
        }
        routes = List.copyOf(configuredRoutes);
    }

    public List<GatewayRouteSpec> routes() {
        return routes;
    }

    private static GatewayRouteSpec localCustomerRoute(String id, String method) {
        return new GatewayRouteSpec(
                id,
                method,
                LOCAL_CUSTOMER_RESOURCE_PATH,
                URI.create("http://" + LOCAL_CUSTOMER_MOCK_HOST + ":8080"),
                GatewayRouteSpec.AccessClass.CUSTOMER,
                Duration.ofSeconds(1),
                1024,
                16_384,
                20);
    }

    @Override
    public void afterPropertiesSet() {
        GatewayRouteValidator.validate(routes());
    }
}
