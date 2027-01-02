package com.commerce.stripemock.stripeapi;

import com.commerce.stripemock.platform.DatabaseTime;
import com.commerce.stripemock.platform.LogField;
import com.commerce.stripemock.platform.StripeApiVersion;
import com.commerce.stripemock.platform.StripeIds;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The outermost filter of /v1: it gives each call its {@code Request-Id} and writes its one log line (lld.md, section
 * 13). It sees every call, also a {@code 401} and a {@code 404}.
 */
@Slf4j
class StripeHeadersFilter extends OncePerRequestFilter {

    /** The request attribute with the {@code Instant} at which the call arrived. */
    static final String ARRIVED_AT = "stripe-mock.arrived-at";

    private final StripeIds stripeIds;
    private final Clock clock;

    StripeHeadersFilter(StripeIds stripeIds, Clock clock) {
        this.stripeIds = stripeIds;
        this.clock = clock;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        request.setAttribute(ARRIVED_AT, DatabaseTime.now(clock));
        String requestId = stripeIds.requestId();
        response.setHeader("Request-Id", requestId);
        response.setHeader("Stripe-Version", StripeApiVersion.CURRENT);
        request.setAttribute("Request-Id", requestId);

        try (MDC.MDCCloseable field = MDC.putCloseable(LogField.REQUEST_ID, requestId)) {
            filterChain.doFilter(request, response);
            log.info(
                    "{} {} key={} → {}",
                    request.getMethod(),
                    request.getRequestURI(),
                    request.getHeader("Idempotency-Key"),
                    response.getStatus());
        } finally {
            // StripeCalls sets it. The line above still needs it, so it ends here.
            MDC.remove(LogField.LABEL);
        }
    }
}
