package com.commerce.archfixtures.shared;

import org.springframework.util.StringUtils;

/** Breaks rule 4. */
class UsesSpring {
    final StringUtils utils = new StringUtils() {};
}
