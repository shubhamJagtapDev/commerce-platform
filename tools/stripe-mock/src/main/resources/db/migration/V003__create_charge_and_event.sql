CREATE TABLE stripe_mock.charge
(
    id                text PRIMARY KEY
        CONSTRAINT charge_id_format CHECK (id ~ '^ch_[0-9A-Za-z]{24}$'),
    payment_intent_id text        NOT NULL REFERENCES stripe_mock.payment_intent (id),
    amount            bigint      NOT NULL
        CONSTRAINT charge_amount_positive CHECK (amount > 0),
    currency          char(3)     NOT NULL
        CONSTRAINT charge_currency_format CHECK (currency ~ '^[a-z]{3}$'),
    status            text        NOT NULL
        CONSTRAINT charge_status CHECK (status IN ('succeeded', 'failed')),
    payment_method    text        NOT NULL
        CONSTRAINT charge_payment_method_format CHECK (payment_method ~ '^pm_'),
    failure_code      text,
    decline_code      text,
    created_at        timestamptz NOT NULL,
    CONSTRAINT charge_intent_and_id UNIQUE (payment_intent_id, id),
    CONSTRAINT charge_failure_code_iff_failed CHECK ((status = 'failed') = (failure_code IS NOT NULL)),
    CONSTRAINT charge_decline_code_only_failed CHECK (decline_code IS NULL OR status = 'failed')
);

CREATE UNIQUE INDEX charge_one_success_per_intent
    ON stripe_mock.charge (payment_intent_id) WHERE status = 'succeeded';

ALTER TABLE stripe_mock.payment_intent
    ADD CONSTRAINT payment_intent_latest_charge_fk
        FOREIGN KEY (id, latest_charge_id) REFERENCES stripe_mock.charge (payment_intent_id, id);

CREATE TABLE stripe_mock.event
(
    id             text PRIMARY KEY
        CONSTRAINT event_id_format CHECK (id ~ '^evt_[0-9A-Za-z]{24}$'),
    type           text        NOT NULL
        CONSTRAINT event_type CHECK (type IN (
                                              'payment_intent.succeeded', 'payment_intent.payment_failed',
                                              'payment_intent.canceled',
                                              'refund.created', 'refund.updated', 'refund.failed')),
    scenario_label text,
    body           text        NOT NULL,
    created_at     timestamptz NOT NULL
);
