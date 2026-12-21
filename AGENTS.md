# Repository Guidelines

## Project Structure & Module Organization

This Java 25 Gradle monorepo contains Spring Boot services under `services/`: `identity-access-service`, `catalog-service`, and `order-processing-service`. Each owns `src/main/java`, resources and Flyway migrations under `src/main/resources`, tests in `src/test/java`, its build, container, and PostgreSQL database. Wire contracts live in `contracts/`; deployment assets in `deployment/`; checks in `scripts/`; guidance in `docs/`.

Before you read or change a service, read its `AGENTS.md`. It adds the rules for that service:

- `services/catalog-service/AGENTS.md` — catalog content and maintenance.
- `services/identity-access-service/AGENTS.md` — customer accounts, login, and the gateway. Also read it when you add a gateway route.
- `services/order-processing-service/AGENTS.md` — checkout, stock reservation, payment, and recovery.

Put a rule here only if it applies to every service. A new service adds its own `AGENTS.md` and a line in this list.

Do not add cross-service Gradle dependencies, shared domain models, cross-database joins, or shared migrations. Keep application classes in service root packages and organize by business capability, not global framework packages. A service `AGENTS.md` can record an approved exception to the package layout.

## Build, Test & Development Commands

- `./dev start` — create local configuration and start PostgreSQL, Keycloak, and both services.
- `./dev test` — run a clean Gradle `check`, including tests, contract checks, architecture boundaries, and secret scanning.
- `./dev verify` — check database isolation, readiness, APIs, and runtime canaries; services must be running.
- CI (`.github/workflows/ci.yml`) runs `./gradlew clean check`, `./dev start`, `./dev verify`, `./dev-order-service start`, and `./dev-order-service verify` on each PR. Read `gh pr checks` before you report a check as not run.
- `./dev status` / `./dev stop` — inspect or stop the stack.
- `./gradlew :services:catalog-service:test` — run one service's tests directly when JDK 25 is available.
- `./dev-order-service start|infra|stop|status|reset|test|verify` — the same for order processing and stripe-mock only. See `docs/architecture/order-processing/lld.md`, section 15.

Use `./dev reset` only when intentionally deleting local database volumes.

## Coding Style & Naming Conventions
 Use four-space indentation, explicit imports, braces, constructor injection, immutable data where practical, and descriptive domain names. Types use `UpperCamelCase`, members `lowerCamelCase`, constants `UPPER_SNAKE_CASE`, and packages lowercase. Prefer cohesive code over tiny wrappers; extract methods for meaningful abstractions. Keep HTTP DTOs, domain objects, and JPA entities separate.

### Coding-standard instructions

For every implementation, refactoring, debugging, or code-review task:

1. Use `docs/development/java-spring-boot-coding-standards.md`.
    - For implementation and debugging, list its headings. Read the
      sections that apply to the change.
    - For code review, read the full guide.
2. Treat MUST and MUST NOT rules as mandatory.
3. Follow SHOULD rules unless the change explains why another
   approach is clearer or safer.
4. Do not introduce an exception to the guide silently.
5. Before finishing an implementation:
    - for a new or changed endpoint, add the springdoc annotations;
    - for a new or changed database query, add a row to
      `docs/development/database-query-register.md`;
    - review the final diff against the guide;
    - run the applicable formatter, static analysis, tests, and
      architecture checks;
    - report checks that were not run.
6. During code review:
    - run `mattpocock-skills:code-review`; it checks the standards and
      the ticket criteria;
    - report concrete violations with file and line references;
    - identify the violated section or principle;
    - distinguish required corrections from optional improvements;
    - do not report personal stylistic preferences as defects.

## Testing Guidelines

Tests use JUnit Jupiter and focused Spring test modules; PostgreSQL behavior uses Testcontainers. Name tests for scenario and expected outcome. Prefer unit or slice tests over `@SpringBootTest`. Cover relevant failure, authorization, concurrency, retry, and rollback behavior. Bug fixes require regression tests; no fixed coverage percentage replaces behavioral evidence.

## Commit & Pull Request Guidelines

History uses Conventional Commit subjects such as `feat(platform): ...`. Jira work uses `<type>(<scope>): COM-123 <imperative summary>`, branches like `feat/COM-123-short-description`, and PR titles like `COM-123: Add checkout validation`. PRs link Jira, summarize behavior, list validation, and note security, migration, or rollback concerns. Run `./dev test` and `./dev verify` before merge. A change that touches only order processing or stripe-mock runs `./dev-order-service test` and `./dev-order-service verify` instead. refer [github-jira-workflow.md](docs/development/github-jira-workflow.md) more context, if only you need it.

## Security & Agent Instructions

Product-management and design work also follows `docs/product/AGENTS.md`. Never commit `.env`, credentials, tokens, PII-bearing logs, or build output. Agents must inspect applicable requirements and the coding standard before editing, preserve unrelated changes, review the final diff, and report checks not run. Reviews should cite concrete file/line violations and distinguish required fixes from optional improvements.

## Agent skills

### Issue tracker

Use Jira Commerce (`COM-*`) for work items. Before reading or
changing tracked work, read `docs/agents/issue-tracker.md`.
Agree each Jira change with the user, then apply it through the
`jira-ticket-editor` sub-agent (`.claude/agents/jira-ticket-editor.md`).

### Triage labels

For issue triage, use the five roles mapped in
`docs/agents/triage-labels.md`.

### Domain docs

This repository uses multiple domain contexts. Before exploring
a capability, follow `docs/agents/domain.md` and read the relevant
glossaries listed in `GLOSSARY-MAP.md`.

## Response style

Write English prose in the style of ASD-STE100 Simplified Technical
English. This applies to progress updates, questions, explanations, and
final replies. It is a style goal for clear technical writing. Do not claim
compliance, because the official dictionary is not available to check it.

- Use common, simple words. Use one term for one concept.
- Prefer active voice. Give one instruction per step.
- Limit procedural sentences to 20 words and descriptive sentences
  to 25 words.
- Copy commands, file paths, identifiers, and quotations exactly.
