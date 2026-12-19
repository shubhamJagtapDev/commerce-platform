package com.commerce.archfixtures.payment;

import com.commerce.archfixtures.ordering.OrderingType;

/** Breaks rule 2: payment never depends on ordering. */
class UsesOrdering {
    final OrderingType order = new OrderingType();
}
