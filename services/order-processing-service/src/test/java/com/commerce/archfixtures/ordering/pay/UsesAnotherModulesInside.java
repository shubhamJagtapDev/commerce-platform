package com.commerce.archfixtures.ordering.pay;

import com.commerce.archfixtures.payment.attempt.PrivateToPayment;

/** Breaks rule 1. */
class UsesAnotherModulesInside {
    final PrivateToPayment inside = new PrivateToPayment();
}
