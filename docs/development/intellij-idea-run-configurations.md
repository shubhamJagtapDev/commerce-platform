# IntelliJ IDEA Run Configurations

Use these run configurations when you want readable service logs and debugger support from IntelliJ IDEA while keeping shared local infrastructure in Docker.

## What Runs Where

| Process | Runtime |
|---|---|
| PostgreSQL | Docker Compose |
| Keycloak | Docker Compose |
| Keycloak fixtures | Docker Compose one-shot job |
| Identity Access Service | IntelliJ IDEA |
| Catalog Service | IntelliJ IDEA |
| Order Processing Service | IntelliJ IDEA |
| stripe-mock | IntelliJ IDEA |

The IDE profiles use `SPRING_PROFILES_ACTIVE=dev,idea`. The `idea` profile imports the ignored local `.env` file and rewrites service-to-container hostnames to localhost endpoints.

IDE service runs use the same colored human-readable console log format as the Docker `dev` profile. Staging and production keep ECS JSON stdout for log ingestion.

The order service is different. See [Order Processing Service](#order-processing-service).

## First-Time Setup

From the repository root:

```bash
scripts/init-local-env.sh
docker compose --env-file .env -f deployment/local/compose.yaml up --build -d postgres keycloak keycloak-fixtures
```

Then open the repository in IntelliJ IDEA and use one of the shared run configurations committed under `.run/`:

- `Identity Access Service (local IDE)`
- `Catalog Service (local IDE)`
- `Order Processing Service (local IDE)`
- `Commerce Services (local IDE)`

The compound `Commerce Services (local IDE)` configuration starts the three Spring Boot services.

## Ports

| Endpoint | URL |
|---|---|
| Identity Access | `http://localhost:8080` |
| Identity Swagger UI | `http://localhost:8080/swagger-ui.html` |
| Catalog | `http://localhost:8081` |
| Catalog Swagger UI | `http://localhost:8081/swagger-ui.html` |
| Order Processing | `http://127.0.0.1:8083` |
| stripe-mock | `http://127.0.0.1:8084` |
| Keycloak | `http://localhost:8082` |
| PostgreSQL | `localhost:55432` |

## Avoiding Port Conflicts

Do not run the Spring service containers and the IntelliJ service processes at the same time because they bind the same ports. If you previously ran the full local stack, stop only the service containers:

```bash
docker compose --env-file .env -f deployment/local/compose.yaml stop identity-access-service catalog-service
```

Keep `postgres`, `keycloak`, and the completed `keycloak-fixtures` setup available.

## Validation

After starting the services from IDEA:

```bash
curl --fail --silent http://localhost:8080/actuator/health/readiness
curl --fail --silent http://localhost:8081/actuator/health/readiness
curl --fail --silent http://localhost:8080/api/v1/foundation
curl --fail --silent http://localhost:8081/api/v1/foundation
```

Full `./dev verify` is primarily for the Docker-run stack. For IDE-run services, use the health/API checks above and `./dev test` before committing.

## Order Processing Service

The order service needs PostgreSQL, and stripe-mock for payments. Prepare PostgreSQL with this command, from the repository root:

```bash
./dev-order-service infra
```

`infra` starts PostgreSQL and creates the `order_processing` and `stripe_mock` databases if they are missing. It starts no application. Then start these configurations with Run or Debug:

1. `Stripe Mock (local IDE)`: port 8084, profiles `local,idea`.
2. `Order Processing Service (local IDE)`: port 8083.

The order service configuration sets these values:

| Value | Why |
|---|---|
| Profiles `local,dev-ui,idea` | `local` imports `.env` and uses localhost. `dev-ui` turns on the developer UI. `idea` writes plain-text logs |
| VM option `-Dsun.net.http.retryPost=false` | The JDK must not send a payment request a second time. Without it, the service refuses to start |
| Working directory `$PROJECT_DIR$` | `application-local.yml` finds `.env` in this folder |

The order service writes ECS JSON logs in every other profile (`lld.md`, section 14). The `idea` profile writes plain text, and shows the log fields `orderId`, `paymentAttemptId` and `checkoutKey` after the logger name. The service refuses `idea` unless `local` or `test` is also active, so plain-text logs cannot reach production.

Do not run `./dev-order-service start` and the IDE run at the same time, because both use ports 8083 and 8084. Stop the script run with `./dev-order-service stop`. With the IDE run, `./dev-order-service verify` also works, while stripe-mock runs.

## Secret Handling

The committed IntelliJ run configurations do not contain passwords, client secrets, tokens, cookies, or generated keys. They only activate profiles. Runtime secrets stay in the generated `.env` file, which remains ignored by Git.
