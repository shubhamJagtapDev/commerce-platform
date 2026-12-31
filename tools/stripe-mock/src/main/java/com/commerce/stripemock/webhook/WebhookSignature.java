package com.commerce.stripemock.webhook;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Makes the {@code Stripe-Signature} header (DEC-007, decision 16). */
final class WebhookSignature {
    private static final String ALGORITHM = "HmacSHA256";

    private WebhookSignature() {}

    /**
     * Signs {@code t + "." + body}. {@code sentAt} is the time of this send, because a receiver refuses an old time.
     * {@code body} must be the exact byte array that is sent: one different byte makes the signature wrong.
     */
    static String header(String signingSecret, Instant sentAt, byte[] body) {
        long time = sentAt.getEpochSecond();
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(signingSecret.getBytes(StandardCharsets.UTF_8), ALGORITHM));
            mac.update((time + ".").getBytes(StandardCharsets.UTF_8));
            return "t=" + time + ",v1=" + HexFormat.of().formatHex(mac.doFinal(body));

        } catch (GeneralSecurityException e) {
            // Every Java platform must have HmacSHA256.
            throw new IllegalStateException(e);
        }
    }
}
