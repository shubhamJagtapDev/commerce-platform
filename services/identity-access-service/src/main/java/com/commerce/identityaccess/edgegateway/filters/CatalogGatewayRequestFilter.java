package com.commerce.identityaccess.edgegateway.filters;

import com.commerce.identityaccess.auth.filters.BffSessionAuthenticationFilter;
import com.commerce.identityaccess.auth.models.PrincipalContext;
import com.commerce.identityaccess.auth.models.ResolvedBffSession;
import com.commerce.identityaccess.auth.services.BffSessionService;
import com.commerce.identityaccess.edgegateway.GatewayRequestRejectedException;
import com.commerce.identityaccess.edgegateway.LocalMaintainerBearer;
import com.commerce.identityaccess.edgegateway.config.GatewayRouteSpec;
import java.util.function.Function;
import org.springframework.http.HttpStatus;
import org.springframework.web.servlet.function.ServerRequest;

public final class CatalogGatewayRequestFilter implements Function<ServerRequest, ServerRequest> {
    private final GatewayRouteSpec route;
    private final BffSessionService sessionService;

    private final LocalMaintainerBearer localMaintainerBearer;

    public CatalogGatewayRequestFilter(
            GatewayRouteSpec route, BffSessionService sessionService, LocalMaintainerBearer localMaintainerBearer) {
        this.route = route;
        this.sessionService = sessionService;
        this.localMaintainerBearer = localMaintainerBearer;
    }

    @Override
    public ServerRequest apply(ServerRequest request) {
        // Only a read has no body. A change must declare its body length.
        GatewayRequestPolicy.enforceLimits(request, route, !"GET".equals(route.method()));
        String accessToken = localMaintainerBearer.selects(request.servletRequest())
                ? localMaintainerBearer.validatedToken(request.servletRequest())
                : sessionService.resolveMaintainerAccessToken(maintainerPrincipal(request));
        return GatewayRequestPolicy.withHeaders(
                request, GatewayRequestPolicy.relayHeaders(request, route, accessToken));
    }

    private PrincipalContext maintainerPrincipal(ServerRequest request) {
        Object resolved = request.attribute(BffSessionAuthenticationFilter.RESOLVED_SESSION_ATTRIBUTE)
                .orElse(null);
        if (!(resolved instanceof ResolvedBffSession session)) {
            throw new GatewayRequestRejectedException(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED");
        }
        PrincipalContext principal = session.principal();
        if (!principal.authorities().contains("ROLE_CATALOG_MAINTAINER")) {
            throw new GatewayRequestRejectedException(HttpStatus.FORBIDDEN, "FORBIDDEN");
        }
        return principal;
    }
}
