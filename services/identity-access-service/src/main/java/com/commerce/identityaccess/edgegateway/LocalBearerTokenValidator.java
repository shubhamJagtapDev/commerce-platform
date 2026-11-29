package com.commerce.identityaccess.edgegateway;

import com.commerce.identityaccess.auth.configs.AuthProperties;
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
import java.util.function.Predicate;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

final class LocalBearerTokenValidator {
    private static final String BEARER_PREFIX = "Bearer ";
    private static final Duration KEYCLOAK_TIMEOUT = Duration.ofSeconds(1);

    private final String sessionCookieName;
    private final String clientId;
    private final Clock clock;
    private final RestClient introspection;
    private final URI introspectionUri;
    private final NimbusJwtDecoder decoder;

    LocalBearerTokenValidator(
            AuthProperties auth, Clock clock, Environment environment, String clientId, String clientSecret) {
        this.sessionCookieName = auth.sessionCookieName();
        this.clientId = clientId;
        this.clock = clock;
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
                .defaultHeaders(headers -> headers.setBasicAuth(clientId, clientSecret))
                .build();
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(auth.privateJwksUri())
                .jwsAlgorithm(SignatureAlgorithm.RS256)
                .restOperations(new RestTemplate(requestFactory))
                .build();
        decoder.setJwtValidator(new JwtIssuerValidator(auth.publicIssuer()));
        this.introspectionUri = introspectionUri;
        this.introspection = introspection;
        this.decoder = decoder;
    }

    /** Selects bearer credentials only when no BFF session cookie is present. */
    boolean selects(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies != null && Arrays.stream(cookies).anyMatch(cookie -> sessionCookieName.equals(cookie.getName()))) {
            return false;
        }
        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        return authorization != null && authorization.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length());
    }

    String token(HttpServletRequest request) {
        List<String> headers = Collections.list(request.getHeaders(HttpHeaders.AUTHORIZATION));
        if (!selects(request) || headers.size() != 1) {
            throw invalidToken();
        }
        return headers.getFirst().substring(BEARER_PREFIX.length());
    }

    static GatewayRequestRejectedException invalidToken() {
        return new GatewayRequestRejectedException(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED");
    }

    Jwt verify(
            String token,
            Predicate<String> fixtureSubject,
            String targetAudience,
            String requiredRole,
            String excludedRole) {
        Jwt jwt;
        try {
            jwt = decoder.decode(token);
            Instant now = clock.instant();
            Instant expiresAt = jwt.getExpiresAt();
            Instant notBefore = jwt.getNotBefore();
            List<String> audience = jwt.getAudience();
            String sid = jwt.getClaimAsString("sid");
            if (expiresAt == null
                    || !expiresAt.isAfter(now)
                    || (notBefore != null && notBefore.isAfter(now))
                    || !fixtureSubject.test(jwt.getSubject())
                    || audience == null
                    || !audience.contains(targetAudience)
                    || !clientId.equals(jwt.getClaimAsString("azp"))
                    || !"Bearer".equals(jwt.getClaimAsString("typ"))
                    || sid == null
                    || sid.isBlank()) {
                throw invalidToken();
            }
            if (!(jwt.getClaims().get("realm_access") instanceof Map<?, ?> realmAccess)
                    || !(realmAccess.get("roles") instanceof List<?> roles)
                    || !roles.contains(requiredRole)
                    || roles.contains(excludedRole)) {
                throw new GatewayRequestRejectedException(HttpStatus.FORBIDDEN, "FORBIDDEN");
            }
        } catch (JwtException | IllegalArgumentException exception) {
            throw invalidToken();
        }
        requireActiveLogin(token);
        return jwt;
    }

    private void requireActiveLogin(String token) {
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
