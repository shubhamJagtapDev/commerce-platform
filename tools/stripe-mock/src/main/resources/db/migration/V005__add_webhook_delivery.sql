ALTER TABLE stripe_mock.event
    ADD COLUMN delivery_status text NOT NULL DEFAULT 'pending'
        CONSTRAINT event_delivery_status CHECK (delivery_status IN ('pending', 'delivered', 'failed')),
    ADD COLUMN next_attempt_at timestamptz DEFAULT now(),
    ADD CONSTRAINT event_next_attempt_iff_pending
        CHECK ((delivery_status = 'pending') = (next_attempt_at IS NOT NULL));

-- The events from before this file. Without this line, the first start would send all of them.
UPDATE stripe_mock.event
SET delivery_status = 'delivered',
    next_attempt_at = NULL;

CREATE INDEX event_due ON stripe_mock.event (next_attempt_at) WHERE delivery_status = 'pending';

CREATE TABLE stripe_mock.webhook_delivery
(
    id           uuid PRIMARY KEY,
    event_id     text        NOT NULL REFERENCES stripe_mock.event (id),
    try_number   integer     NOT NULL
        CONSTRAINT webhook_delivery_try_number_positive CHECK (try_number >= 1),
    attempted_at timestamptz NOT NULL,
    reply_status smallint
        CONSTRAINT webhook_delivery_reply_status CHECK (reply_status BETWEEN 100 AND 599),
    failure      text
        CONSTRAINT webhook_delivery_failure CHECK (failure IN ('timeout', 'connection_error')),
    CONSTRAINT webhook_delivery_try_unique UNIQUE (event_id, try_number),
    CONSTRAINT webhook_delivery_reply_or_failure CHECK ((reply_status IS NULL) = (failure IS NOT NULL))
);
