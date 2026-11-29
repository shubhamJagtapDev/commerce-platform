package com.commerce.identityaccess.edgegateway;

import com.commerce.identityaccess.auth.configs.AuthProperties;
import com.commerce.identityaccess.auth.filters.BffSessionAuthenticationFilter;
import com.commerce.identityaccess.auth.models.PrincipalKind;
import com.commerce.identityaccess.auth.models.ResolvedBffSession;
import com.commerce.identityaccess.auth.services.BffSessionService;
import com.commerce.identityaccess.customeraccount.services.CustomerAccountService;
import com.commerce.identityaccess.edgegateway.config.LocalBearerProperties;
import com.commerce.identityaccess.edgegateway.config.LocalCustomerBearerProperties;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

@Component
@ConditionalOnProperty(name = "commerce.local-bearer.customer.enabled", havingValue = "true")
public final class LocalCustomerAccess {
    static final String CLIENT_ID = "identity-access-local-customer";
    private static final String AUDIENCE = "local-customer-mock";
    private final LocalBearerTokenValidator bearerValidator;
    private final LocalBearerTokenValidator bffValidator;
    private final BffSessionService sessions;
    private final CustomerAccountService accounts;
    private final String issuer;
    private volatile @Nullable Set<String> readySubjects;

    public LocalCustomerAccess(
            AuthProperties auth,
            Clock clock,
            Environment environment,
            LocalBearerProperties localBearer,
            CustomerAccountService accounts,
            LocalCustomerBearerProperties properties,
            BffSessionService sessions,
            ClientRegistrationRepository registrations) {
        if (!localBearer.enabled()) {
            throw new IllegalStateException("Customer fixtures require explicit local bearer enablement");
        }
        this.accounts = accounts;
        this.sessions = sessions;
        issuer = auth.publicIssuer();
        bearerValidator = new LocalBearerTokenValidator(auth, clock, environment, CLIENT_ID, properties.clientSecret());
        var bff = Objects.requireNonNull(registrations.findByRegistrationId("keycloak"));
        bffValidator =
                new LocalBearerTokenValidator(auth, clock, environment, bff.getClientId(), bff.getClientSecret());
    }

    String admittedToken(HttpServletRequest request) {
        Object resolved = request.getAttribute(BffSessionAuthenticationFilter.RESOLVED_SESSION_ATTRIBUTE);
        Set<String> subjects = readySubjects;
        if (subjects == null) {
            throw new GatewayRequestRejectedException(HttpStatus.SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE");
        }
        if (resolved instanceof ResolvedBffSession session) {
            var principal = session.principal();
            if (principal.kind() != PrincipalKind.CUSTOMER) {
                throw new GatewayRequestRejectedException(HttpStatus.FORBIDDEN, "FORBIDDEN");
            }
            String token = sessions.resolveCustomerAccessToken(principal);
            Jwt jwt =
                    bffValidator.verify(token, principal.subject()::equals, AUDIENCE, "CUSTOMER", "CATALOG_MAINTAINER");
            UUID accountId = accountClaim(jwt);
            if (!subjects.contains(principal.subject()) || !accountId.equals(principal.accountId())) {
                throw LocalBearerTokenValidator.invalidToken();
            }
            requireActiveBinding(accountId, jwt.getSubject());
            return token;
        }
        String token = bearerValidator.token(request);
        Jwt jwt = bearerValidator.verify(
                token,
                subject -> subject != null && subjects.contains(subject),
                AUDIENCE,
                "CUSTOMER",
                "CATALOG_MAINTAINER");
        requireActiveBinding(accountClaim(jwt), jwt.getSubject());
        return token;
    }

    private void requireActiveBinding(UUID accountId, @Nullable String subject) {
        try {
            if (subject == null || !accounts.isActiveBinding(accountId, issuer, subject)) {
                throw LocalBearerTokenValidator.invalidToken();
            }
        } catch (DataAccessException | TransactionException exception) {
            throw new GatewayRequestRejectedException(
                    HttpStatus.SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE", exception);
        }
    }

    void verifyFixtureToken(String token, String subject, UUID accountId) {
        Jwt jwt = bearerValidator.verify(token, subject::equals, AUDIENCE, "CUSTOMER", "CATALOG_MAINTAINER");
        if (!accountId.equals(accountClaim(jwt))) {
            throw new IllegalStateException("Local customer token does not match its account binding");
        }
    }

    void beginInitialization() {
        readySubjects = null;
    }

    void completeInitialization(Set<String> subjects) {
        readySubjects = Set.copyOf(subjects);
    }

    private static UUID accountClaim(Jwt jwt) {
        if (jwt.getClaims().get("customer_account_id") instanceof String claim) {
            try {
                UUID id = UUID.fromString(claim);
                if (id.toString().equals(claim)) {
                    return id;
                }
            } catch (IllegalArgumentException exception) {
                throw LocalBearerTokenValidator.invalidToken();
            }
        }
        throw LocalBearerTokenValidator.invalidToken();
    }
}
