package com.commerce.stripemock.webhook;

import com.commerce.stripemock.platform.DatabaseTime;
import com.commerce.stripemock.platform.StripeMockProperties;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/** Sends one event to the webhook URL (api.md, section 5.2). */
@Slf4j
@Component
class WebhookClient {
    private final StripeMockProperties.Webhook webhookSettings;
    private final Clock clock;
    private final RestClient restClient;

    WebhookClient(StripeMockProperties properties, Clock clock) {
        this.webhookSettings = properties.webhook();
        this.clock = clock;
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                // A 302 is a failed send. The event must not go to another address.
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(webhookSettings.connectTimeout())
                .build();
        JdkClientHttpRequestFactory httpRequestFactory = new JdkClientHttpRequestFactory(httpClient);
        httpRequestFactory.setReadTimeout(webhookSettings.replyTimeout());
        this.restClient =
                RestClient.builder().requestFactory(httpRequestFactory).build();
    }

    /** Never throws for a failed send. A failure is a normal result, and the sender decides what follows. */
    WebhookSendResult send(String eventId, String storedBody) {
        Instant attemptedAt = DatabaseTime.now(clock);
        try {
            int responseStatus = post(storedBody);
            return WebhookSendResult.replied(responseStatus, attemptedAt);
        } catch (ResourceAccessException noReply) {
            // The result keeps only the kind of failure. A closed port can have no message, so this logs the type too.
            log.warn("Response error for eventId:{} -> No reply: {}", eventId, String.valueOf(noReply.getCause()));
            return WebhookSendResult.noReply(failureOf(noReply), attemptedAt);
        }
    }

    /**
     * Gives the status of the reply, also when it is an error status.
     *
     * @throws ResourceAccessException if no reply comes
     */
    private int post(String storedBody) {
        // Signed and sent as the same bytes.
        byte[] requestBodyBytes = storedBody.getBytes(StandardCharsets.UTF_8);
        return restClient
                .post()
                .uri(webhookSettings.url())
                .header(HttpHeaders.CONTENT_TYPE, "application/json; charset=utf-8")
                .header(HttpHeaders.USER_AGENT, "Stripe/1.0 (+https://stripe.com/docs/webhooks)")
                .header(
                        "Stripe-Signature",
                        WebhookSignature.header(webhookSettings.signingSecret(), clock.instant(), requestBodyBytes))
                .body(requestBodyBytes)
                .exchangeForRequiredValue((_, reply) -> reply.getStatusCode().value());
    }

    /** The JDK timeout is not the top exception: {@code RestClient} puts its own exception around it. */
    private WebhookSendFailure failureOf(ResourceAccessException noReply) {
        // The top exception has the same type for a timeout and for a closed port. Look for the causes instead.
        for (Throwable cause = noReply; cause != null; cause = cause.getCause()) {
            if (cause instanceof HttpTimeoutException) {
                return WebhookSendFailure.TIMEOUT;
            }
        }
        // No timeout in the chain, for example a closed port or a connection that broke.
        return WebhookSendFailure.CONNECTION_ERROR;
    }
}
