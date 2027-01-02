# stripe-mock

A local stand-in for Stripe, on port 8084. It is test infrastructure and is never deployed.
The design is in [`docs/architecture/order-processing/stripe-mock/`](../../docs/architecture/order-processing/stripe-mock/spec.md).

## Run

`./dev-order-service start` runs stripe-mock and the order service. The log of stripe-mock is
`.dev-order-service/stripe-mock.log`. To run only stripe-mock:

```bash
./dev-order-service infra
./gradlew :tools:stripe-mock:bootRun --args='--spring.profiles.active=local'
```

In IntelliJ IDEA, run `./dev-order-service infra` and then the configuration `Stripe Mock (local IDE)`.

stripe-mock starts only with the profile `local` or `test`. `./dev-order-service reset` deletes all its data.

## Database

stripe-mock owns the database `stripe_mock` and the role `stripe_mock_app` on the PostgreSQL of `deployment/local`.
`scripts/init-local-env.sh` writes its password into `.env` as `STRIPE_MOCK_DB_PASSWORD`.

### An existing database volume

PostgreSQL creates databases by itself only on an empty volume. Run this command one time:

```bash
./dev-order-service infra
```

It adds the database and the role, and keeps the other data. `./dev reset` is not necessary.

## Keys

Under `local`, stripe-mock takes its API key and signing secret from `STRIPE_API_KEY` and `STRIPE_WEBHOOK_SECRET`
in `.env`. The order service reads the same values. They are not keys of a Stripe account.

## Fault rules

`/_control` sets fault rules for one scenario label, which is the order ID for the order service. Under `local`, the
endpoints are at `http://127.0.0.1:8084/swagger-ui.html`. The Postman folder `08 - stripe-mock control` shows an example.

`GET /_control/scenarios/{scenario}/journal` shows what stripe-mock saw for the label: the calls, the webhook sends, and
the payment intents, charges and refunds as they are now.

## Tests

`StripeMockTestApplication` starts stripe-mock for a test: a PostgreSQL container, a free port, a webhook receiver and
a `stripe-java` client. `SmokeTest` shows its use.
