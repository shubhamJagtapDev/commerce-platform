package com.commerce.identityaccess.edgegateway;

import com.commerce.identityaccess.auth.configs.AuthProperties;
import com.commerce.identityaccess.customeraccount.services.CustomerAccountService;
import com.commerce.identityaccess.edgegateway.config.LocalCustomerBearerProperties;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;

@Component
@ConditionalOnProperty(name = "commerce.local-bearer.customer.enabled", havingValue = "true")
final class LocalCustomerFixtures implements ApplicationRunner {
    private static final Logger LOGGER = LoggerFactory.getLogger(LocalCustomerFixtures.class);
    private static final String ACCOUNT_CLAIM = "customer_account_id";
    private static final String ADMIN_REALM = "/admin/realms/commerce";
    private static final ParameterizedTypeReference<Map<String, Object>> OBJECT = new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<List<Map<String, Object>>> OBJECTS =
            new ParameterizedTypeReference<>() {};

    private final CustomerAccountService accounts;
    private final LocalCustomerAccess access;
    private final String issuer;
    private final RestClient keycloak;
    private final String adminUsername;
    private final String adminPassword;
    private final String clientSecret;
    private final List<Credentials> fixtureCredentials;

    LocalCustomerFixtures(
            CustomerAccountService accounts,
            LocalCustomerAccess access,
            AuthProperties auth,
            LocalCustomerBearerProperties properties) {
        this.accounts = accounts;
        this.access = access;
        issuer = auth.publicIssuer();
        adminUsername = properties.adminUsername();
        adminPassword = properties.adminPassword();
        clientSecret = properties.clientSecret();
        fixtureCredentials = List.of(
                new Credentials("synthetic-customer", properties.customerPassword()),
                new Credentials("synthetic-customer-b", properties.customerBPassword()));
        var timeout = Duration.ofSeconds(3);
        var requests = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build());
        requests.setReadTimeout(timeout);
        keycloak = RestClient.builder()
                .baseUrl(URI.create(auth.privateJwksUri()).resolve("/").toString())
                .requestFactory(requests)
                .build();
    }

    @Override
    public void run(ApplicationArguments arguments) {
        access.beginInitialization();
        try {
            initialize();
        } catch (RuntimeException exception) {
            // Provider responses and request parameters can contain credentials.
            LOGGER.warn("Local customer initialization did not complete. Customer admission is unavailable.");
        }
    }

    private void initialize() {
        var adminLogin = token("master", "admin-cli", null, adminUsername, adminPassword);
        RestClient admin = keycloak.mutate()
                .defaultHeaders(headers -> headers.setBearerAuth(requiredString(adminLogin, "access_token")))
                .build();
        String clientPath = ADMIN_REALM + "/clients/"
                + exactId(
                        admin.get()
                                .uri(ADMIN_REALM + "/clients?clientId={id}", LocalCustomerAccess.CLIENT_ID)
                                .retrieve()
                                .body(OBJECTS),
                        "clientId",
                        LocalCustomerAccess.CLIENT_ID);
        put(admin, clientPath, Map.of("enabled", false));

        protectAccountAttribute(admin);
        List<Fixture> fixtures = fixtureCredentials.stream()
                .map(credentials -> synchronize(admin, credentials))
                .toList();
        Set<String> subjects =
                Set.of(fixtures.getFirst().subject(), fixtures.getLast().subject());
        put(admin, clientPath, Map.of("enabled", true));
        try {
            fixtures.forEach(this::verifyLogin);
            access.completeInitialization(subjects);
        } catch (RuntimeException exception) {
            put(admin, clientPath, Map.of("enabled", false));
            throw exception;
        }
    }

    private Fixture synchronize(RestClient admin, Credentials credentials) {
        String username = credentials.username();
        String subject = exactId(
                admin.get()
                        .uri(ADMIN_REALM + "/users?username={username}&exact=true", username)
                        .retrieve()
                        .body(OBJECTS),
                "username",
                username);
        UUID accountId = accounts.establish(issuer, subject).accountId();
        String userPath = ADMIN_REALM + "/users/" + subject;
        Map<String, Object> user = admin.get().uri(userPath).retrieve().body(OBJECT);
        if (user == null) {
            throw new IllegalStateException("Local customer fixture is missing");
        }
        Map<String, Object> updated = new LinkedHashMap<>();
        if (user.get("attributes") instanceof Map<?, ?> attributes) {
            attributes.forEach((name, value) -> updated.put((String) name, value));
        }
        updated.put(ACCOUNT_CLAIM, List.of(accountId.toString()));
        put(
                admin,
                userPath,
                Map.of(
                        "username", username,
                        "email", requiredString(user, "email"),
                        "firstName", requiredString(user, "firstName"),
                        "lastName", requiredString(user, "lastName"),
                        "attributes", updated));
        return new Fixture(credentials, subject, accountId);
    }

    private void protectAccountAttribute(RestClient admin) {
        String path = ADMIN_REALM + "/users/profile";
        Map<String, Object> current = admin.get().uri(path).retrieve().body(OBJECT);
        if (current == null || !(current.get("attributes") instanceof List<?> attributes)) {
            throw new IllegalStateException("Keycloak user profile configuration is missing");
        }
        List<Object> protectedAttributes = new ArrayList<>(attributes.size() + 1);
        for (Object attribute : attributes) {
            if (attribute instanceof Map<?, ?> definition && !ACCOUNT_CLAIM.equals(definition.get("name"))) {
                protectedAttributes.add(definition);
            }
        }
        protectedAttributes.add(Map.of(
                "name",
                ACCOUNT_CLAIM,
                "multivalued",
                false,
                "permissions",
                Map.of("view", List.of("admin"), "edit", List.of("admin"))));
        Map<String, Object> profile = new LinkedHashMap<>(current);
        profile.put("attributes", protectedAttributes);
        put(admin, path, profile);
    }

    private void verifyLogin(Fixture fixture) {
        var login = token(
                "commerce",
                LocalCustomerAccess.CLIENT_ID,
                clientSecret,
                fixture.credentials().username(),
                fixture.credentials().password());
        String refreshToken = requiredString(login, "refresh_token");
        try {
            access.verifyFixtureToken(requiredString(login, "access_token"), fixture.subject(), fixture.accountId());
        } finally {
            var logout = new LinkedMultiValueMap<String, String>();
            logout.add("refresh_token", refreshToken);
            keycloak.post()
                    .uri("/realms/commerce/protocol/openid-connect/logout")
                    .headers(headers -> headers.setBasicAuth(LocalCustomerAccess.CLIENT_ID, clientSecret))
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(logout)
                    .retrieve()
                    .toBodilessEntity();
        }
    }

    private @Nullable Map<String, Object> token(
            String realm, String client, @Nullable String secret, String username, String password) {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("grant_type", "password");
        form.add("client_id", client);
        form.add("username", username);
        form.add("password", password);
        if (secret != null) {
            form.add("client_secret", secret);
        }
        return keycloak.post()
                .uri("/realms/{realm}/protocol/openid-connect/token", realm)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(OBJECT);
    }

    private static String exactId(@Nullable List<Map<String, Object>> matches, String field, String expected) {
        if (matches == null
                || matches.size() != 1
                || !expected.equals(matches.getFirst().get(field))) {
            throw new IllegalStateException("Local Keycloak fixture could not be resolved");
        }
        return UUID.fromString(requiredString(matches.getFirst(), "id")).toString();
    }

    private static String requiredString(@Nullable Map<String, Object> response, String name) {
        if (response != null && response.get(name) instanceof String value && !value.isBlank()) {
            return value;
        }
        throw new IllegalStateException("Keycloak fixture response was incomplete");
    }

    private static void put(RestClient admin, String path, Map<String, ?> body) {
        admin.put()
                .uri(path)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .toBodilessEntity();
    }

    private record Credentials(String username, String password) {}

    private record Fixture(Credentials credentials, String subject, UUID accountId) {}
}
