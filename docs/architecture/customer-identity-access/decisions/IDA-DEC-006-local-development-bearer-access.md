# IDA-DEC-006: Add optional local bearer access through the gateway

> **Status:** Selected by the owner for documentation; implementation has not started.
> **Date:** 2026-11-27
> **Related decisions:** [IDA-DEC-002](IDA-DEC-002-service-boundaries.md), [IDA-DEC-003](IDA-DEC-003-principal-propagation.md), [IDA-DEC-005](IDA-DEC-005-embedded-spring-cloud-gateway.md)
> **Supersedes/superseded by:** None. This proposal records an explicit local exception; it does not change the existing default flow.

## Selected scope

The owner selected one username/password request that returns a Keycloak bearer access token for local development.
A separate local Keycloak client will enable Direct Access Grants. The existing BFF client will keep that grant disabled.

The development mode will require explicit enablement and synthetic users. It will remain disabled by default.
Both modes will use the same protected API URLs through the embedded gateway.
The local fixtures will include two customers and one Catalog maintainer.
Each customer will retain the same Commerce customer account ID through either login mode.
Order ownership will use that account ID, rather than a username, email address, or provider subject.

Local initialization will establish both customer accounts before login.
Identity Access will assign or recover each account ID from the exact issuer and subject binding.
Trusted provisioning will copy that ID to a protected Keycloak user attribute before customer tokens are used.
Keycloak will include `customer_account_id` in customer access tokens for the intended downstream audience.
The initialization must be repeatable without changing existing account IDs or reactivating inactive accounts.

Keycloak remains the credential authority. Identity Access owns customer account binding and account status.
Catalog retains independent token validation and its own active maintainer grant check.
Authenticating a maintainer does not create a Catalog grant or grant customer ownership authority.
The maintainer will not receive a customer account or require a `customer_account_id` claim.
The gateway will relay the maintainer token to Catalog under the existing token and grant model.
The development path still needs gateway bearer support and explicit validation of the new client's authorized-party claim.

## Reason and trade-off

The owner needs one Postman token request while developing business capabilities.
The existing scripted BFF login requires six requests and does not meet this requirement.
Retaining Keycloak avoids a separate development credential store and preserves existing provider subjects.

Direct Access Grants use the resource owner password credentials grant.
[RFC 9700, section 2.4](https://www.rfc-editor.org/rfc/rfc9700.html#section-2.4) prohibits that grant.
The selected local exception must not be represented as an OAuth security best practice or enabled in staging or production.
Existing BFF security requirements remain the default. The local bearer exception also changes the current session-only gateway admission rule.
It requires explicit validation rules for the development client, including its distinct authorized-party claim.

## Branch and environment policy

Both flows will live in the same codebase and can be merged into `main` through the normal feature workflow.
The current branch may be renamed; no separate long-lived authentication branch is required.
Authentication mode will depend on runtime configuration, not the branch name.
The existing OIDC Authorization Code with PKCE BFF flow remains the default in all environments.
Only local development can explicitly enable the additional username/password bearer mode.
Staging and production must use the existing standard login flow and reject attempts to enable the local mode.
Their Keycloak and deployment configuration must exclude the local client, its credentials, synthetic development users, and local initialization stage.
Documentation alone does not enforce this boundary; implementation must include runtime rejection and negative deployment checks.

## Implementation boundary

The local mode must restrict token issuance and gateway admission to the intended synthetic users.
Fixture naming alone is not an access control.
The new client must not allow local password login when the development mode is disabled.
Existing BFF session and browser CSRF controls remain applicable to cookie-authenticated requests.
The development mode must not enable bearer access in staging or production.
Failed standard authentication must never trigger fallback to the local password flow.

After logout completes, the gateway must reject the tokens associated with that login on the next request.
This applies to customer and maintainer logins in both modes.
Waiting for the JWT expiry time does not meet this requirement.
Logout must prevent refresh from restoring access through the terminated login.
The enforcement mechanism and token behavior after account reactivation or a security epoch change remain implementation design work.
This requirement does not promise cancellation of admitted operations or revocation at services outside the protected gateway boundary.

Customer propagation and admitted-operation behavior are recorded in [IDA-DEC-007](IDA-DEC-007-keycloak-customer-account-claim.md).
The combined customer and maintainer flows are described in the [design note](../development-bearer-access-design.md).
No customer-token relay to Catalog is approved by this proposal.
No internal assertion issuer, public-key endpoint, or Order identity contract is implemented by this record.
