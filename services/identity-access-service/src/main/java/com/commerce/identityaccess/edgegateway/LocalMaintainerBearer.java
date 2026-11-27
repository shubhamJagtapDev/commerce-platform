package com.commerce.identityaccess.edgegateway;

import com.commerce.identityaccess.auth.configs.AuthProperties;
import com.commerce.identityaccess.edgegateway.config.LocalBearerProperties;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

@Component
public final class LocalMaintainerBearer {
    private static final String CLIENT_ID = "identity-access-local-maintainer";
    private static final String BEARER_PREFIX = "Bearer ";
    private static final Duration KEYCLOAK_TIMEOUT = Duration.ofSeconds(1);

    private final String sessionCookieName;
    private final @Nullable Validation validation;

    public LocalMaintainerBearer(
            AuthProperties auth, Clock clock, Environment environment, LocalBearerProperties localBearer) {
        sessionCookieName = auth.sessionCookieName();
        if (!localBearer.enabled()) {
            validation = null;
            return;
        }

        List<String> profiles = Arrays.asList(environment.getActiveProfiles());
        if (!profiles.contains("dev") || !Set.of("dev", "idea").containsAll(profiles)) {
            throw new IllegalStateException("Local bearer access requires development profiles");
        }

        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(KEYCLOAK_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(KEYCLOAK_TIMEOUT);
        URI introspectionUri = URI.create(auth.privateJwksUri()).resolve("token/introspect");
        RestClient introspection = RestClient.builder()
                .requestFactory(requestFactory)
                .defaultHeaders(headers -> headers.setBasicAuth(CLIENT_ID, localBearer.clientSecret()))
                .build();
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(auth.privateJwksUri())
                .jwsAlgorithm(SignatureAlgorithm.RS256)
                .restOperations(new RestTemplate(requestFactory))
                .build();
        decoder.setJwtValidator(new JwtIssuerValidator(auth.publicIssuer()));
        validation = new Validation(decoder, introspection, introspectionUri, localBearer.fixtureSubject(), clock);
    }

    /** Selects bearer credentials only when no BFF session cookie is present. */
    public boolean selects(HttpServletRequest request) {
        if (validation == null) {
            return false;
        }
        Cookie[] cookies = request.getCookies();
        if (cookies != null && Arrays.stream(cookies).anyMatch(cookie -> sessionCookieName.equals(cookie.getName()))) {
            return false;
        }
        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        return authorization != null && authorization.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length());
    }

    public String validatedToken(HttpServletRequest request) {
        Validation configured = validation;
        List<String> headers = Collections.list(request.getHeaders(HttpHeaders.AUTHORIZATION));
        if (configured == null || !selects(request) || headers.size() != 1) {
            throw invalidToken();
        }
        String token = headers.getFirst().substring(BEARER_PREFIX.length());
        configured.verify(token);
        return token;
    }

    private static GatewayRequestRejectedException invalidToken() {
        return new GatewayRequestRejectedException(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED");
    }

    private record Validation(
            NimbusJwtDecoder decoder,
            RestClient introspection,
            URI introspectionUri,
            String fixtureSubject,
            Clock clock) {
        private void verify(String token) {
            try {
                var jwt = decoder.decode(token);
                Instant now = clock.instant();
                Instant expiresAt = jwt.getExpiresAt();
                Instant notBefore = jwt.getNotBefore();
                List<String> audience = jwt.getAudience();
                String sid = jwt.getClaimAsString("sid");
                if (expiresAt == null
                        || !expiresAt.isAfter(now)
                        || (notBefore != null && notBefore.isAfter(now))
                        || !fixtureSubject.equals(jwt.getSubject())
                        || audience == null
                        || !audience.contains("catalog-api")
                        || !CLIENT_ID.equals(jwt.getClaimAsString("azp"))
                        || !"Bearer".equals(jwt.getClaimAsString("typ"))
                        || sid == null
                        || sid.isBlank()) {
                    throw invalidToken();
                }
                if (!(jwt.getClaims().get("realm_access") instanceof Map<?, ?> realmAccess)
                        || !(realmAccess.get("roles") instanceof List<?> roles)
                        || !roles.contains("CATALOG_MAINTAINER")
                        || roles.contains("CUSTOMER")) {
                    throw new GatewayRequestRejectedException(HttpStatus.FORBIDDEN, "FORBIDDEN");
                }
            } catch (JwtException | IllegalArgumentException exception) {
                throw invalidToken();
            }
            var form = new LinkedMultiValueMap<String, String>();
            form.add("token", token);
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
                if (!result.getStatusCode().isSameCodeAs(HttpStatus.OK)
                        || body == null
                        || !(body.get("active") instanceof Boolean active)) {
                    throw new GatewayRequestRejectedException(HttpStatus.SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE");
                }
                if (!active) {
                    throw invalidToken();
                }
            } catch (RestClientException exception) {
                throw new GatewayRequestRejectedException(
                        HttpStatus.SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE", exception);
            }
        }
    }
}
