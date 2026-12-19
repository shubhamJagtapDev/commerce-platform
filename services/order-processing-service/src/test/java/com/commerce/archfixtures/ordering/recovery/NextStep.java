package com.commerce.archfixtures.ordering.recovery;

import org.springframework.util.StringUtils;

/** Breaks rule 4 from a nested type, as a step record of the sealed interface could. */
interface NextStep {

    record Retry(StringUtils utils) implements NextStep {}
}
