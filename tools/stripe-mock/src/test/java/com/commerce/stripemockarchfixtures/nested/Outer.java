package com.commerce.stripemockarchfixtures.nested;

import com.commerce.stripemockarchfixtures.nested.inner.Inner;
import org.jspecify.annotations.Nullable;

/** Half of a cycle with a package inside this one, on purpose. */
public class Outer {

    public @Nullable Inner inner;
}
