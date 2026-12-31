CREATE TABLE stripe_mock.payment_intent
(
    id                  text PRIMARY KEY
        CONSTRAINT payment_intent_id_format CHECK (id ~ '^pi_[0-9A-Za-z]{24}$'),
    amount              bigint      NOT NULL
        CONSTRAINT payment_intent_amount_positive CHECK (amount > 0),
    currency            char(3)     NOT NULL
        CONSTRAINT payment_intent_currency_format CHECK (currency ~ '^[a-z]{3}$'),
    status              text        NOT NULL
        CONSTRAINT payment_intent_status CHECK (status IN
                                                ('requires_payment_method', 'requires_action', 'succeeded',
                                                 'canceled')),
    capture_method      text        NOT NULL
        CONSTRAINT payment_intent_capture_method CHECK (capture_method IN ('automatic', 'automatic_async')),
    redirects_allowed   boolean     NOT NULL,
    metadata            jsonb       NOT NULL DEFAULT '{}'
        CONSTRAINT payment_intent_metadata_object CHECK (jsonb_typeof(metadata) = 'object'),
    scenario_label      text GENERATED ALWAYS AS
        (coalesce(metadata ->> 'scenario', metadata ->> 'order_id')) STORED,
    latest_charge_id    text,
    canceled_at         timestamptz,
    cancellation_reason text
        CONSTRAINT payment_intent_cancellation_reason CHECK (cancellation_reason IN
                                                             ('duplicate', 'fraudulent', 'requested_by_customer',
                                                              'abandoned')),
    created_at          timestamptz NOT NULL,
    CONSTRAINT payment_intent_canceled_at_iff_canceled
        CHECK ((status = 'canceled') = (canceled_at IS NOT NULL)),
    CONSTRAINT payment_intent_reason_only_canceled
        CHECK (cancellation_reason IS NULL OR status = 'canceled'),
    CONSTRAINT payment_intent_succeeded_has_charge
        CHECK (status <> 'succeeded' OR latest_charge_id IS NOT NULL)
);
