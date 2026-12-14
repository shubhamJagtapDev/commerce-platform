# Catalog Service

This service owns catalog content and the permission to maintain it. The root `AGENTS.md` also applies.

## Design documents

`docs/architecture/product-catalog/` controls the product catalog. Before you change behavior, open the file that fits the change:

| File | Open it for |
|---|---|
| `design.md` | Product states, publish, withdraw, retry, locks, timeouts, code layout, required tests |
| `schema.md` | Tables, constraints, triggers, migrations |
| `api.md` | Endpoints, request and response fields, limits, status codes, check order |
| `decisions/` | The reason for a design choice |

## Code layout

This service is one business capability, so its packages are layers: `web`, `application`, `domain`, and `persistence`. This is an approved exception to the capability packages in the coding standard.

- Keep request and response DTOs in `web`.
- Keep `domain` plain Java.
- Let `domain` validate draft values and report them by field. Draft DTOs have no Bean Validation.
- Use an enum for each state or status value.

## Failures

For each new failure that the client sees:

1. Add one `ProblemCode` constant. It sets the status, the title, and the `urn:commerce:problem:` type.
2. Throw a subclass of `CatalogProblemException`. Every `*Exception` class extends it.
3. Let `GlobalProblemHandler` map it. This class has the only `@ExceptionHandler` methods.
4. Add the code to the status table in `api.md`.

`ArchitectureRulesTest` checks steps 2 and 3.

- For a problem with extra data, such as `violations`, add the field to `CatalogProblemException`. Map it once in `GlobalProblemHandler`.
- Give a rule that only the database enforces a clear problem code too.

## Commands and request checks

- Follow the check order under "Status code glossary" in `api.md`. That table is the one source: change it first, then make other documents and contracts match it.
- Lock the maintainer grant first, then the product.
- Increase the product version by exactly 1 for each command.

## Tests

Test through the Catalog HTTP API with real PostgreSQL. Use small unit tests for rules with many cases. For a command, cover each race and failure that applies from "Tests" in `design.md`.

## Gateway and Postman

- For a new public route, also follow "Add a Catalog route" in `services/identity-access-service/AGENTS.md`.
- For a new command, add a numbered folder under `07 - Catalog maintenance` in the Postman collection. Describe the sequence and the expected results. Make the folder create its own data.
