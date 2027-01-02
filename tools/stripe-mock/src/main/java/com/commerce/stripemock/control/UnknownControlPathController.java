package com.commerce.stripemock.control;

import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Spring prefers the exact paths of the other controllers, so this one gets only an unknown path or method. Without it,
 * the caller would get the error body of Stripe.
 */
@Hidden
@RestController
class UnknownControlPathController {

    @RequestMapping("/_control/**")
    void unknown() {
        throw new ControlPathNotFoundException();
    }
}
