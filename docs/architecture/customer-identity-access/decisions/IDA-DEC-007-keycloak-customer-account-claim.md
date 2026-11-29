# IDA-DEC-007: Carry the customer account ID in the Keycloak access token

> **Status:** Selected by the owner for documentation; implementation has not started.
> **Date:** 2026-11-27
> **Related decisions:** [IDA-DEC-002](IDA-DEC-002-service-boundaries.md), [IDA-DEC-003](IDA-DEC-003-principal-propagation.md), [IDA-DEC-004](IDA-DEC-004-deny-first-deletion.md), [IDA-DEC-006](IDA-DEC-006-local-development-bearer-access.md)
> **Supersedes/superseded by:** None. This decision extends customer propagation to Orders; it does not remove Catalog restrictions.

## Decision

Keycloak will include the Commerce customer account ID as `customer_account_id` in customer access tokens for the intended downstream audience.
Identity Access will retain ownership of account IDs and their issuer and subject bindings.
The gateway will validate the token and check the exact account ID, issuer, subject, and active status before forwarding a customer request.
Orders will independently validate the relayed token and derive ownership from its signed customer account ID claim.
Orders will not request the account binding from Identity Access again for that request.

Both gateway login modes will use the same downstream token contract for provisioned customers.
Browser clients will retain opaque BFF cookies; their OAuth tokens remain server-side.
The new username/password Postman path will require the explicitly enabled local development mode.

Orders owns its operation permissions, order ownership checks, transactions, and idempotency rules.
A valid token does not authorize access to another customer's order.
Caller-supplied account IDs, usernames, email addresses, and identity headers cannot select ownership authority.

## Account initialization and claim integrity

Both synthetic customer accounts will be initialized before login.
Identity Access will establish each account through its own account-binding operation, using the exact verified fixture issuer and subject.
Repeated initialization must retain the existing account ID and reject inactive accounts.
External scripts and other services must not write directly to the Identity Access database.

Trusted provisioning will copy the account ID to an administrator-managed Keycloak user attribute.
A protocol mapper will add the attribute to customer access tokens.
Customers must not be able to set or change it through registration, profile updates, or other user interfaces.
The mapper must emit one valid account ID. Missing, malformed, or conflicting customer claims must be rejected on protected customer routes.
The gateway must compare the claim with the authoritative binding instead of trusting a signed but mismatched attribute.

Initialization is not complete until both customer attributes and the issued-token claims have been verified.
An incomplete initialization must not admit a protected customer request.
The gateway cannot append a claim to a Keycloak-signed token without invalidating its signature.
New customer registration needs a separate provisioning and recovery design before newly registered customers can use this contract.

## Account status and admission

The gateway will check active account status before each new protected customer request.
If that check cannot complete, the gateway must not forward the request.
An inactive account must be denied on its next gateway request.
An operation admitted before a status change may complete.
This design does not promise cancellation or rollback of an operation already admitted.

Logout must terminate access through the current login.
After logout completes, the gateway must reject that login's tokens on the next request for customers and maintainers.
The expiry value inside an issued JWT cannot be changed; logout therefore requires revocation enforcement at gateway admission.
Signature and expiry validation alone do not meet this requirement.
Refresh must not restore access through the terminated login.
The implementation must define the enforcement mechanism and prove rejection after logout, including copied access tokens.
Already admitted operations may complete; this does not add logout of other independent logins.

Protected downstream ingress must prevent callers from bypassing the gateway's active-account check.
An assertion about network privacy alone is insufficient; deployment must enforce the intended ingress boundary.
Direct service tests may verify JWT and ownership behavior, but do not prove the gateway admission guarantee.
The signed claim proves an account binding at token issuance. It does not prove current account status.

## Catalog maintainer flow

Maintainers do not receive customer accounts and do not require `customer_account_id`.
The gateway will relay the Keycloak maintainer access token to Catalog.
Catalog will validate the signature, algorithm, issuer, subject, audience, authorized party, and token time constraints.
Catalog will check its own active maintainer grant for the exact issuer and subject in the protected command transaction.
Login does not create a Catalog grant. A maintainer cannot obtain customer authority through this flow.
No customer token will be relayed to Catalog.

## Alternatives and consequences

The earlier per-operation account lookup proposal is withdrawn.
It would add a synchronous Identity Access call and service caller authentication to every protected Order operation.
The selected claim avoids that call and does not introduce another token issuer.
It adds provisioning and synchronization work between Identity Access and Keycloak.
Keycloak stores a protected copy of the identifier; it does not become the account authority.

IDA-DEC-003 defines the existing maintainer-only Catalog boundary.
This decision defines a separate customer-token boundary for Orders.
The existing Identity Access deletion requirements in IDA-DEC-004 remain applicable.
No Order service, new route, token mapper, or provisioning stage is implemented by this document.

## Future scope

### Signed internal assertions

Identity Access could issue short-lived assertions containing the customer account ID and a destination-specific audience.
This could remove downstream dependence on the Keycloak claim layout and avoid copying account IDs into Keycloak.
It requires an issuer contract, signing keys, public verification keys, key rotation, expiry, and revocation rules.
A signature or security epoch claim alone cannot prove current account status.

### Prevent completion after account disable or deletion

A future requirement could prohibit admitted operations from committing after an account becomes inactive.
That requirement needs an ordering rule between account lifecycle changes and downstream commits.
Possible mechanisms include service-owned admission fences and coordinated lifecycle protocols.
A remote status check before commit alone cannot remove the race between that check and the commit.
The mechanism must define availability behavior, partial failure, retries, and any required compensation.

### New customer provisioning and token lifecycle

Real registration needs reliable account creation, attribute synchronization, recovery, and token issuance ordering.
Token behavior after account reactivation and security epoch changes must also be specified before implementation.
Logout revocation is a selected requirement, not optional future scope.
Its enforcement mechanism must preserve existing BFF lifecycle guarantees.
The selected gateway guarantee does not claim immediate global revocation at arbitrary token consumers.

## References

- [Keycloak protocol mappers](https://www.keycloak.org/admin-api/protocol-mappers)
- [Keycloak user-profile permissions](https://www.keycloak.org/docs/latest/server_admin/#_user-profile)
- [JWT security guidance](https://www.rfc-editor.org/rfc/rfc8725.html)
- [OAuth token revocation](https://www.rfc-editor.org/rfc/rfc7009.html#section-3)
