package com.commerce.stripemock.stripeapi;

import com.commerce.stripemock.platform.LogField;
import com.commerce.stripemock.platform.StripeIds;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The outermost filter of /v1: it gives each call its {@code Request-Id} and writes its one log line (lld.md, section
 * 13). It sees every call, also a {@code 401} and a {@code 404}.
 */
@Slf4j
class StripeHeadersFilter extends OncePerRequestFilter {

    private static final String STRIPE_API_VERSION = "2025-12-15.clover";

    private final StripeIds stripeIds;

    StripeHeadersFilter(StripeIds stripeIds) {
        this.stripeIds = stripeIds;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String requestId = stripeIds.requestId();
        response.setHeader("Request-Id", requestId);
        response.setHeader("Stripe-Version", STRIPE_API_VERSION);
        request.setAttribute("Request-Id", requestId);

        try (MDC.MDCCloseable field = MDC.putCloseable(LogField.REQUEST_ID, requestId)) {
            filterChain.doFilter(request, response);
            log.info(
                    "{} {} key={} → {}",
                    request.getMethod(),
                    request.getRequestURI(),
                    request.getHeader("Idempotency-Key"),
                    response.getStatus());
        }
    }
}
