package com.commerce.catalog.config;

import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
public class SecurityConfiguration {

    @Bean
    SecurityFilterChain applicationSecurity(HttpSecurity http) throws Exception {
        return http.csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(authorize -> authorize
                        // The original request was already authorized. Without this rule a 500 becomes a 403.
                        .dispatcherTypeMatchers(DispatcherType.ERROR)
                        .permitAll()
                        .requestMatchers("/actuator/health/**", "/actuator/info")
                        .permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html")
                        .permitAll()
                        .requestMatchers("/api/*/foundation")
                        .permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/catalog/authorization-probes")
                        .authenticated()
                        .requestMatchers(
                                HttpMethod.GET,
                                "/api/v1/catalog/maintenance/categories",
                                "/api/v1/catalog/maintenance/brands",
                                "/api/v1/catalog/maintenance/products",
                                "/api/v1/catalog/maintenance/products/{productId}")
                        .authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/catalog/maintenance/products")
                        .authenticated()
                        .requestMatchers(HttpMethod.PUT, "/api/v1/catalog/maintenance/products/{productId}/draft")
                        .authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/catalog/maintenance/products/{productId}/publish")
                        .authenticated()
                        .requestMatchers(
                                HttpMethod.POST,
                                "/api/v1/catalog/maintenance/products/{productId}/variants/{variantId}/withdraw")
                        .authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/catalog/maintenance/products/{productId}/discard")
                        .authenticated()
                        .anyRequest()
                        .denyAll())
                .oauth2ResourceServer(resourceServer -> resourceServer
                        .jwt(jwt -> {})
                        .authenticationEntryPoint((request, response, exception) -> {
                            response.setStatus(401);
                            response.setContentType("application/problem+json");
                            response.getWriter()
                                    .write(
                                            "{\"type\":\"urn:commerce:problem:authentication-required\",\"title\":\"Authentication required\",\"status\":401,\"code\":\"AUTHENTICATION_REQUIRED\"}");
                        }))
                .build();
    }
}
