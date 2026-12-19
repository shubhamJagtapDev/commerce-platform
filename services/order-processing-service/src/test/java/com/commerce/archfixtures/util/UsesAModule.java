package com.commerce.archfixtures.util;

import com.commerce.archfixtures.ordering.OrderingType;

/** Breaks rule 2: a package that the design does not know uses a module. */
class UsesAModule {
    final OrderingType order = new OrderingType();
}
