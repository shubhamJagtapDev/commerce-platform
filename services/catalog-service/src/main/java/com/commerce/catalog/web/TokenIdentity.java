package com.commerce.catalog.web;

import java.util.Objects;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/** The identity claims that the token validator already requires. */
final class TokenIdentity {
    private TokenIdentity() {}

    static String issuer(JwtAuthenticationToken authentication) {
        return Objects.requireNonNull(authentication.getToken().getIssuer()).toString();
    }

    static String subject(JwtAuthenticationToken authentication) {
        return Objects.requireNonNull(authentication.getToken().getSubject());
    }
}
