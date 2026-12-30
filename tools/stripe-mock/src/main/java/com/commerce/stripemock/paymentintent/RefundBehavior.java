package com.commerce.stripemock.paymentintent;

/** What a refund of a charge does after its {@code 200} (api.md, section 4). The card of the charge decides it. */
public enum RefundBehavior {
    /** {@code succeeded} at once, and never changes. */
    AT_ONCE,
    /** {@code succeeded} first, then {@code failed}. */
    FAILS_LATER,
    /** {@code pending} first, then {@code succeeded}. */
    SETTLES_LATER
}
