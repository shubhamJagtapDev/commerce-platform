package com.commerce.archfixtures.inventory;

import com.commerce.archfixtures.util.Helper;

/** Breaks rule 2. */
class UsesAnUnknownPackage {
    final Helper helper = new Helper();
}
