package com.commerce.stripemock.webhook;

/**
 * The two places where phase 2 stands around a webhook send (lld.md, section 7.2). Both run in a transaction of the
 * sender, so what the hook writes commits together with the event.
 *
 * <p>A method should not throw. That undoes its transaction, and the sender finds the event again: after a failed {@link
 * #shouldSend} in the next run, before all later events, and after a failed {@link #afterSend} when the lease ends, with
 * no row for the send.
 */
public interface DeliveryHook {

    /**
     * Before the send, in the transaction that claims the event. If the answer is {@code false}, the hook must first
     * make the event final or due later. If not, the sender finds the same event again at once.
     */
    boolean shouldSend(Event event);

    /**
     * After the send, in the transaction that records the result. The sender has already changed the event, and the hook
     * may change it again.
     */
    void afterSend(Event event, WebhookSendResult result);
}
