package com.commerce.stripemock.webhook;

import com.commerce.stripemock.platform.StripeApiVersion;
import com.commerce.stripemock.stripeapi.EventCaller;
import java.time.Instant;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/** The event body (api.md, section 5.1). The order of the components is the order of the JSON fields. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
record EventReply(
        String id,
        String object,
        String apiVersion,
        long created,
        Data data,
        boolean livemode,
        int pendingWebhooks,
        Request request,
        EventType type) {

    /** The object, not its text: a text would become a JSON string with {@code \"} in it. */
    record Data(Object object) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record Request(@Nullable String id, @Nullable String idempotencyKey) {}

    static EventReply of(String id, EventType type, Object dataObject, EventCaller caller, Instant createdAt) {
        return new EventReply(
                id,
                "event",
                StripeApiVersion.CURRENT,
                createdAt.getEpochSecond(),
                new Data(dataObject),
                false,
                1,
                new Request(caller.requestId(), caller.idempotencyKey()),
                type);
    }
}
