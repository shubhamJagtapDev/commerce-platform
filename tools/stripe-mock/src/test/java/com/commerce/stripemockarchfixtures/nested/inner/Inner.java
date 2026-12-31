package com.commerce.stripemockarchfixtures.nested.inner;

import com.commerce.stripemockarchfixtures.nested.Outer;
import org.jspecify.annotations.Nullable;

/** Half of a cycle, on purpose. */
public class Inner {

    public @Nullable Outer outer;
}
