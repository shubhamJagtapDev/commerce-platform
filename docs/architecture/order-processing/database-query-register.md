# Order processing — Database query register

> **Status:** Draft, 2026-12-10 ([COM-104](https://shubhamjagtap.atlassian.net/browse/COM-104)). The rows describe the designed queries. Each build slice confirms its rows against the real JPA or JDBC code, and fills in the "JPA operation" column.
> **Policy:** Same as [`docs/development/database-query-register.md`](../../development/database-query-register.md): one row for every use case that reads or writes the `order_processing` database. Order processing keeps its own register, grouped by flow, because it has many use cases across four modules.
> **Amended:** 2026-12-12 (COM-106, [`lld.md`](lld.md)): the persistence style of every row (L1); one order for each claim (L7); the new row "Mark the order unknown"; the lease guard also covers `NULL`; the second notification type (L12).
> **Schema:** [`schema.md`](schema.md). Index names refer to [`schema.md`, section 6](schema.md#6-indexes-and-the-queries-they-serve).

> **Amended:** 2026-12-11 (COM-105, [`api.md`](api.md)): ownership on every shopper query; new rows for the customer check, the history preview and refund batches, and the unread count; `order_line.product_name` stored at checkout and read without a catalog call (A21). PR #21 review: the shopper order lock is scoped by customer; `notification.order_number` is written at confirm and read by the bell (A22); the lock reads `cancel_reason` for the Pay check order (A23); rows for the dev endpoints.

**Ownership (COM-105, A6).** Every shopper request first resolves the customer (section 6, "Resolve the customer"). Every query that a shopper request makes on `ordering.orders` or `notification.notification` (the order lock in Pay and cancel, the order read, the history, the notifications) also carries `AND customer_id = ?`. The order lock has two rows for this reason: "Lock the order (shopper)" and "Lock the order (internal)". Zero rows → `404`. Dev endpoints and the job are not scoped.

All writes run under `READ COMMITTED` (DEC-004 rule 10). "Order lock" means `SELECT … FROM ordering.orders WHERE id = ? [AND customer_id = ?] FOR NO KEY UPDATE`, taken first in the transaction (S7, O8). No transaction spans a provider call (S6).

**Persistence style (COM-106, L1).** `ordering`, `inventory` and `payment` use `JdbcClient` with the SQL of this register. `notification`, `devcustomer` and `devcatalog` use JPA. The "JPA operation" column says which one. Each build slice confirms its rows against the code.

## Contents

1. [Checkout (T1)](#1-checkout-t1)
2. [Pay (T2, T3, T4)](#2-pay-t2-t3-t4)
3. [Cancel](#3-cancel)
4. [Recovery](#4-recovery)
5. [Webhook doorbell](#5-webhook-doorbell)
6. [Reads](#6-reads)
7. [Gauges and alerts](#7-gauges-and-alerts)
8. [Cleanup](#8-cleanup)
9. [Test and verification only](#9-test-and-verification-only)
10. [Platform](#10-platform)

## 1. Checkout (T1)

One transaction for the whole table. Statement order: claim, price check, savepoint, order, lines, reserve per SKU, outcome ([`schema.md`, section 7.1](schema.md#71-t1-checkout-claim-the-key-then-reserve-under-a-savepoint-q4)).

| Use case | Service/owner | Transaction | JPA operation | Equivalent raw SQL | Cardinality/index | Lock/concurrency | Evidence trigger |
|---|---|---|---|---|---|---|---|
| Claim the checkout key | Ordering / checkout | T1, first statement; `SET LOCAL lock_timeout` only around it | `JdbcClient` | `INSERT INTO ordering.checkout_request (customer_id, checkout_key, request_hash, created_at) VALUES (?, ?, ?, ?) ON CONFLICT (customer_id, checkout_key) DO NOTHING` | 0 or 1 row; `checkout_request_pkey` | A same-key request waits on the unique index until T1 ends. `55P03` after the timeout → `409 idempotency-key-in-progress` | F02; a concurrent double-click test; the lock-timeout test |
| Read the claimed key (replay) | Ordering / checkout | Before T1, as the first step of checkout (L5); and again in T1 after a 0-row claim | `JdbcClient` | `SELECT request_hash, outcome, order_id, rejected_sku FROM ordering.checkout_request WHERE customer_id = ? AND checkout_key = ?` | 1 row; `checkout_request_pkey` | None; the row is committed | F02, F03 (hash differs → `422`) |
| Insert the order with a number retry | Ordering / checkout | T1, after the savepoint | `JdbcClient` | `INSERT INTO ordering.orders (...) VALUES (...) ON CONFLICT (order_number) DO NOTHING RETURNING id` | 0 or 1 row; `orders_order_number_key` | 0 rows → one retry with a new number; a second miss → roll back, `500` | A forced-collision test with a fixed generator |
| Insert the order lines | Ordering / checkout | T1 | `JdbcClient` | `INSERT INTO ordering.order_line (order_id, sku, product_name, quantity, unit_price_amount) VALUES ...` (name and price from the same `ProductPricing` reply, A21) | 1 to N rows; `order_line_pkey` | FK check takes `FOR KEY SHARE` on the new order (same transaction) | C7 duplicate-SKU test |
| Reserve one line | Inventory / reserve | T1, one statement per SKU in SKU order | `JdbcClient` | `UPDATE inventory.stock_item SET reserved = reserved + ? WHERE sku = ? AND on_hand - reserved >= ?` | 0 or 1 row; `stock_item_pkey` | Row lock on the SKU until T1 ends. Re-checks the `WHERE` after a wait (READ COMMITTED). 0 rows → not enough stock | F01 with concurrent buyers; EC6 opposite line orders |
| Insert one reservation | Inventory / reserve | T1 | `JdbcClient` | `INSERT INTO inventory.stock_reservation (...) VALUES (..., 'ACTIVE', ...)` | 1 row; `stock_reservation_pkey` | FK check on `stock_item` (`FOR KEY SHARE`) | F01 |
| Undo the lines on a stock failure | Ordering / checkout | T1 | `JdbcClient`, plain SQL ([`lld.md`, 5.3](lld.md#53-the-savepoint-in-t1)) | `ROLLBACK TO SAVEPOINT reserve_lines` | — | Undoes the order, lines and reservations; keeps the claim | The savepoint test in `schema.md`, section 12 |
| Store the outcome | Ordering / checkout | T1, last statement | `JdbcClient` | `UPDATE ordering.checkout_request SET outcome = ?, order_id = ?, rejected_sku = ? WHERE customer_id = ? AND checkout_key = ?` | 1 row; `checkout_request_pkey` | The deferred trigger `checkout_request_has_outcome` checks it at `COMMIT` | Commit-without-outcome test |

## 2. Pay (T2, T3, T4)

| Use case | Service/owner | Transaction | JPA operation | Equivalent raw SQL | Cardinality/index | Lock/concurrency | Evidence trigger |
|---|---|---|---|---|---|---|---|
| Lock the order (shopper) | Ordering / pay, cancel | First statement of T2 and of cancel | `JdbcClient` | `SELECT status, cancel_reason, expires_at, cancel_requested_at, next_check_at, total_amount FROM ordering.orders WHERE id = ? AND customer_id = ? FOR NO KEY UPDATE` | 0 or 1 row; `orders_pkey` | Order lock. 0 rows → `404`, also for another customer's order (A6). The clock is read after it (O8). `cancel_reason` serves Pay check 3 (A23) | F18 lock-order race; another-customer Pay and cancel `404` tests |
| Lock the order (internal) | Ordering / pay, recover, dev | First statement of T3, T4, every `recover` apply and the dev expiry change. T3 and T4 follow a T2 that already checked the owner | `JdbcClient` | `SELECT status, cancel_reason, expires_at, cancel_requested_at, next_check_at, total_amount FROM ordering.orders WHERE id = ? FOR NO KEY UPDATE` | 0 or 1 row; `orders_pkey` | Order lock. Never used for a shopper request's first lock | F18 lock-order race |
| Find the attempt of an order | Payment / attempts | T2 (replay, C8, C8a); release rule; cancel reply | `JdbcClient` | `SELECT id, pay_key, status, live, provider_payment_id FROM payment.payment_attempt WHERE order_id = ?` | 0 or 1 row (I1 core); `payment_attempt_one_per_order`. Same `pay_key` → C8a replay, token ignored; other key → `409` | Under the order lock | F33; EC13; a reload with a new `ctoken_` gets `202`, not `422` |
| Insert the attempt | Payment / attempts | T2, before any provider call (M2) | `JdbcClient` | `INSERT INTO payment.payment_attempt (..., status, ...) VALUES (..., 'CREATED', ...)` | 1 row; `payment_attempt_one_per_order` | A second attempt for one order fails on the unique index (M1 backstop) | F33 concurrent Pay; F24 |
| Make the order due after T2 | Ordering / pay | T2 | `JdbcClient` | `UPDATE ordering.orders SET next_check_at = ?, updated_at = ? WHERE id = ?` | 1 row; `orders_pkey` | Under the order lock | F24 |
| Save the PaymentIntent ID | Payment / attempts | T3 | `JdbcClient` | `UPDATE payment.payment_attempt SET provider_payment_id = ?, updated_at = ? WHERE id = ? AND provider_payment_id IS NULL AND live` | 0 or 1 row; `payment_attempt_pkey` | Under the order lock; reads `cancel_requested_at` in the same transaction (C14). 0 rows, or an attempt that is not `CREATED` → `recover` was first: no confirm | F20 (d); EC80; T3 after `recover` |
| Guarded attempt change | Payment / attempts | T4 and every `recover` apply | `JdbcClient` | `UPDATE payment.payment_attempt SET status = ?, decline_code = ?, create_refused_code = ?, intent_closed_at = ?, updated_at = ? WHERE id = ? AND status = ?` | 0 or 1 row; `payment_attempt_pkey` | 0 rows → already settled; answer from the current state (C9) | EC26, EC27; F13, F28 |
| Confirm the order | Ordering / pay, recover | T4 (success rule) | `JdbcClient` | `UPDATE ordering.orders SET status = 'CONFIRMED', next_check_at = NULL, updated_at = ? WHERE id = ? AND status IN ('AWAITING_PAYMENT', 'PAYMENT_UNKNOWN')` | 0 or 1 row; `orders_pkey` | Guarded | F00; F28 |
| Mark the order unknown | Ordering / pay, recover | T4 with no answer; `recover` past grace | `JdbcClient` | `UPDATE ordering.orders SET status = 'PAYMENT_UNKNOWN', next_check_at = LEAST(next_check_at, ?), updated_at = ? WHERE id = ? AND status = 'AWAITING_PAYMENT'` (Pay). `recover` changes only the status here. It then always runs "Set the next backoff step" (section 4), also when this statement finds 0 rows because the order is already unknown | 0 or 1 row; `orders_pkey` | Guarded, under the order lock. `LEAST` keeps a `now` that a webhook or a cancel wrote during the provider call | F06; a doorbell during the call |
| Cancel the order | Ordering / pay, cancel, recover | T4, cancel, `recover` | `JdbcClient` | `UPDATE ordering.orders SET status = 'CANCELLED', cancel_reason = ?, next_check_at = ?, updated_at = ? WHERE id = ? AND status IN ('AWAITING_PAYMENT', 'PAYMENT_UNKNOWN')` | 0 or 1 row; `orders_pkey` | Guarded | F07, F10, F04 |
| Read the active reservations of an order | Inventory / allocate, release | T4, cancel, `recover`, after the order lock | `JdbcClient` | `SELECT sku, quantity FROM inventory.stock_reservation WHERE order_id = ? AND status = 'ACTIVE' ORDER BY sku` | 1 to N rows; `stock_reservation_pkey` | None needed: reservations change only under the order lock | F26 |
| Allocate one SKU | Inventory / allocate | T4 confirm, one statement per SKU in SKU order | `JdbcClient` | `UPDATE inventory.stock_item SET on_hand = on_hand - ?, reserved = reserved - ? WHERE sku = ?` | 1 row; `stock_item_pkey` | Row lock per SKU, in SKU order (S7) | F26; global invariant 1 |
| Release one SKU | Inventory / release | Cancel, expiry, decline, one statement per SKU in SKU order | `JdbcClient` | `UPDATE inventory.stock_item SET reserved = reserved - ? WHERE sku = ?` | 1 row; `stock_item_pkey` | Same | F04, F10; global invariant 5 |
| Close the reservations | Inventory / allocate, release | Same transaction as the counters | `JdbcClient` | `UPDATE inventory.stock_reservation SET status = ?, updated_at = ? WHERE order_id = ? AND status = 'ACTIVE'` | 1 to N rows; `stock_reservation_pkey` | Guarded. Fewer rows than read → a bug: throw and roll back (S4) | F28 |
| Write a notification | Notification / write | The success-rule transaction: confirm, or "paid, no stock" (L12) | JPA `persist`, then `flush` | `INSERT INTO notification.notification (id, customer_id, order_id, order_number, type, created_at) VALUES (?, ?, ?, ?, ?, ?)` (`ORDER_CONFIRMED` or `ORDER_STOCK_UNAVAILABLE`); `order_number` comes from the locked order (A22) | 1 row; `notification_one_per_order_and_type` | A duplicate is an error (O6) | F26; global invariant 6 |
| Create a refund | Payment / refunds | Success-rule transaction (cancel requested, late success, no stock) | `JdbcClient` | `INSERT INTO payment.refund (..., status, reason, amount, ...) VALUES (..., 'PENDING', ?, ?, ...)` | 1 row; `refund_pkey` | The M10 trigger locks the attempt (`FOR NO KEY UPDATE`) and sums its refunds. It refuses a refund unless the attempt is already `SUCCEEDED`, so the guarded change to `SUCCEEDED` runs first in the same transaction | F17, F30; the two-agent concurrency test |

## 3. Cancel

| Use case | Service/owner | Transaction | JPA operation | Equivalent raw SQL | Cardinality/index | Lock/concurrency | Evidence trigger |
|---|---|---|---|---|---|---|---|
| Record a cancel request | Ordering / cancel | Cancel, after the order lock; only when an attempt is live | `JdbcClient` | `UPDATE ordering.orders SET cancel_requested_at = coalesce(cancel_requested_at, ?), next_check_at = ?, updated_at = ? WHERE id = ? AND status IN ('AWAITING_PAYMENT', 'PAYMENT_UNKNOWN')` | 0 or 1 row; `orders_pkey` | Under the order lock. `coalesce` keeps the first value (C10) | F20 (a), (b), (d); EC46 |
| Cancel at once | Ordering / cancel | Cancel with no live attempt | — | "Cancel the order" and "Release one SKU" rows above | — | — | EC42 |

## 4. Recovery

| Use case | Service/owner | Transaction | JPA operation | Equivalent raw SQL | Cardinality/index | Lock/concurrency | Evidence trigger |
|---|---|---|---|---|---|---|---|
| Claim the next due order (lease) | Ordering / recovery job | Its own short transaction per order | `JdbcClient` | `UPDATE ordering.orders SET next_check_at = ? WHERE id = (SELECT id FROM ordering.orders WHERE next_check_at <= ? ORDER BY next_check_at LIMIT 1 FOR NO KEY UPDATE SKIP LOCKED) RETURNING id, next_check_at` | 0 or 1 row; `orders_due` (partial). `=` guarantees one row; `IN` does not (`schema.md`, 7.5) | `SKIP LOCKED`: two instances get different orders | F27; EC39; `EXPLAIN` in `schema.md`, section 12 |
| Claim one order (immediate path) | Ordering / doorbell | Its own short transaction | `JdbcClient` | `UPDATE ordering.orders SET next_check_at = ? WHERE id = ? AND next_check_at <= ? RETURNING id, next_check_at` | 0 or 1 row; `orders_pkey` | 0 rows → another worker holds the lease | F28 |
| Load an order for `recover` | Ordering / recovery | Read before the provider call; no lock | `JdbcClient` | `SELECT ... FROM ordering.orders WHERE id = ?`; attempt by `order_id`; refunds by `payment_attempt_id` | A few rows; primary keys, `refund_payment_attempt` | None: the apply step locks and re-checks | F24, F25 |
| Set the next backoff step | Ordering / recovery | `recover` apply; every `recover` write of a future `next_check_at`, and the final `NULL` (`:backoff` is then `NULL`) | `JdbcClient` | `UPDATE ordering.orders SET next_check_at = CASE WHEN next_check_at = :claimedLease THEN :backoff ELSE next_check_at END, updated_at = ? WHERE id = ?` | 1 row; `orders_pkey` | Under the order lock. If the doorbell set "now" during the provider call, the value is no longer the lease, and it is kept, so the order stays due (PR #20 review) | F12; F28 |
| Save the refund ID | Payment / refunds | `recover`, after a create | `JdbcClient` | `UPDATE payment.refund SET provider_refund_id = ?, updated_at = ? WHERE id = ? AND status = 'PENDING' AND provider_refund_id IS NULL` | 0 or 1 row; `refund_pkey` | Under the order lock. The status stays `PENDING`: only a retrieve decides it (RV1) | F21 (b), (c) |
| Settle a refund | Payment / refunds | `recover` apply, after a retrieve or a refused create | `JdbcClient` | `UPDATE payment.refund SET status = ?, provider_refund_id = coalesce(provider_refund_id, ?), failed_at = ?, failure_reason = ?, create_refused_code = ?, updated_at = ? WHERE id = ? AND status = ?` | 0 or 1 row; `refund_pkey` | Guarded; the M10 trigger runs on a status change | F21, F22, F23 |

## 5. Webhook doorbell

| Use case | Service/owner | Transaction | JPA operation | Equivalent raw SQL | Cardinality/index | Lock/concurrency | Evidence trigger |
|---|---|---|---|---|---|---|---|
| Find the order of a PaymentIntent | Payment / events | Doorbell, before the insert | `JdbcClient` | `SELECT order_id FROM payment.payment_attempt WHERE provider_payment_id = ?` | 0 or 1 row; `payment_attempt_provider_payment_id_key` | None | EC60 (refund events have no `order_id`) |
| Store the event | Payment / events | Doorbell transaction | `JdbcClient` | `INSERT INTO payment.provider_event (...) VALUES (...) ON CONFLICT (event_id) DO NOTHING RETURNING event_id` | 0 or 1 row; `provider_event_pkey` | 0 rows → duplicate: `2xx`, no-op (W2) | F13 |
| Make the order due | Ordering / doorbell | Same transaction as the event | `JdbcClient` | `UPDATE ordering.orders SET next_check_at = ?, updated_at = ? WHERE id = ? AND status <> 'CONFIRMED'` (payment events); without the status test for refund events | 0 or 1 row; `orders_pkey` | No order lock; the job's lease and the guarded changes keep it safe | F15; EC68 |

## 6. Reads

| Use case | Service/owner | Transaction | JPA operation | Equivalent raw SQL | Cardinality/index | Lock/concurrency | Evidence trigger |
|---|---|---|---|---|---|---|---|
| Resolve the customer | Ordering / `CustomerIdResolver` (I1) | Read-only, before the use case | JPA | `SELECT 1 FROM devcustomer.customer WHERE id = ?` through the `CustomerDirectory` port | 0 or 1 row; primary key | No lock. 0 rows → `400 invalid-request` (`X-Customer-Id`, `UNKNOWN`). Replaced by token verification in I4 | Unknown-customer test |
| Read one order | Ordering / reads | Read-only, REPEATABLE READ: one snapshot | `JdbcClient` | `SELECT ... FROM ordering.orders WHERE id = ? AND customer_id = ?`; `SELECT ... FROM ordering.order_line WHERE order_id = ? ORDER BY sku`; refunds through `payment`; `paymentInProgress` through the `payment` port: `SELECT live FROM payment.payment_attempt WHERE order_id = ?` (no row → `false`). Line names are stored on `order_line` (A21); no catalog call | A few rows; primary keys | No lock. 0 orders → `404` | `503` when the database is down (EC82); another-customer `404` test |
| Order history | Ordering / reads | Read-only, REPEATABLE READ: one snapshot for the three history queries | `JdbcClient` | `SELECT id, order_number, status, cancel_reason, total_amount, currency, created_at FROM ordering.orders WHERE customer_id = ? [AND id < ?] ORDER BY id DESC LIMIT ?` (limit = page + 1, to set `hasMore`) | Up to 51 rows; `orders_customer_history` | No lock | `EXPLAIN` with many customers; a page boundary test |
| History preview lines (batch) | Ordering / reads | Same snapshot | `JdbcClient` | `SELECT order_id, sku, product_name, quantity, line_count, item_count FROM (SELECT order_id, sku, product_name, quantity, row_number() OVER w AS rn, count(*) OVER w AS line_count, sum(quantity) OVER w AS item_count FROM ordering.order_line WHERE order_id = ANY (?) WINDOW w AS (PARTITION BY order_id ORDER BY sku ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING)) t WHERE rn <= 3` | Reads at most 50 lines × 50 orders; returns at most 150 rows; `order_line_pkey` ranges | No lock. One query per page, never one per order (no N+1). Names come from `order_line` (A21) | A page with orders of 1, 3 and 5 lines |
| History refund status (batch) | Payment / reads (port called by ordering) | Same snapshot | `JdbcClient` | `SELECT DISTINCT ON (a.order_id) a.order_id, r.status FROM payment.refund r JOIN payment.payment_attempt a ON a.id = r.payment_attempt_id WHERE a.order_id = ANY (?) ORDER BY a.order_id, r.created_at DESC, r.id DESC` | One row per order: its newest refund (the schema allows several); `payment_attempt_one_per_order`, `refund_payment_attempt` | No lock. The join stays inside `payment` | A page with a refunded order |
| Notifications of a customer | Notification / reads | Read-only | JPA | `SELECT id, order_id, order_number, type, created_at, read_at FROM notification.notification WHERE customer_id = ? [AND id < ?] ORDER BY id DESC LIMIT ?` | Up to page + 1 rows; `notification_customer` | No lock. `order_number` is stored on the row (A22), so the bell never reads `ordering` | — |
| Unread count | Notification / reads | Same read | JPA | `SELECT count(*) FROM notification.notification WHERE customer_id = ? AND read_at IS NULL` | One row; `notification_customer` range, then a heap check of `read_at` | No lock. A customer has few notifications in I1; a partial index `WHERE read_at IS NULL` waits for evidence | — |
| Mark a notification read | Notification / write | Read-write | JPA | `UPDATE notification.notification SET read_at = ? WHERE id = ? AND customer_id = ? AND read_at IS NULL`; on 0 rows: `SELECT 1 FROM notification.notification WHERE id = ? AND customer_id = ?` | 0 or 1 row; `notification_pkey` | Guarded: a repeat keeps the first `read_at`. 0 rows and no row found → `404`; 0 rows and found → already read, `204` | Repeat and another-customer tests |
| Advisory availability of SKUs | Inventory / availability | Read-only | `JdbcClient` | `SELECT sku, on_hand - reserved AS available FROM inventory.stock_item WHERE sku = ANY (?)` | One row per SKU; `stock_item_pkey` | No lock; advisory only | — |
| Dev stock view | Inventory / dev-ui | Read-only | `JdbcClient` | `SELECT sku, on_hand, reserved, on_hand - reserved AS available FROM inventory.stock_item ORDER BY sku` | Every SKU (a few seed rows); `stock_item_pkey` | No lock. Unbounded: dev only | — |
| Dev product list | Dev catalog / dev-ui | Read-only | JPA for the products; `JdbcClient` for the availability | `SELECT sku, name, unit_price_amount, currency FROM devcatalog.product ORDER BY sku`, then "Advisory availability of SKUs" for the same SKUs | Every product; `product_pkey`, then `stock_item_pkey` | No lock. Two queries, no cross-schema join. Unbounded: dev only | — |
| Dev customer list | Dev customer / dev-ui | Read-only | JPA | `SELECT id, display_name FROM devcustomer.customer ORDER BY display_name` | Every customer; sequential scan of a few seed rows | No lock. Unbounded: dev only | — |
| Dev order view | Ordering + payment / dev-ui | Read-only, REPEATABLE READ: one snapshot | `JdbcClient` | The "Read one order" queries without `customer_id`; `SELECT * FROM payment.payment_attempt WHERE order_id = ?`; `SELECT r.* FROM payment.refund r JOIN payment.payment_attempt a ON a.id = r.payment_attempt_id WHERE a.order_id = ? ORDER BY r.created_at, r.id` (through the `payment` port). The journal comes from stripe-mock over HTTP, not the database | A few rows; primary keys, `payment_attempt_one_per_order`, `refund_payment_attempt` | No lock. 0 orders → `404` | F17, F34 (b) checks in the dev view |
| Dev expiry change | Ordering + inventory / dev-ui | Read-write, one transaction | `JdbcClient` | "Lock the order (internal)"; "Find the attempt of an order"; then `UPDATE ordering.orders SET expires_at = ?, next_check_at = ?, updated_at = ? WHERE id = ?` and `UPDATE inventory.stock_reservation SET expires_at = ?, updated_at = ? WHERE order_id = ? AND status = 'ACTIVE'` (the copy for reading) | 1 order row; its reservation rows; `stock_reservation_pkey` | Under the order lock. `409` unless the order is `AWAITING_PAYMENT`, has no live attempt, and the new `expires_at` is earlier than the current one | EC76; F04 demo |

## 7. Gauges and alerts

| Use case | Service/owner | Transaction | JPA operation | Equivalent raw SQL | Cardinality/index | Lock/concurrency | Evidence trigger |
|---|---|---|---|---|---|---|---|
| Oldest non-final order | Ordering / metrics | Read-only | `JdbcClient` | `SELECT min(created_at) FROM ordering.orders WHERE status IN ('AWAITING_PAYMENT', 'PAYMENT_UNKNOWN')` | 1 row; `orders_open_created_at` (partial, index-only) | No lock | `EXPLAIN` in `schema.md`, section 12 |
| Oldest live attempt; "Payment unresolved" | Payment / metrics | Read-only | `JdbcClient` | `SELECT min(created_at) FROM payment.payment_attempt WHERE live` | 1 row; `payment_attempt_live_created_at` (partial, index-only) | No lock. Write `live` as a literal, not a bind parameter | F11, F12 |
| "Refund unresolved" | Payment / metrics | Read-only | `JdbcClient` | `SELECT min(created_at) FROM payment.refund WHERE status = 'PENDING'` | 1 row; `refund_pending_created_at` | No lock | EC59 |
| Most overdue order; "Orders overdue" | Ordering / metrics | Read-only | `JdbcClient` | `SELECT min(next_check_at) FROM ordering.orders WHERE next_check_at <= ?` | 1 row, or `NULL` when nothing is due; `orders_due` (partial, index-only) | No lock | A slow provider; `EXPLAIN` in `lld.md`, section 20 |
| Live attempts over the limit | Payment / metrics | Read-only | `JdbcClient` | `SELECT count(*) FROM payment.payment_attempt WHERE live AND created_at <= ?` | 1 row; `payment_attempt_live_created_at` | No lock | F12 |
| Live attempts that passed the limit since the last check | Payment / alerts | Read-only | `JdbcClient` | `SELECT id, order_id FROM payment.payment_attempt WHERE live AND created_at <= ? AND created_at > ? ORDER BY created_at` | Few rows; `payment_attempt_live_created_at` | No lock. The second value is the limit of the last check, so each attempt is reported once | F12 |
| Pending refunds over the limit, and those that passed it since the last check | Payment / alerts | Read-only | `JdbcClient` | The same two queries on `payment.refund` with `status = 'PENDING'` | Few rows; `refund_pending_created_at` | No lock | EC59 |
| Failed refunds not handled | Payment / metrics | Read-only | `JdbcClient` | `SELECT count(*) FROM payment.refund WHERE status = 'FAILED' AND failure_handled_at IS NULL` | Few rows; table scan is fine while refunds are few | No lock | F22 |
| Close a failed refund | A person, by hand | One statement | — | `UPDATE payment.refund SET failure_handled_at = now(), updated_at = now() WHERE id = ? AND status = 'FAILED' AND failure_handled_at IS NULL` | 0 or 1 row; `refund_pkey` | Guarded. It only removes the case from the gauge; the remedy is map fog | F22 |

## 8. Cleanup

| Use case | Service/owner | Transaction | JPA operation | Equivalent raw SQL | Cardinality/index | Lock/concurrency | Evidence trigger |
|---|---|---|---|---|---|---|---|
| Delete old checkout records | Ordering / cleanup job | One short transaction per batch | `JdbcClient` | `DELETE FROM ordering.checkout_request WHERE (customer_id, checkout_key) IN (SELECT customer_id, checkout_key FROM ordering.checkout_request WHERE created_at < ? ORDER BY created_at LIMIT 500)` | Up to 500 rows; `checkout_request_created_at`, then the primary key | Row locks for one batch only | Batch test with 24-hour-old rows |
| Delete old provider events | Payment / cleanup job | Same pattern | `JdbcClient` | `DELETE FROM payment.provider_event WHERE event_id IN (SELECT event_id FROM payment.provider_event WHERE received_at < ? ORDER BY received_at LIMIT 500)` | Up to 500 rows; `provider_event_received_at` | Same | Same |

## 9. Test and verification only

These read across schemas, so the application never runs them.

| Use case | Service/owner | Transaction | JPA operation | Equivalent raw SQL | Cardinality/index | Lock/concurrency | Evidence trigger |
|---|---|---|---|---|---|---|---|
| Schema boundary check | Tests (S1) | Read-only | JDBC | `SELECT ... FROM pg_constraint c JOIN pg_class f ON f.oid = c.conrelid JOIN pg_class t ON t.oid = c.confrelid WHERE c.contype = 'f' AND f.relnamespace <> t.relnamespace` | Expect 0 rows | No lock | Every build |
| Orphan check | Tests, `./dev verify` | Read-only | JDBC | See [`schema.md`, section 3](schema.md#what-we-give-up-and-how-it-is-covered) | Expect 0 rows | No lock | After every fault scenario |
| Reserved counter audit | Allowed-combinations helper | Read-only | JDBC | `SELECT s.sku FROM inventory.stock_item s LEFT JOIN (SELECT sku, sum(quantity) q FROM inventory.stock_reservation WHERE status = 'ACTIVE' GROUP BY sku) r USING (sku) WHERE s.reserved <> coalesce(r.q, 0)` | Expect 0 rows; `stock_reservation_active_sku` | No lock | After every fault scenario |

## 10. Platform

| Use case | Service/owner | Transaction | JPA operation | Equivalent raw SQL | Cardinality/index | Lock/concurrency | Evidence trigger |
|---|---|---|---|---|---|---|---|
| Readiness database probe | Order processing / platform | Driver-managed read-only probe | Actuator datasource health indicator | `SELECT 1` | One row; no application index | No application lock | Fail readiness when `order_processing` is unavailable (HLD section 7) |
| Set and undo a savepoint | Order processing / platform `Savepoint` | Inside the read-write transaction of the caller | None; `JdbcClient` | `SAVEPOINT reserve_lines`; `ROLLBACK TO SAVEPOINT reserve_lines` | No rows read; no index | The rollback releases the row locks that were taken after the savepoint | The writes before the savepoint commit, and the later ones do not |
