package com.commerce.catalog.web;

import com.commerce.catalog.catalogsecurity.ActiveMaintainerCheck;
import com.commerce.catalog.catalogsecurity.exceptions.CatalogAuthorizationException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Checks the active maintainer grant before Catalog reads any parameter, header, or body. A caller without a grant
 * therefore gets 403 and learns nothing about the request rules. A command locks the grant again in its transaction.
 */
@Component
class MaintainerGrantInterceptor implements HandlerInterceptor {
    static final String PATHS = "/api/v1/catalog/maintenance/**";

    private final ActiveMaintainerCheck maintainerCheck;

    MaintainerGrantInterceptor(ActiveMaintainerCheck maintainerCheck) {
        this.maintainerCheck = maintainerCheck;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // The security chain admits these paths only with a valid Catalog token.
        if (!(SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken token)) {
            throw new CatalogAuthorizationException();
        }
        maintainerCheck.requireActive(TokenIdentity.issuer(token), TokenIdentity.subject(token));
        return true;
    }
}
