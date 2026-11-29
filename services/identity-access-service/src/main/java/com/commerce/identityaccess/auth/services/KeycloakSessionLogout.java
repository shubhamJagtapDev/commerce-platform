package com.commerce.identityaccess.auth.services;

import com.commerce.identityaccess.auth.exceptions.BffLogoutUnavailableException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
final class KeycloakSessionLogout {
    private static final Duration TIMEOUT = Duration.ofSeconds(1);

    private final URI logoutUri;
    private final RestClient keycloak;

    KeycloakSessionLogout(ClientRegistrationRepository registrations) {
        var registration = Objects.requireNonNull(registrations.findByRegistrationId("keycloak"));
        logoutUri = URI.create(registration.getProviderDetails().getTokenUri()).resolve("logout");
        var requests = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build());
        requests.setReadTimeout(TIMEOUT);
        keycloak = RestClient.builder()
                .requestFactory(requests)
                .defaultHeaders(
                        headers -> headers.setBasicAuth(registration.getClientId(), registration.getClientSecret()))
                .build();
    }

    void endLogin(String refreshToken) {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("refresh_token", refreshToken);
        try {
            var status = keycloak.post()
                    .uri(logoutUri)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .toBodilessEntity()
                    .getStatusCode();
            if (!status.isSameCodeAs(HttpStatus.NO_CONTENT)) {
                throw new BffLogoutUnavailableException();
            }
        } catch (RestClientException exception) {
            throw new BffLogoutUnavailableException(exception);
        }
    }
}
