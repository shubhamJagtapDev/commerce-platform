package com.commerce.identityaccess.edgegateway;

import com.commerce.identityaccess.auth.configs.AuthProperties;
import com.commerce.identityaccess.customeraccount.services.CustomerAccountService;
import com.commerce.identityaccess.edgegateway.config.LocalBearerProperties;
import com.commerce.identityaccess.edgegateway.config.LocalCustomerBearerProperties;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

@Component
@ConditionalOnProperty(name = "commerce.local-bearer.customer.enabled", havingValue = "true")
public final class LocalCustomerAccess {
    static final String CLIENT_ID = "identity-access-local-customer";
    private static final String AUDIENCE = "local-customer-mock";
    private final LocalBearerTokenValidator validator;
    private final CustomerAccountService accounts;
    private final String issuer;
    private volatile @Nullable Set<String> readySubjects;

    public LocalCustomerAccess(
            AuthProperties auth,
            Clock clock,
            Environment environment,
            LocalBearerProperties localBearer,
            CustomerAccountService accounts,
            LocalCustomerBearerProperties properties) {
        if (!localBearer.enabled()) {
            throw new IllegalStateException("Customer fixtures require explicit local bearer enablement");
        }
        this.accounts = accounts;
        issuer = auth.publicIssuer();
        validator = new LocalBearerTokenValidator(auth, clock, environment, CLIENT_ID, properties.clientSecret());
    }

    String admittedToken(HttpServletRequest request) {
        String token = validator.token(request);
        Set<String> subjects = readySubjects;
        if (subjects == null) {
            throw new GatewayRequestRejectedException(HttpStatus.SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE");
        }
        Jwt jwt = validator.verify(
                token,
                subject -> subject != null && subjects.contains(subject),
                AUDIENCE,
                "CUSTOMER",
                "CATALOG_MAINTAINER");
        UUID accountId = accountClaim(jwt);
        String subject = jwt.getSubject();
        try {
            if (subject == null || !accounts.isActiveBinding(accountId, issuer, subject)) {
                throw LocalBearerTokenValidator.invalidToken();
            }
        } catch (DataAccessException | TransactionException exception) {
            throw new GatewayRequestRejectedException(
                    HttpStatus.SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE", exception);
        }
        return token;
    }

    void verifyFixtureToken(String token, String subject, UUID accountId) {
        Jwt jwt = validator.verify(token, subject::equals, AUDIENCE, "CUSTOMER", "CATALOG_MAINTAINER");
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
