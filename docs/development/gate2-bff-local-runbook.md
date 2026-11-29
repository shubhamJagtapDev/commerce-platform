# Gate 2 local BFF authentication runbook

The BFF uses OIDC Authorization Code with PKCE and issues an opaque session cookie.
Customer sign-in establishes or recovers the Commerce customer account for the Keycloak identity.

## Local setup

Run `./dev start`. The idempotent `keycloak-fixtures` service creates four local-only principals
using passwords generated in the ignored `.env` file:

| Username | Purpose |
|---|---|
| `synthetic-customer` | accepted `CUSTOMER` BFF login |
| `synthetic-maintainer` | accepted `CATALOG_MAINTAINER` BFF login |
| `synthetic-non-maintainer` | authenticates but must receive no BFF session |
| `synthetic-lockout` | isolated temporary brute-force verification |

Do not copy passwords into tickets, browser recordings, logs, or evidence. To provision an existing
running realm again, use `docker compose --env-file .env -f deployment/local/compose.yaml up --no-deps keycloak-fixtures`.

The realm import is pinned by the realm JSON digest and the vendored, checksummed MIT-licensed
SecLists 2026.1 10k blacklist. `./dev verify` runs the non-mutating realm-drift check. Existing
Keycloak volumes are only reconciled deliberately with `scripts/reconcile-keycloak-realm.sh`, then
verified again; the reconcile script must not be used as a substitute for reviewing realm changes.

`identity-access-bff` has a client-scoped realm-role mapper that emits `realm_access.roles` only in
the ID token. Identity Access uses that signed claim to select exactly one Gate 2 actor kind before
it creates a BFF session. The built-in Keycloak `roles` scope remains responsible for access-token
roles, so this mapper must not be removed or widened to other clients.

## Browser acceptance checklist

1. Navigate to `http://localhost:8080/bff/login` and authenticate as the customer, then the maintainer.
2. Confirm the final callback redirects to `/bff/csrf`, which returns only `{ "token": "…" }` and
   `Cache-Control: no-store`.
3. In browser storage, confirm the only application credential is the HttpOnly `commerce-session`
   cookie. No bearer token, raw password, authorization code, state, nonce, or PKCE verifier may be
   visible in local storage, session storage, or application cookies.
4. In network inspection, confirm Keycloak uses the public `localhost:8082` authorization endpoint;
   browser requests never carry the token exchange. Confirm the non-maintainer ends with a generic
   failure and no `Set-Cookie` session.
5. Repeat a callback URL and confirm it is rejected without issuing a second cookie. Test a 15-character
   password, a 128-character password, a blacklist entry, and five failed lockout attempts only with
   the isolated lockout fixture.

## Cookie and local TLS boundary

The `dev` profile has a documented loopback-only exception: `commerce-session; HttpOnly; SameSite=Lax; Path=/`
without `Secure`. Staging and production start with `__Host-commerce-session; Secure; HttpOnly; SameSite=Lax; Path=/`
and no `Domain` attribute.

Before using a non-loopback environment, install a trusted local certificate, serve Identity Access and
Keycloak over HTTPS, update Keycloak's exact web origin and callback redirect URI to HTTPS, set
`IDENTITY_BFF_PUBLIC_ORIGIN` and `IDENTITY_OIDC_PUBLIC_ISSUER` to those HTTPS origins, and retain the
production cookie attributes. This gate does not automate local TLS.

## Customer ownership in both local login modes

1. Run `COMMERCE_LOCAL_BEARER_ENABLED=true ./dev start`.
2. Sign in through `/bff/login` as `synthetic-customer` using the fixture password from `.env`.
3. Use the [local customer token request](../../postman/README.md#com-86-local-customer-ownership)
   to get an independent bearer login for the same fixture.
4. Use the signed `customer_account_id` claim from the bearer token in
   `GET /api/v1/local/customer-resources/{accountId}`.
5. Send the BFF cookie and the bearer token in separate requests to the same URL.
6. For a BFF `PUT`, send the cookie, `Origin: http://localhost:8080`, and the token from
   `GET /bff/csrf` in `X-CSRF-Token`.

Both requests identify the same customer account. The private mock returns 404 for another owner's
resource. The BFF relays the original Keycloak access token from its server-side session.
If both credentials are present, the BFF cookie selects the login and requires the browser write checks.
The mock is local verification infrastructure. Use `./dev start` without the setting for the default
local configuration. Staging and production reject customer mock enablement.

## End the selected login

- For BFF login, send a same-origin `POST /api/v1/session/logout` with the session cookie
  and `X-CSRF-Token`. Identity Access first revokes the BFF session in its database.
  HTTP 204 confirms logout and clears the cookie. Repeating the logout is safe.
  On HTTP 503, retry logout with the same cookie and CSRF token.
  After local revocation, the cookie can only retry logout.
- For local bearer login, use the collection's logout request for the selected customer or maintainer.
  It submits that login's refresh token to Keycloak with the matching local client credentials.

After logout, the selected login cannot refresh or access the protected gateway.
A separately established login for the same customer remains usable.

Run `COMMERCE_LOCAL_BEARER_ENABLED=true ./dev verify` to check both flows against the running local stack.
