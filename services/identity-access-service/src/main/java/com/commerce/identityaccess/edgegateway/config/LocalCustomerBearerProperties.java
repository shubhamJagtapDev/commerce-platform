package com.commerce.identityaccess.edgegateway.config;

import jakarta.validation.constraints.AssertTrue;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("commerce.local-bearer.customer")
public record LocalCustomerBearerProperties(
        boolean enabled,
        @DefaultValue("") String clientSecret,
        @DefaultValue("") String mockIngressKey,
        @DefaultValue("") String adminUsername,
        @DefaultValue("") String adminPassword,
        @DefaultValue("") String customerPassword,
        @DefaultValue("") String customerBPassword) {
    @AssertTrue(message = "Local customer access requires fixture, client, and ingress credentials")
    public boolean isConfigured() {
        return !enabled
                || !(clientSecret.isBlank()
                        || mockIngressKey.isBlank()
                        || adminUsername.isBlank()
                        || adminPassword.isBlank()
                        || customerPassword.isBlank()
                        || customerBPassword.isBlank());
    }

    @Override
    public String toString() {
        return "LocalCustomerBearerProperties[enabled=" + enabled + "]";
    }
}
