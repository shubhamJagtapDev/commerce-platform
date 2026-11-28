package com.commerce.identityaccess.edgegateway;

import com.commerce.identityaccess.auth.configs.AuthProperties;
import com.commerce.identityaccess.edgegateway.config.LocalBearerProperties;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import org.jspecify.annotations.Nullable;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
public final class LocalMaintainerBearer {
    private final @Nullable LocalBearerTokenValidator validator;
    private final String fixtureSubject;

    public LocalMaintainerBearer(
            AuthProperties auth, Clock clock, Environment environment, LocalBearerProperties localBearer) {
        fixtureSubject = localBearer.fixtureSubject();
        validator = localBearer.enabled()
                ? new LocalBearerTokenValidator(
                        auth, clock, environment, "identity-access-local-maintainer", localBearer.clientSecret())
                : null;
    }

    /** Selects bearer credentials only when no BFF session cookie is present. */
    public boolean selects(HttpServletRequest request) {
        return validator != null && validator.selects(request);
    }

    public String validatedToken(HttpServletRequest request) {
        if (validator == null) {
            throw LocalBearerTokenValidator.invalidToken();
        }
        String token = validator.token(request);
        validator.verify(token, fixtureSubject::equals, "catalog-api", "CATALOG_MAINTAINER", "CUSTOMER");
        return token;
    }
}
