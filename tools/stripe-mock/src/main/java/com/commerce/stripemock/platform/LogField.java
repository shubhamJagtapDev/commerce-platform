package com.commerce.stripemock.platform;

/** The names of the log fields (MDC) of stripe-mock. */
public final class LogField {

    public static final String REQUEST_ID = "requestId";

    /** The scenario label of the /v1 call, or of the event that is sent. */
    public static final String LABEL = "label";

    private LogField() {}
}
