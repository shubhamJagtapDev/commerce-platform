package com.commerce.stripemock.webhook;

import com.commerce.stripemock.platform.StripeMockProperties;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Sends one event to the webhook URL (api.md, section 5.2). */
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

    /**
     * Gives the status of the reply, also when it is an error status.
     *
     * @throws org.springframework.web.client.ResourceAccessException if no reply comes
     */
    int send(String storedBody) {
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
}
