package com.commerce.catalog.catalogsecurity.config;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
final class LocalMaintainerSession {
    private static final Logger LOGGER = LoggerFactory.getLogger(LocalMaintainerSession.class);
    static final String CLIENT_ID = "identity-access-local-maintainer";
    private static final Duration KEYCLOAK_TIMEOUT = Duration.ofSeconds(1);

    private final @Nullable Validation validation;

    LocalMaintainerSession(
            CatalogSecurityProperties properties,
            Clock clock,
            Environment environment,
            LocalBearerProperties localBearer) {
        if (!localBearer.enabled()) {
            validation = null;
            return;
        }

        List<String> profiles = Arrays.asList(environment.getActiveProfiles());
        if (!profiles.contains("dev") || !Set.of("dev", "idea").containsAll(profiles)) {
            throw new IllegalStateException("Local bearer access requires development profiles");
        }
        String fixtureSubject = properties.fixtureSubject();
        if (fixtureSubject == null || fixtureSubject.isBlank()) {
            throw new IllegalStateException("Local bearer access requires the synthetic fixture");
        }

        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(KEYCLOAK_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(KEYCLOAK_TIMEOUT);
        RestClient introspection = RestClient.builder()
                .requestFactory(requestFactory)
                .defaultHeaders(headers -> headers.setBasicAuth(CLIENT_ID, localBearer.clientSecret()))
                .build();
        URI introspectionUri = URI.create(properties.jwkSetUri()).resolve("token/introspect");
        validation = new Validation(introspection, introspectionUri, fixtureSubject, clock);
    }

    boolean isActive(Jwt token) {
        Validation configured = validation;
        return configured != null && configured.isActive(token);
    }

    private record Validation(RestClient introspection, URI introspectionUri, String fixtureSubject, Clock clock) {
        private boolean isActive(Jwt token) {
            Instant now = clock.instant();
            Instant expiresAt = token.getExpiresAt();
            Instant notBefore = token.getNotBefore();
            String sid = token.getClaimAsString("sid");
            if (!CLIENT_ID.equals(token.getClaimAsString("azp"))
                    || !fixtureSubject.equals(token.getSubject())
                    || !"Bearer".equals(token.getClaimAsString("typ"))
                    || expiresAt == null
                    || !expiresAt.isAfter(now)
                    || (notBefore != null && notBefore.isAfter(now))
                    || sid == null
                    || sid.isBlank()
                    || !(token.getClaims().get("realm_access") instanceof Map<?, ?> realmAccess)
                    || !(realmAccess.get("roles") instanceof List<?> roles)
                    || !roles.contains("CATALOG_MAINTAINER")
                    || roles.contains("CUSTOMER")) {
                return false;
            }
            var form = new LinkedMultiValueMap<String, String>();
            form.add("token", token.getTokenValue());
            form.add("token_type_hint", "access_token");
            try {
                var result = introspection
                        .post()
                        .uri(introspectionUri)
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .body(form)
                        .retrieve()
                        .toEntity(new ParameterizedTypeReference<Map<String, Object>>() {});
                Map<String, Object> body = result.getBody();
                if (result.getStatusCode().isSameCodeAs(HttpStatus.OK)
                        && body != null
                        && body.get("active") instanceof Boolean active) {
                    return active;
                }
                LOGGER.warn("Local maintainer session validation received an invalid dependency response");
            } catch (RestClientException exception) {
                LOGGER.warn("Local maintainer session validation dependency unavailable");
            }
            return false;
        }
    }
}
