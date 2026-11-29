# IDA-DEC-008 — Keycloak owns local maintainer logout

COM-85 uses the persistent Keycloak online session as the current-login authority. The local password client issues an access token and an online refresh token for each login. Its direct grant flow allows only the synthetic maintainer fixture. The client has no browser flow, service account, token exchange, or offline scope.

A Postman caller sends the current refresh token and local client authentication to the existing Keycloak logout endpoint. Keycloak removes that login's session from its PostgreSQL-backed session store. Repeating the same request succeeds once the session is absent. A separate login has a different session ID. Keycloak denies refresh after it removes the session.

Identity Access checks the JWT and sends an uncached introspection request to Keycloak on every local bearer admission. Catalog repeats JWT and session validation for the local authorized party, including on its local host port. Both services deny admission if introspection fails or the session is absent. An operation that already passed admission can complete. The services store no token or revocation record. Persistence and restart behavior depend on the Keycloak database.

Only explicitly enabled development profiles accept the local client. A request with the BFF session cookie stays on the cookie path with its origin and CSRF checks. Bearer credentials never select a different effective BFF principal. Catalog still checks its own active grant in the command transaction. No customer account or grant is established during local login.

Issuer-side logout followed only by offline JWT validation would let copied tokens remain usable. A local denylist would add storage, expiry management, and coordination with Keycloak refresh. Session introspection keeps those lifecycle checks at the issuing authority and adds a bounded synchronous call at each service boundary.
