# Commerce Platform Postman workspace

This folder contains a contract-driven Postman collection for the local Identity Access and Catalog services.

## Setup

1. Start the stack with `./dev start`.
2. Import `environments/Commerce Platform - Local.environment.yaml` and select it.
3. Sync/import the `Commerce Platform API` collection from `postman/collections/Commerce Platform API`.
4. Copy these values from the local `.env` into the environment's current values. Do not commit them:
   - `IDENTITY_OIDC_CLIENT_SECRET` → `identityClientSecret`
   - `IDENTITY_FIXTURE_MAINTAINER_PASSWORD` → `fixtureMaintainerPassword`
   - `IDENTITY_FIXTURE_NON_MAINTAINER_PASSWORD` → `fixtureNonMaintainerPassword`
   - `IDENTITY_FIXTURE_CUSTOMER_PASSWORD` → `fixtureCustomerPassword`
   - `IDENTITY_FIXTURE_MAINTAINER_PASSWORD` → `bffPassword`

The collection intentionally contains blank secret variables. Postman will not have credentials until the local environment is filled in.

## OIDC Authorization Code + PKCE

The `03 - Catalog API (direct bearer token)` folder uses Postman's OAuth 2.0 helper. Open any request in that folder, choose `Authorization > OAuth 2.0 > Get New Access Token`, and use:

| Setting | Value |
| --- | --- |
| Grant Type | Authorization Code |
| Callback URL | `https://oauth.pstmn.io/v1/callback` |
| Auth URL | `{{keycloakBaseUrl}}/realms/{{realm}}/protocol/openid-connect/auth` |
| Access Token URL | `{{keycloakBaseUrl}}/realms/{{realm}}/protocol/openid-connect/token` |
| Client ID | `{{oidcClientId}}` |
| Client Secret | `{{identityClientSecret}}` |
| Scope | `openid roles` |
| Client Authentication | Send as Basic Auth header |
| PKCE | Enabled, method `S256` |

Sign in as `synthetic-maintainer` to get a token that can pass the catalog authorization probe. Sign in as `synthetic-non-maintainer` to verify the 403 authorization boundary. The resource server checks issuer, subject, `aud=catalog-api`, and `azp=identity-access-bff`; a successful request is evidence that these claims are present and valid.

Keep this OAuth 2.0 configuration at the direct Catalog folder level. Do not apply it to the whole collection: the BFF flow needs the opaque `commerce-session` cookie, not a bearer token.

The local Keycloak realm allowlists Postman's OAuth callback URLs only for local development. If the realm was already running before this collection change, run `scripts/reconcile-keycloak-realm.sh` or recreate the local stack before using the direct bearer-token folder.

## BFF session and CSRF flow

The `04 - BFF session and gateway authorization` folder is separate from the direct bearer flow. A bearer token does not create the opaque `commerce-session` cookie used by the BFF.

1. Enable Postman's cookie jar for `localhost`.
2. Set `bffUsername` and `bffPassword` to a local Keycloak fixture. The default username is `synthetic-maintainer`.
3. Run these requests in order: `BFF - start login (inspect redirect)`, `BFF - load Keycloak login page`, `BFF - submit Keycloak credentials`, `BFF - complete BFF callback`, `BFF - fetch CSRF token after login`, and finally `BFF - catalog authorization probe`.
4. The collection extracts the Keycloak form action, submits the credentials inside Postman, consumes the callback with the same cookie jar, and receives the opaque `commerce-session` cookie. No popup or browser cookie copy is required.
5. `BFF - fetch CSRF token after login` stores the response token in the environment's `csrfToken` value. The gateway request then sends the session cookie, `X-CSRF-TOKEN`, same-origin `Origin`, and the contract's idempotency key.

The collection's BFF tests accept the contract's meaningful outcomes (201/200, 401, or 403) and validate the exact Problem `status` and `code` for error responses. Use the request descriptions to select the expected scenario.

## Contract coverage

The collection covers liveness and readiness, OIDC discovery and login, CSRF retrieval, direct Catalog bearer authorization, BFF gateway authorization, idempotency replay, and Problem responses.
The [BFF runbook](../docs/development/gate2-bff-local-runbook.md#customer-ownership-in-both-local-login-modes) gives the steps for comparing customer ownership and ending a BFF login.

## COM-85 local maintainer login and logout

1. Start the stack with `COMMERCE_LOCAL_BEARER_ENABLED=true ./dev start`.
2. Set the local `localMaintainerClientSecret` value from `IDENTITY_LOCAL_BEARER_CLIENT_SECRET` in `.env`.
3. Set the local maintainer and customer fixture password values from `.env`.
4. Run `05 - Local maintainer bearer access` in collection order with the local environment.
5. Run `07 - Catalog maintenance`, or one folder in it, for the catalog commands.

Folder `05` gets two separate Keycloak logins. It commits a Catalog probe through the gateway. The folder then logs out the first login, and tries its copied access token before it expires. It also verifies that the first login cannot refresh and that the second login can still commit a probe. The runner keeps tokens in run-local variables.

Run folders `05` and `07` from the repository root with:

```sh
scripts/verify-local-maintainer-postman.sh
```

The script uses a temporary local environment file and disables run reporting. The collection stays in the repository under the existing Commerce Platform workspace binding. Use Postman Local Mode to open the repository collection.

Start with `./dev start` to return to the default BFF path. The local Keycloak provider denies password logins in this mode. The bootstrap also disables any previously enabled local password client. The `stg` and `prd` profiles reject local bearer enablement.

Run `scripts/verify-local-maintainer-runtime.py` against the enabled Docker stack to verify grant denial and logout across restarts. This verification temporarily changes the synthetic Catalog grant and restarts Keycloak, Identity Access, and Catalog. Run it without concurrent use of the synthetic fixture.

## Catalog maintenance folders

`07 - Catalog maintenance` has one folder for each command. A script on the folder gets a maintainer token, so you do not send a login request. The token stays in run-local variables. The script does not log out; the local Keycloak session expires by itself.

Each folder creates the data that it needs. Run a folder with the Collection Runner. The description of each folder gives the sequence and the expected results. A new command gets the next numbered folder with its own description.

## stripe-mock control folder

`08 - stripe-mock control` sets fault rules, shows their effect on a payment, and reads the journal of a scenario. Start only the order service and stripe-mock with `./dev-order-service start`. Set `stripeMockApiKey` from `STRIPE_API_KEY` in `.env`. The description of each folder gives the sequence and the expected results.

## COM-86 local customer ownership

1. Start the stack with `COMMERCE_LOCAL_BEARER_ENABLED=true ./dev start`.
2. Open the repository collection in Postman Local Mode under Commerce Platform.
3. Select the local environment.
4. Set these current values from the local `.env`.

| Postman variable | Local setting |
| --- | --- |
| `localCustomerClientSecret` | `IDENTITY_LOCAL_CUSTOMER_CLIENT_SECRET` |
| `fixtureCustomerPassword` | `IDENTITY_FIXTURE_CUSTOMER_PASSWORD` |
| `fixtureCustomerBPassword` | `IDENTITY_FIXTURE_CUSTOMER_B_PASSWORD` |

Run `06 - Local customer bearer access` in collection order. The folder acquires both tokens, checks resource ownership in both directions, and checks logout and refresh denial. It holds tokens in run-local variables.

Run the same collection from the repository root with:

```sh
scripts/verify-local-customer-postman.sh
```

The CLI reads a temporary environment file with user-only permissions. It disables Postman run reporting. The collection and its tests stay on disk.

Local startup prepares both bindings in Identity Access. It synchronizes the protected Keycloak profile attribute and verifies both issued claims before the gateway admits customer requests. If initialization fails, customer admission fails closed and Catalog remains available. The mock has no published port. The gateway adds a private ingress credential and forwards the original signed token. Mock values are held in memory and reset when the mock restarts.

Run `./dev start` without the enablement setting to return to the default local configuration.

Run `scripts/verify-local-customer-runtime.py` for profile protection, direct ingress denial, and logout across restarts. Run it without concurrent use of the synthetic customers.
