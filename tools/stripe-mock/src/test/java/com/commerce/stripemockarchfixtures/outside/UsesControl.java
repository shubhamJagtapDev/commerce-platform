package com.commerce.stripemockarchfixtures.outside;

import com.commerce.stripemockarchfixtures.control.ControlClass;

/** Breaks the rule on purpose. */
public class UsesControl {

    public ControlClass control() {
        return new ControlClass();
    }
}
