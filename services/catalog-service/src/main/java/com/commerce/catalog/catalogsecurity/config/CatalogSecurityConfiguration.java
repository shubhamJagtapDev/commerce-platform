package com.commerce.catalog.catalogsecurity.config;

import java.time.Clock;
import java.util.List;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({CatalogSecurityProperties.class, LocalBearerProperties.class})
@EnableScheduling
public class CatalogSecurityConfiguration {
    @Bean
    Clock catalogClock() {
        return Clock.systemUTC();
    }

    @Bean
    JwtDecoder catalogJwtDecoder(CatalogSecurityProperties properties, LocalMaintainerSession localMaintainerSession) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(properties.jwkSetUri())
                .jwsAlgorithm(SignatureAlgorithm.RS256)
                .build();
        OAuth2TokenValidator<Jwt> issuerAndTime = JwtValidators.createDefaultWithIssuer(properties.issuer());
        OAuth2TokenValidator<Jwt> catalogClaims = token -> hasCatalogClaims(token, properties, localMaintainerSession)
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(
                        new OAuth2Error("invalid_token", "The token is not intended for Catalog", null));
        // Do not make an authority call for a token with an invalid issuer or timestamp.
        decoder.setJwtValidator(token -> {
            OAuth2TokenValidatorResult result = issuerAndTime.validate(token);
            return result.hasErrors() ? result : catalogClaims.validate(token);
        });
        return decoder;
    }

    private boolean hasCatalogClaims(
            Jwt token, CatalogSecurityProperties properties, LocalMaintainerSession localMaintainerSession) {
        List<String> audience = token.getAudience();
        return token.getIssuer() != null
                && token.getSubject() != null
                && !token.getSubject().isBlank()
                && audience != null
                && audience.contains(properties.audience())
                && (LocalMaintainerSession.CLIENT_ID.equals(token.getClaimAsString("azp"))
                        ? localMaintainerSession.isActive(token)
                        : properties.authorizedParty().equals(token.getClaimAsString("azp")));
    }
}
