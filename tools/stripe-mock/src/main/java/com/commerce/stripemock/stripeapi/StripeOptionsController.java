package com.commerce.stripemock.stripeapi;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

/** Spring answers {@code OPTIONS} on a known path with {@code 200}. Stripe gives a wrong method a {@code 404}. */
@RestController
class StripeOptionsController {

    @RequestMapping(path = "/v1/**", method = RequestMethod.OPTIONS)
    void options(HttpServletRequest request) {
        throw StripeException.unknownUrl(request.getMethod(), request.getRequestURI());
    }
}
