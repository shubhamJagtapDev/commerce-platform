CREATE TABLE stripe_mock.journal_entry (
    id              uuid PRIMARY KEY,
    scenario_label  text NOT NULL,
    operation       text NOT NULL
        CONSTRAINT journal_entry_operation CHECK (operation IN (
            'payment_intent.create', 'payment_intent.confirm', 'payment_intent.retrieve', 'payment_intent.cancel',
            'refund.create', 'refund.retrieve', 'refund.list')),
    object_id       text,
    idempotency_key text,
    replayed        boolean NOT NULL,
    response_status smallint NOT NULL CONSTRAINT journal_entry_response_status CHECK (response_status BETWEEN 200 AND 599),
    fault_rule_id   uuid,
    occurred_at     timestamptz NOT NULL,
    CONSTRAINT journal_entry_replay_has_key CHECK (NOT replayed OR idempotency_key IS NOT NULL)
);

CREATE INDEX journal_entry_scenario ON stripe_mock.journal_entry (scenario_label, occurred_at, id);
CREATE INDEX event_scenario ON stripe_mock.event (scenario_label, created_at) WHERE scenario_label IS NOT NULL;
CREATE INDEX payment_intent_scenario ON stripe_mock.payment_intent (scenario_label) WHERE scenario_label IS NOT NULL;
CREATE INDEX refund_scenario ON stripe_mock.refund (scenario_label) WHERE scenario_label IS NOT NULL;
