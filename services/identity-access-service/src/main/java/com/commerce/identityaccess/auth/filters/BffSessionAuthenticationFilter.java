package com.commerce.identityaccess.auth.filters;

import com.commerce.identityaccess.auth.exceptions.BffLogoutUnavailableException;
import com.commerce.identityaccess.auth.exceptions.MissingSessionException;
import com.commerce.identityaccess.auth.models.ResolvedBffSession;
import com.commerce.identityaccess.auth.services.BffSessionCookieService;
import com.commerce.identityaccess.auth.services.BffSessionService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collection;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.transaction.TransactionException;
import org.springframework.web.filter.OncePerRequestFilter;

public final class BffSessionAuthenticationFilter extends OncePerRequestFilter {
    public static final String RESOLVED_SESSION_ATTRIBUTE = BffSessionAuthenticationFilter.class.getName() + ".session";
    public static final String LOGOUT_UNAVAILABLE_ATTRIBUTE =
            BffSessionAuthenticationFilter.class.getName() + ".logoutUnavailable";

    private final BffSessionService sessionService;
    private final BffSessionCookieService cookieService;
    private final RequestMatcher logoutRequest;

    public BffSessionAuthenticationFilter(
            BffSessionService sessionService, BffSessionCookieService cookieService, RequestMatcher logoutRequest) {
        this.sessionService = sessionService;
        this.cookieService = cookieService;
        this.logoutRequest = logoutRequest;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String handle = cookieService.read(request);
        if (handle != null) {
            boolean logout = logoutRequest.matches(request);
            try {
                if (logout) {
                    // A revoked handle can retry provider logout without authenticating a BFF request.
                    request.setAttribute(RESOLVED_SESSION_ATTRIBUTE, sessionService.resolveForLogout(handle));
                } else {
                    authenticate(request, sessionService.resolve(handle));
                }
            } catch (MissingSessionException exception) {
                if (!exception.logoutRetryAvailable()) {
                    cookieService.clear(response);
                }
            } catch (DataAccessException | TransactionException exception) {
                if (!logout) {
                    throw exception;
                }
                request.setAttribute(LOGOUT_UNAVAILABLE_ATTRIBUTE, new BffLogoutUnavailableException(exception));
            }
        }
        filterChain.doFilter(request, response);
    }

    private void authenticate(HttpServletRequest request, ResolvedBffSession session) {
        Collection<SimpleGrantedAuthority> authorities = session.principal().authorities().stream()
                .map(SimpleGrantedAuthority::new)
                .toList();
        UsernamePasswordAuthenticationToken authentication =
                UsernamePasswordAuthenticationToken.authenticated(session.principal(), null, authorities);
        var securityContext = SecurityContextHolder.createEmptyContext();
        securityContext.setAuthentication(authentication);
        SecurityContextHolder.setContext(securityContext);
        request.setAttribute(RESOLVED_SESSION_ATTRIBUTE, session);
    }
}
