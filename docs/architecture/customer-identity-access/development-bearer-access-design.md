# Local development authentication and downstream identity

> **Status:** Owner-selected design; documentation only. No implementation or runtime configuration has changed.
> **Date:** 2026-11-27
> **Decisions:** [IDA-DEC-006](decisions/IDA-DEC-006-local-development-bearer-access.md), [IDA-DEC-007](decisions/IDA-DEC-007-keycloak-customer-account-claim.md)

## Purpose and scope

Local development needs one username/password request that returns a Keycloak access token for Postman.
The existing Authorization Code with PKCE and OIDC BFF flow remains the default.
The local bearer path will require explicit enablement and a separate Keycloak client.
Both paths will use the same protected gateway API URLs and service-owned authorization rules.
No branch switch will be required to select the local login mode.
The feature can be developed on a temporary branch and merged into `main` through the normal review workflow.
Separate long-lived branches for the two authentication flows are not required.
This document does not implement an Order service.

Direct Access Grants are an explicit local exception to the current OAuth security guidance.
They must remain disabled on `identity-access-bff` and unavailable in staging and production.
The new client and gateway path must enforce the intended synthetic-user restriction.
Client names, fixture usernames, or a `dev` profile alone do not enforce that restriction.
See IDA-DEC-006 for the selected boundary.

## Branch and deployment policy

The same application code will support both login modes.
Runtime configuration will select local development access; the Git branch name will not select authentication behavior.
The current branch can be renamed as part of the normal feature workflow.
Merging the feature into `main` must not enable the local mode in a deployed environment.

| Environment | Default login | Local username/password bearer mode |
| --- | --- | --- |
| Local development | Existing OIDC Authorization Code with PKCE through the BFF | Available only through explicit local enablement |
| Staging | Existing OIDC Authorization Code with PKCE through the BFF | Prohibited |
| Production | Existing OIDC Authorization Code with PKCE through the BFF | Prohibited |

Documentation must state this restriction, and runtime controls must enforce it.
Staging and production startup must reject configuration that enables the local mode.
Their Keycloak configuration must not provision the local password-grant client, its credentials, or synthetic development users.
The local account initialization stage must not run in staging or production.
The BFF client must retain Direct Access Grants disabled in every environment.
Omitting the local mode setting must preserve the existing BFF login behavior.
Missing configuration or a failed BFF login must never select the local mode as a fallback.
Shared business authorization rules and downstream identity contracts remain independent of the selected login mode.

## Ownership and authentication context

| Owner | Responsibility |
| --- | --- |
| Keycloak | Password verification, provider identity, access-token issuance, token signatures |
| Identity Access | Customer account ID, exact issuer and subject binding, current account status, BFF sessions |
| Gateway | Credential validation, route admission, active customer check, header sanitation, approved token relay |
| Orders | Independent token validation, order ownership, operation permissions, local transactions |
| Catalog | Independent token validation, active maintainer grant, protected Catalog commands |

The application customer account ID remains distinct from the Keycloak subject.
Keycloak will hold a protected copy of the account ID for token issuance.
That copy does not transfer account ownership or status authority to Keycloak.
HTTP adapters will translate validated tokens or sessions into the service's authentication context.
Business use cases must not parse JWTs or depend on the selected login flow.
Services must not share domain classes, repositories, migrations, or database access.

## Customer request flow

```mermaid
sequenceDiagram
    participant P as Postman
    participant K as Keycloak
    participant G as Identity Access gateway
    participant A as Identity Access account module
    participant O as Orders (future service)
    P->>K: Username/password, local client
    K-->>P: Signed access token with customer_account_id
    P->>G: Gateway API request with bearer token
    G->>G: Validate token and customer actor
    G->>A: Check exact account ID, issuer, subject, active status
    A-->>G: Active account binding
    G->>O: Relay validated customer access token
    O->>O: Validate token and customer account claim
    O->>O: Check operation permissions and order ownership
    O-->>G: API result
    G-->>P: API result
```

The BFF path will resolve its existing session and obtain the server-held customer access token.
It will then use the same account check and downstream claim contract for provisioned customers.
The browser will receive only the opaque session cookie.
Cookie-authenticated requests retain their CSRF and origin controls.

The gateway must validate the account claim against the authoritative binding before forwarding the request.
Orders must validate the token signature, allowed algorithm, issuer, subject, audience, authorized party, and time constraints.
Orders must also require the customer actor and one valid `customer_account_id` value.
Its audience must identify Orders; a Catalog audience alone does not authorize an Order request.
The new development client has a different `azp` from `identity-access-bff` and needs an explicit local validation rule.
Caller-supplied account fields and identity headers cannot override the token claim.

Orders will derive ownership from the signed account claim without another Identity Access request.
It must restrict ownership queries using that ID and apply its own operation permissions.
The gateway must not relay customer tokens to Catalog.
Protected Order ingress must prevent callers from bypassing the gateway's current account check.

## Pre-login initialization

Initialization will prepare two synthetic customers and one Catalog maintainer.
Existing negative-test fixtures may remain where current verification requires them.

1. Provision the Keycloak fixture identities and their distinct actor roles.
2. Make the Identity Access account module available after its own migrations.
3. Establish each customer binding through the Identity Access account operation.
4. Copy each assigned account ID to its protected Keycloak user attribute.
5. Configure the customer access-token mapper for both approved login clients.
6. Verify that both customer tokens contain the expected account IDs.
7. Verify the separate maintainer identity and Catalog grant.
8. Complete local initialization before permitting development login use.

These steps define the required ordering; they are not executable setup instructions.
The existing Keycloak fixture stage runs before Identity Access starts.
A later initialization stage is therefore required; it must not create a circular startup dependency.
Implementation must select an internal initialization mechanism without exposing a public account-creation shortcut.
External provisioning must not write directly to service-owned databases.

Repeated initialization must recover the same account ID for each issuer and subject.
It must not reset account status, create duplicate bindings, or reactivate an inactive account.
If synchronization fails after account creation, a retry must reuse that existing binding.
Incomplete or mismatched initialization must prevent protected customer admission.
Customers must not be able to edit the attribute through registration or profile updates.
The two customers must have different account IDs and retain them through either login mode.

## Catalog maintainer request flow

The existing runtime already relays a server-held maintainer token from the BFF gateway to Catalog.
Catalog validates that token and checks an active Catalog-owned grant for the exact issuer and subject.
The grant check occurs in the protected command transaction.
Maintainer login does not create that grant or a customer account.

```mermaid
sequenceDiagram
    participant P as Postman
    participant K as Keycloak
    participant G as Identity Access gateway
    participant C as Catalog
    P->>K: Maintainer username/password, local client
    K-->>P: Signed maintainer access token
    P->>G: Same Catalog gateway API, bearer token
    G->>G: Validate token and maintainer actor
    G->>C: Relay maintainer access token
    C->>C: Validate JWT, including Catalog audience and approved client
    C->>C: Check active issuer/subject grant in command transaction
    C-->>G: API result
    G-->>P: API result
```

This bearer entry path is selected but not implemented.
The existing gateway requires a BFF session, and Catalog currently accepts only the configured BFF authorized party.
Implementation must add the optional bearer gateway adapter and a local-only rule for the new client's authorized party.
Neither change may bypass Catalog's grant check.
The maintainer does not need a `customer_account_id` claim and must not receive customer ownership authority.

Current behavior is established by:

- [BFF session creation](../../../services/identity-access-service/src/main/java/com/commerce/identityaccess/auth/services/BffSessionService.java): customer bindings are created only for customer actors.
- [Gateway request filter](../../../services/identity-access-service/src/main/java/com/commerce/identityaccess/edgegateway/filters/CatalogGatewayRequestFilter.java): the server-held maintainer token becomes the downstream bearer token.
- [Catalog JWT validation](../../../services/catalog-service/src/main/java/com/commerce/catalog/catalogsecurity/config/CatalogSecurityConfiguration.java): Catalog validates the token independently.
- [Catalog command](../../../services/catalog-service/src/main/java/com/commerce/catalog/catalogsecurity/CreateAuthorizationProbe.java): the active local grant is checked with the command.

## Account lifecycle and future scope

The gateway will check current account status before each protected customer request.
An inactive account must be denied on its next request.
If the account check is unavailable, the gateway must not forward that request.
An operation admitted before a status change may complete.
The selected design does not promise cancellation of an admitted operation.

Logout and bearer-token expiry are separate events.
The owner selected immediate denial at gateway admission after logout completes.
That login's access tokens must fail on the next request, for both customer and maintainer actors in either login mode.
Refresh must not restore access through the terminated login.
Already admitted operations may complete; independent logins are not terminated by ordinary current-login logout.
An issued JWT's expiry value cannot be changed.
The implementation must enforce revocation in addition to token signature and expiry validation.
For example, a five-minute token must fail after logout even if four minutes remain before its expiry.
Deleting the Postman token or clearing the browser cookie alone does not meet this requirement.
The active-account check remains separate: logout does not normally make the customer account inactive.
A security epoch is an account security version; changing it rejects old credentials only when validation checks their version.
The revocation mechanism still needs implementation design and runtime evidence.
Possible approaches include authoritative token/session status checks or gateway-owned revocation state.
No approach is selected here, and issuer-side logout alone must not be assumed to change offline JWT validation.
See [RFC 7009, section 3](https://www.rfc-editor.org/rfc/rfc7009.html#section-3) for the self-contained-token constraint.
Policies for account reactivation and security epoch changes remain open and must preserve existing BFF guarantees.

Future scope includes:

- Reliable account and attribute provisioning for newly registered customers.
- Identity Access signed assertions to reduce downstream dependence on the Keycloak claim layout.
- Token invalidation rules after account reactivation and security epoch changes.
- Coordinated lifecycle rules that can prevent admitted operations from committing after account disable or deletion.

Signed assertions require signing keys, rotation, claim contracts, and revocation rules.
A final status check before commit cannot, by itself, remove the race with a later account status change.

## Required implementation evidence

The owner selected the gateway HTTP boundary as the primary test boundary.
A private mock downstream service will validate customer tokens, account claims, and ownership isolation until Orders exists.
It is verification infrastructure and must not introduce a public authentication bypass or a deployed Order product service.
Existing account, Catalog grant, and configuration tests will cover database and deployment rules.
The published implementation specification is [COM-84](https://shubhamjagtap.atlassian.net/browse/COM-84).

- Repeated initialization preserves both account IDs through both login modes.
- Missing, malformed, edited, or mismatched account claims fail before an Order operation.
- Users cannot modify the account attribute through registration or profile APIs.
- A customer cannot access the other customer's orders.
- Inactive accounts fail on the next gateway request.
- Copied customer and maintainer tokens fail on the next gateway request after their login is terminated.
- Refresh cannot restore access through a terminated login, and repeated logout remains safe.
- Customer tokens cannot enter maintainer routes; maintainer tokens cannot acquire customer ownership authority.
- A valid maintainer token without an active Catalog grant fails.
- The development client is accepted only when the local mode is enabled.
- Staging and production startup reject attempts to enable the local mode.
- Non-development deployment configuration excludes the local client, its credentials, synthetic users, and local initialization stage.
- Missing local configuration preserves BFF authentication; authentication failures cannot select the local path.
- Existing BFF session, CSRF, token validation, and grant checks still pass.
- Downstream ingress rejects attempts to bypass gateway admission.

This document defines future verification requirements. It does not report completed tests.
