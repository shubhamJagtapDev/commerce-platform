CREATE TABLE stripe_mock.refund
(
    id                          text PRIMARY KEY
        CONSTRAINT refund_id_format CHECK (id ~ '^re_[0-9A-Za-z]{24}$'),
    charge_id                   text        NOT NULL REFERENCES stripe_mock.charge (id),
    amount                      bigint      NOT NULL
        CONSTRAINT refund_amount_positive CHECK (amount > 0),
    status                      text        NOT NULL
        CONSTRAINT refund_status CHECK (status IN ('pending', 'succeeded', 'failed')),
    metadata                    jsonb       NOT NULL DEFAULT '{}'
        CONSTRAINT refund_metadata_object CHECK (jsonb_typeof(metadata) = 'object'),
    scenario_label              text,
    pending_reason              text
        CONSTRAINT refund_pending_reason CHECK (pending_reason IN ('insufficient_funds')),
    failure_reason              text,
    failure_balance_transaction text
        CONSTRAINT refund_failure_txn_format CHECK (failure_balance_transaction ~ '^txn_[0-9A-Za-z]{24}$'),
    auto_change_at              timestamptz,
    created_at                  timestamptz NOT NULL,
    CONSTRAINT refund_pending_reason_iff_pending
        CHECK ((status = 'pending') = (pending_reason IS NOT NULL)),
    CONSTRAINT refund_failure_reason_iff_failed
        CHECK ((status = 'failed') = (failure_reason IS NOT NULL)),
    CONSTRAINT refund_failure_txn_iff_failed
        CHECK ((status = 'failed') = (failure_balance_transaction IS NOT NULL)),
    CONSTRAINT refund_auto_change_by_status CHECK (
        CASE status
            WHEN 'pending' THEN auto_change_at IS NOT NULL
            WHEN 'succeeded' THEN true
            ELSE auto_change_at IS NULL
            END)
);

CREATE INDEX refund_charge ON stripe_mock.refund (charge_id);
CREATE INDEX refund_due ON stripe_mock.refund (auto_change_at) WHERE auto_change_at IS NOT NULL;
