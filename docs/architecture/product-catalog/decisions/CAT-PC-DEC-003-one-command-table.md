# CAT-PC-DEC-003 — One product command table

> **Status:** Accepted by the product owner, 2026-11-29. Portfolio phase only
> **Supersedes:** E7, and the separate audit record and actor pseudonym in E8, of [CAT-P1-DEC-001](../../catalog-foundation/decisions/CAT-P1-DEC-001-phase-1-contract.md)
> **Security exception:** Does not use the rotating pseudonymization key described by `CF-SEC-PII-010`

One `product_command` table records each successful maintainer command. It serves safe retry and audit.

## Why this is needed

| Purpose | Problem without it | Example |
|---|---|---|
| Safe retry | A lost response leaves the maintainer unsure. A second attempt can create a second product | Create succeeds, the network fails, the maintainer tries again |
| Audit | Nobody can tell who changed a product, or when | A product is withdrawn by mistake |

```mermaid
flowchart TD
    R["Command with idempotency key"] --> A{"Maintainer grant active?"}
    A -- no --> X["403, no change"]
    A -- yes --> K{"Row for grant + key?"}
    K -- "yes, same request" --> S["Return the stored result"]
    K -- "yes, other request" --> C["409"]
    K -- no --> W["Change product + insert one row, one commit"]
```

## What was replaced

| Earlier design | What it protected | Now |
|---|---|---|
| Keyed hash (HMAC) of the idempotency key | A database reader cannot see the key | Key stored as sent. It is random and works only for its own grant, after authorization |
| Hash-key versions and rotation | Old keys stay valid during rotation | Removed |
| Custom JSON normalizer | The same JSON in another format is a valid retry | SHA-256 of the request. A retry must send the same bytes |
| Rotating actor pseudonym | A leaked audit row does not identify a person, and long-term tracking is harder | Stable `grant_id`. A reader of the Catalog database can join it to the grant's issuer and subject |
| 24-hour receipt and 90-day audit | Separate lifetimes | One 90-day lifetime |

A key is unique for each maintainer grant. The earlier design used grant and operation together.

## Accepted risks

- A person with database access can identify the maintainer of each command.
- `grant_id` does not change, so it links all commands of one maintainer.
- Deletion after 90 days removes the retry record and the audit record.

Passwords, tokens, cookies, and request bodies are not stored.

## How to add more security later

Do this before real users, real orders, or shared database access.

1. Add `actor_hash` and `actor_key_id`. Calculate the hash with a secret key that is not in the database.
2. Rotate the secret key. Do not reuse it for another purpose.
3. Decide if retry must end after 24 hours. If yes, make `grant_id` and `idempotency_key` nullable, empty them after 24 hours, and keep the audit fields for 90 days.
4. Hash the idempotency key before storage if database readers are not trusted.
5. Restrict who can read `product_command`, and allow the application to insert but not change rows.
6. Review the change against `CF-SEC-PII-008` and `CF-SEC-PII-010`.

Steps 1, 3, and 4 need a schema change or migration. Step 3 also ends safe retry after 24 hours. Historical rows need a separate cleanup decision.
