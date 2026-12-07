# ORD-I1-DEC-001 — Scope and iteration ladder

> **Status:** Accepted by the product owner, 2026-12-03
> **Amended:** 2026-12-07, rule 10, during COM-101: manual capture is an I3 **extension**, not a mandatory I3 target. The product owner's goal for I3 is Kafka, producers and consumers, and event-driven design.
> **Context:** Order processing wayfinder charting session. The [reference pipeline](../reference%20order%20pipeline.md) and the product owner's raw notes on iterations (not kept in the repository) are inputs, not requirements.

Order processing is built in iterations. Each iteration adds one kind of force. Each move to the next iteration is justified by a **trigger scenario** and an **honesty line**.

```mermaid
flowchart LR
    I1["I1 Modular monolith<br/>transactional correctness"] --> I2["I2 Services over HTTP<br/>partial failure, resilience,<br/>observability platform"]
    I2 --> I3["I3 Broker + outbox<br/>choreographed saga<br/>email, shipping, invoice"]
    I3 --> I4["I4 Temporal<br/>orchestrated saga"]
    I4 --> I5["I5 Load and fault hardening<br/>hot SKU, rate limits, caching"]
    I5 --> I6["I6 Security<br/>identity, authorization,<br/>service-to-service trust"]
```

## Decisions

| # | Decision |
| --- | --- |
| 1 | This wayfinder map ends at a hand-off-ready **I1 build spec** plus an iteration roadmap. I2 to I6 each get their own map and grilling session. |
| 2 | The saga exists from I1: in-process orchestration (I1), orchestration over HTTP (I2), choreography over a broker (I3), orchestration in Temporal (I4). |
| 3 | Each transition has a **trigger scenario**: a deliberate fault or force, shown as a test or demo against the current iteration. The same scenario runs again after the move. |
| 4 | Each transition has an **honesty line**: if the current iteration would be fine in production at realistic scale, the roadmap says so and calls the move a learning goal. |
| 5 | Fault scenarios form one carried-forward suite with a scorecard (better, same, worse per iteration). New failure modes that an iteration adds are recorded too. |
| 6 | The code lives in this monorepo as `services/order-processing-service` with its own PostgreSQL database. It is not wired to the gateway or Keycloak. |
| 7 | Modules inside the monolith: `ordering`, `inventory`, `payment`, `notification`, `devcustomer`, `devcatalog`. Architecture tests enforce the boundaries. |
| 8 | No authentication or authorization until I6. Every trust assumption goes into the [security seams register](../security-seams.md). |
| 9 | I1 includes **in-app notifications only**. Email, Shipping (with a fake shipment provider) and Invoice arrive in I3 as consumers of `OrderConfirmed`. I3 Notification becomes a separate service with its own database. |
| 10 | I1 uses automatic capture. I3 keeps automatic capture. Manual capture (capture at shipment, with voids, authorisation expiry and capture failure) is an optional **I3 extension**, not a mandatory target: I3's goal is the broker, producers, consumers and event-driven design. |

## Costs

| # | Cost | Why it is accepted |
| --- | --- | --- |
| 1 | I1 already carries saga logic, a recovery job and reconciliation | A payment provider is remote even in a monolith. Without these, a lost reply loses money. |
| 2 | Microservices, a broker and Temporal are partly learning goals | The honesty line records this instead of hiding it. |
| 3 | In-app notification in the confirm transaction couples two modules to one database | It is correct in I1. Its break in I2 is a planned trigger scenario. |
