package com.commerce.stripemock.platform;

import java.security.SecureRandom;
import org.springframework.stereotype.Component;

/**
 * Wire IDs: a prefix and random base62 characters
 */
@Component
public class StripeIds {
    private static final String BASE62 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    private static final int REQUEST_RANDOM_TEXT_LEN = 14;
    private static final int STRIPE_OBJECT_RANDOM_TEXT_LEN = 24;
    private final SecureRandom random = new SecureRandom();

    public String requestId() {
        return "req_" + randomText(REQUEST_RANDOM_TEXT_LEN);
    }

    public String paymentIntent() {
        return "pi_" + randomText(STRIPE_OBJECT_RANDOM_TEXT_LEN);
    }

    public String charge() {
        return "ch_" + randomText(STRIPE_OBJECT_RANDOM_TEXT_LEN);
    }

    public String refund() {
        return "re_" + randomText(STRIPE_OBJECT_RANDOM_TEXT_LEN);
    }

    /** Stripe makes a balance transaction when the money of a failed refund comes back. Here it is only an ID. */
    public String balanceTransaction() {
        return "txn_" + randomText(STRIPE_OBJECT_RANDOM_TEXT_LEN);
    }

    public String event() {
        return "evt_" + randomText(STRIPE_OBJECT_RANDOM_TEXT_LEN);
    }

    private String randomText(int length) {
        StringBuilder text = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            text.append(BASE62.charAt(random.nextInt(BASE62.length())));
        }
        return text.toString();
    }
}
