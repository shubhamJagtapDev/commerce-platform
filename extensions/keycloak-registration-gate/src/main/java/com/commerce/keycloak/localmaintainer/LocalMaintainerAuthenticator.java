package com.commerce.keycloak.localmaintainer;

import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.Map;
import org.keycloak.Config;
import org.keycloak.authentication.AuthenticationFlowContext;
import org.keycloak.authentication.AuthenticationFlowError;
import org.keycloak.authentication.Authenticator;
import org.keycloak.authentication.AuthenticatorFactory;
import org.keycloak.models.AuthenticationExecutionModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RoleModel;
import org.keycloak.models.UserModel;
import org.keycloak.provider.ProviderConfigProperty;

public final class LocalMaintainerAuthenticator implements Authenticator, AuthenticatorFactory {
    private boolean enabled;

    @Override
    public void authenticate(AuthenticationFlowContext context) {
        UserModel user = context.getUser();
        RealmModel realm = context.getRealm();
        RoleModel maintainer = realm.getRole("CATALOG_MAINTAINER");
        RoleModel customer = realm.getRole("CUSTOMER");
        String client = context.getAuthenticationSession().getClient().getClientId();
        if (enabled
                && user != null
                && maintainer != null
                && customer != null
                && allowed(user, client, maintainer, customer)) {
            context.success();
            return;
        }
        Response denial = Response.status(Response.Status.BAD_REQUEST)
                .type(MediaType.APPLICATION_JSON_TYPE)
                .entity(Map.of("error", "invalid_grant", "error_description", "Invalid login"))
                .build();
        context.failure(AuthenticationFlowError.INVALID_CREDENTIALS, denial);
    }

    private static boolean allowed(UserModel user, String client, RoleModel maintainer, RoleModel customer) {
        return switch (client) {
            case "identity-access-local-maintainer" ->
                "synthetic-maintainer".equals(user.getUsername())
                        && user.hasRole(maintainer)
                        && !user.hasRole(customer);
            case "identity-access-local-customer" ->
                ("synthetic-customer".equals(user.getUsername()) || "synthetic-customer-b".equals(user.getUsername()))
                        && user.hasRole(customer)
                        && !user.hasRole(maintainer)
                        && user.getAttributeStream("customer_account_id").count() == 1;
            default -> false;
        };
    }

    @Override
    public void action(AuthenticationFlowContext context) {
        authenticate(context);
    }

    @Override
    public boolean requiresUser() {
        return true;
    }

    @Override
    public boolean configuredFor(KeycloakSession session, RealmModel realm, UserModel user) {
        return true;
    }

    @Override
    public void setRequiredActions(KeycloakSession session, RealmModel realm, UserModel user) {}

    @Override
    public Authenticator create(KeycloakSession session) {
        return this;
    }

    @Override
    public String getId() {
        return "commerce-local-maintainer";
    }

    @Override
    public String getDisplayType() {
        return "Commerce local synthetic users";
    }

    @Override
    public String getReferenceCategory() {
        return getId();
    }

    @Override
    public String getHelpText() {
        return "Restricts local direct grants to the synthetic users for each client.";
    }

    @Override
    public AuthenticationExecutionModel.Requirement[] getRequirementChoices() {
        return new AuthenticationExecutionModel.Requirement[] {AuthenticationExecutionModel.Requirement.REQUIRED};
    }

    @Override
    public boolean isConfigurable() {
        return false;
    }

    @Override
    public boolean isUserSetupAllowed() {
        return false;
    }

    @Override
    public List<ProviderConfigProperty> getConfigProperties() {
        return List.of();
    }

    @Override
    public void init(Config.Scope config) {
        enabled = "true".equals(System.getenv("COMMERCE_LOCAL_BEARER_ENABLED"));
    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {}

    @Override
    public void close() {}
}
