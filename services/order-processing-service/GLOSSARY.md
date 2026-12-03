# Ordering

This context turns a customer's checkout into a confirmed, paid order without overselling stock or losing track of money.

## Language

### Buying

**Checkout**:
A customer's request to buy a set of lines. One checkout has one idempotency key that every retry reuses.
_Avoid_: Purchase, place-order request

**Order**:
The durable record that a checkout creates. It holds the price snapshot the customer agreed to.
_Avoid_: Purchase, transaction

**Order number**:
The short code a customer and support staff use to refer to an order.
_Avoid_: Order ID, reference

**Order line**:
One SKU and quantity on an order, with its unit price snapshot.
_Avoid_: Item, cart item

### Stock

**Stock reservation**:
A time-limited claim on units for one pending order.
_Avoid_: Hold, booking, inventory check

**Stock allocation**:
Units committed to a confirmed order.
_Avoid_: Reservation, deduction

### Money

**Payment attempt**:
One try to collect money for an order, with its own provider idempotency key. An order can have several payment attempts.
_Avoid_: Payment, charge, transaction

**Payment provider**:
The outside system that moves money, such as Stripe.
_Avoid_: Payment service, payment gateway

**Refund**:
Money returned to the customer against one successful payment attempt, for all or part of its amount.
_Avoid_: Reversal, chargeback

**Reconciliation**:
Comparing our payment attempts with the payment provider's records to settle outcomes we do not know.
_Avoid_: Sync, payment check

### Recovery

**Compensation**:
The action that undoes a completed step, such as releasing a stock reservation or refunding a payment attempt.
_Avoid_: Rollback, reversal
