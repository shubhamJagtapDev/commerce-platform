package com.commerce.archfixtures.ordering.pay;

import com.stripe.archfixture.FakeStripeType;

/** Breaks rule 3. */
class UsesStripe {
    final FakeStripeType stripe = new FakeStripeType();
}
