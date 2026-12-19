package com.commerce.archfixtures.ordering;

import com.commerce.archfixtures.faultinjection.FaultPoint;

/** Breaks rule 7. */
class UsesFaultInjection {
    final FaultPoint point = new FaultPoint();
}
