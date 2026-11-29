package com.commerce.identityaccess.edgegateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commerce.identityaccess.auth.configs.AuthProperties;
import com.commerce.identityaccess.customeraccount.models.CustomerAccount;
import com.commerce.identityaccess.customeraccount.models.CustomerAccountStatus;
import com.commerce.identityaccess.customeraccount.services.CustomerAccountService;
import com.commerce.identityaccess.edgegateway.config.LocalCustomerBearerProperties;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;

class LocalCustomerFixturesTest {
    private static final String ISSUER = "http://issuer.example/realms/commerce";
    private static final UUID FIRST_SUBJECT = new UUID(0, 1);
    private static final UUID SECOND_SUBJECT = new UUID(0, 2);
    private static final UUID FIRST_ACCOUNT = new UUID(0, 3);
    private static final UUID SECOND_ACCOUNT = new UUID(0, 4);
    private static final String ADMIN = "/admin/realms/commerce";
    private static final String OIDC = "/protocol/openid-connect/";

    @Test
    void retryRecoversBothBindingsAfterTheSecondAttributeWriteFails() throws IOException {
        CustomerAccountService accounts = mock(CustomerAccountService.class);
        when(accounts.establish(ISSUER, FIRST_SUBJECT.toString())).thenReturn(binding(FIRST_ACCOUNT, FIRST_SUBJECT));
        when(accounts.establish(ISSUER, SECOND_SUBJECT.toString())).thenReturn(binding(SECOND_ACCOUNT, SECOND_SUBJECT));
        LocalCustomerAccess admission = mock(LocalCustomerAccess.class);
        AtomicBoolean clientEnabled = new AtomicBoolean();
        AtomicBoolean failSynchronization = new AtomicBoolean(true);
        AtomicReference<String> firstAttribute = new AtomicReference<>();
        AtomicReference<String> secondAttribute = new AtomicReference<>();
        HttpServer provider = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        provider.createContext(
                "/realms/master" + OIDC + "token",
                exchange -> respond(exchange, 200, "{\"access_token\":\"admin-token\"}"));
        provider.createContext("/realms/commerce" + OIDC + "token", exchange -> {
            String request = body(exchange);
            String customer = request.contains("username=synthetic-customer-b") ? "second" : "first";
            respond(
                    exchange,
                    clientEnabled.get() ? 200 : 401,
                    "{\"access_token\":\"%s-token\",\"refresh_token\":\"%s-refresh\"}".formatted(customer, customer));
        });
        provider.createContext("/realms/commerce" + OIDC + "logout", exchange -> respond(exchange, 204, ""));
        provider.createContext(
                ADMIN + "/clients",
                exchange -> respond(
                        exchange,
                        200,
                        "[{\"clientId\":\"identity-access-local-customer\",\"id\":\"00000000-0000-0000-0000-000000000005\"}]"));
        provider.createContext(ADMIN + "/clients/", exchange -> {
            clientEnabled.set(body(exchange).contains("\"enabled\":true"));
            respond(exchange, 204, "");
        });
        provider.createContext(ADMIN + "/users/profile", exchange -> respond(exchange, 200, "{\"attributes\":[]}"));
        provider.createContext(ADMIN + "/users", exchange -> {
            boolean second = exchange.getRequestURI().getQuery().contains("username=synthetic-customer-b");
            respond(
                    exchange,
                    200,
                    second ? user("synthetic-customer-b", SECOND_SUBJECT) : user("synthetic-customer", FIRST_SUBJECT));
        });
        provider.createContext(ADMIN + "/users/", exchange -> {
            boolean second = exchange.getRequestURI().getPath().endsWith(SECOND_SUBJECT.toString());
            if ("GET".equals(exchange.getRequestMethod())) {
                respond(
                        exchange,
                        200,
                        "{\"email\":\"fixture@example.test\",\"firstName\":\"Local\",\"lastName\":\"Fixture\"}");
            } else if (second && failSynchronization.get()) {
                respond(exchange, 503, "{}");
            } else {
                (second ? secondAttribute : firstAttribute).set(body(exchange));
                respond(exchange, 204, "");
            }
        });
        provider.start();
        try {
            AuthProperties auth = mock(AuthProperties.class);
            when(auth.publicIssuer()).thenReturn(ISSUER);
            when(auth.privateJwksUri())
                    .thenReturn("http://127.0.0.1:" + provider.getAddress().getPort() + "/certs");
            var properties = new LocalCustomerBearerProperties(
                    true,
                    "client-fixture",
                    "ingress-fixture",
                    "admin",
                    "admin-fixture",
                    "first-fixture",
                    "second-fixture");
            var initializer = new LocalCustomerFixtures(accounts, admission, auth, properties);

            initializer.run(new DefaultApplicationArguments());

            assertThat(firstAttribute.get()).contains(FIRST_ACCOUNT.toString());
            assertThat(secondAttribute.get()).isNull();
            assertThat(clientEnabled.get()).isFalse();
            verify(admission, never())
                    .completeInitialization(Set.of(FIRST_SUBJECT.toString(), SECOND_SUBJECT.toString()));

            failSynchronization.set(false);
            initializer.run(new DefaultApplicationArguments());

            assertThat(firstAttribute.get()).contains(FIRST_ACCOUNT.toString());
            assertThat(secondAttribute.get()).contains(SECOND_ACCOUNT.toString());
            assertThat(clientEnabled.get()).isTrue();
            verify(accounts, times(2)).establish(ISSUER, FIRST_SUBJECT.toString());
            verify(accounts, times(2)).establish(ISSUER, SECOND_SUBJECT.toString());
            verify(admission).verifyFixtureToken("first-token", FIRST_SUBJECT.toString(), FIRST_ACCOUNT);
            verify(admission).verifyFixtureToken("second-token", SECOND_SUBJECT.toString(), SECOND_ACCOUNT);
            verify(admission).completeInitialization(Set.of(FIRST_SUBJECT.toString(), SECOND_SUBJECT.toString()));
        } finally {
            provider.stop(0);
        }
    }

    private static CustomerAccount binding(UUID accountId, UUID subject) {
        return new CustomerAccount(
                accountId,
                ISSUER,
                subject.toString(),
                CustomerAccountStatus.ACTIVE,
                0,
                0,
                Instant.EPOCH,
                Instant.EPOCH);
    }

    private static String user(String username, UUID subject) {
        return "[{\"id\":\"%s\",\"username\":\"%s\"}]".formatted(subject, username);
    }

    private static String body(HttpExchange exchange) throws IOException {
        return new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }

    private static void respond(HttpExchange exchange, int status, String payload) throws IOException {
        try (exchange) {
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }
}
