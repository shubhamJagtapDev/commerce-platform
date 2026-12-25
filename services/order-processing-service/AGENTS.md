# Order Processing Service

This service turns a checkout into a confirmed, paid order. The root `AGENTS.md` also applies.

## Design documents

`docs/architecture/order-processing/` controls this service. Before you change behavior, open the file that fits the change:

| File | Open it for |
|---|---|
| `hld.md` | Invariants, module ownership, transactions, recovery |
| `lld.md` | Packages, use cases, configuration keys, test plan |
| `schema.md` | Tables, constraints, migrations |
| `api.md` | Endpoints, limits, status codes |
| `domain-and-states.md` | States and allowed transitions |
| `fault-testing.md` | Fault scenarios and how to run them |
| `security-seams.md` | Places where trust is assumed until the security iteration |
| `decisions/` | The reason for a design choice |

## Code layout

This service is one deployable with modules. The packages follow the capability (`lld.md`, section 2).

- A module is `ordering`, `inventory`, `payment`, `notification`, `devcustomer` or `devcatalog`.
- The top package of a module is its public API. Its sub-packages are private.
- `shared` holds types that two or more modules use. They depend only on the JDK.
- `platform` holds technical support with no business rules.
- `ordering`, `inventory` and `payment` use `JdbcClient`. `notification`, `devcustomer` and `devcatalog` use JPA.
- `platform.id.UuidV7Generator` is the only place that makes an ID.

`ArchitectureRulesTest` checks the package and framework rules above. `com.commerce.archfixtures` in the test sources breaks each rule on
purpose. When you add or change a rule, change its fixture too.

## Database

- Each module owns one schema. Write the schema name in each SQL statement.
- No foreign key crosses two schemas.
- A migration adds the tables of one module, when a ticket first uses them (`schema.md`, section 9).
- Add each query to `docs/architecture/order-processing/database-query-register.md`.

- Do not put `socketTimeout` or `options` in `ORDER_DB_URL`. They replace the database limits, and the start is refused.

## Configuration and signals

- A new key goes into `application.yml` and into its record in `platform.config`. A rule between two keys goes into
  `StartupCheck`, with a row in `StartupCheckTest`.
- Set an ID on the log lines with `LogContext.with(...)` in a `try` block. Set it again on another thread.
- Register a gauge that reads the database with `DatabaseGauges`. Never use an ID or a key as a metric label. A test
  that records signals calls `MeterLabels.violationsIn(registry)`.

## Run and test

Use `./dev-order-service start|infra|stop|status|reset|test|verify`. `start` needs Java 25 and Docker. It also runs stripe-mock. The logs are
`.dev-order-service/service.log` and `.dev-order-service/stripe-mock.log`. To debug, run `infra`, start stripe-mock (`tools/stripe-mock/README.md`), and then the IntelliJ IDEA configuration
`Order Processing Service (local IDE)`. Its `idea` profile writes plain-text logs. A change to a shared file also needs `./dev test` and `./dev verify`.
