package com.commerce.stripemock.webhook;

import org.springframework.stereotype.Component;

/** Every due event is sent, and its result stays as it is. Slice 119-4 replaces this class with the webhook fault rules (lld.md, section 7). */
@Component
class NoDeliveryHook implements DeliveryHook {

    @Override
    public boolean shouldSend(Event event) {
        return true;
    }

    @Override
    public void afterSend(Event event, WebhookSendResult result) {}
}
