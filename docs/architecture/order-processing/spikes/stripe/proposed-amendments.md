# Proposed amendments to the I1 decision records

Status: the choices were accepted by the product owner on 2026-12-04. The decision records are now updated (refer PR #14). 
Reasons and alternatives: [README.md](README.md).

| Record | Change |
| --- | --- |
| DEC-003 item 2 | `StripeAdapter` uses the `stripe-java` SDK `31.2.0`. API version `2025-12-15.clover`. Set timeouts and retries explicitly. |
| DEC-003 item 7 | Send `capture_method=automatic_async`. It is still a one-step charge. |
| DEC-003 item 8 | The API takes one payment token. The adapter sends `ctoken_*` as `confirmation_token` and `pm_*` as `payment_method`. |
| DEC-004 rule 5 | After a decline, cancel the PaymentIntent. |
| DEC-004 rule 6 | Add `SUCCEEDED` -> `FAILED`, with the same alert and gauge. Replace the reason for no retry: "A same-key replay returns the saved first reply. A new key is refused with 400." |
| DEC-005 rule 4 | For refund events, find the order by the saved PaymentIntent ID. |
| DEC-005 rule 9 | Create without confirm, save the ID, then confirm. Replay only a lost create. After a lost confirm, retrieve. |
| DEC-005 rules 1 and 10 | A refund webhook makes the order due; `recover` retrieves the refund and applies `SUCCEEDED` -> `FAILED`. |

The wording for a missed refund webhook and for a saved `500` is open. See "Open points" in the README.
