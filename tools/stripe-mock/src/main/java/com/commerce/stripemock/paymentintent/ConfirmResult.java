package com.commerce.stripemock.paymentintent;

/** What a confirm with a {@link TestCard} does (api.md, section 4). */
enum ConfirmResult {
    SUCCEEDS,
    DECLINES,
    REQUIRES_ACTION
}
