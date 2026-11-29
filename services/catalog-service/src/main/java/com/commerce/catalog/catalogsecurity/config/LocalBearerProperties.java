package com.commerce.catalog.catalogsecurity.config;

import jakarta.validation.constraints.AssertTrue;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("commerce.local-bearer")
public record LocalBearerProperties(
        boolean enabled, @DefaultValue("") String clientSecret) {
    @AssertTrue(message = "Local bearer access requires client credentials")
    public boolean isConfigured() {
        return !enabled || !clientSecret.isBlank();
    }
}
