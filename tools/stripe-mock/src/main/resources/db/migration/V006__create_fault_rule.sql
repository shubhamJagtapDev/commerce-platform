CREATE TABLE stripe_mock.fault_rule (
    id            uuid PRIMARY KEY,
    scenario      text NOT NULL CONSTRAINT fault_rule_scenario_length CHECK (length(scenario) BETWEEN 1 AND 500),
    operation     text NOT NULL
        CONSTRAINT fault_rule_operation CHECK (operation IN (
            'payment_intent.create', 'payment_intent.confirm', 'payment_intent.retrieve', 'payment_intent.cancel',
            'refund.create', 'refund.retrieve', 'refund.list',
            'webhook.payment_intent.succeeded', 'webhook.payment_intent.payment_failed',
            'webhook.payment_intent.canceled', 'webhook.refund.created', 'webhook.refund.updated',
            'webhook.refund.failed')),
    action_type   text NOT NULL
        CONSTRAINT fault_rule_action_type CHECK (action_type IN ('delay', 'error', 'drop', 'duplicate')),
    action_phase  text CONSTRAINT fault_rule_action_phase CHECK (action_phase IN ('before_processing', 'after_processing')),
    action_millis integer CONSTRAINT fault_rule_action_millis_positive CHECK (action_millis > 0),
    action_status smallint CONSTRAINT fault_rule_action_status CHECK (action_status IN (400, 403, 429, 500)),
    action_code   text,
    action_count  integer CONSTRAINT fault_rule_action_count_positive CHECK (action_count > 0),
    times         integer NOT NULL CONSTRAINT fault_rule_times_positive CHECK (times >= 1),
    remaining     integer NOT NULL,
    created_at    timestamptz NOT NULL,
    CONSTRAINT fault_rule_remaining_range CHECK (remaining BETWEEN 0 AND times),
    CONSTRAINT fault_rule_action_shape CHECK (
        CASE action_type
            WHEN 'delay' THEN
                action_millis IS NOT NULL AND action_status IS NULL AND action_code IS NULL AND action_count IS NULL
                AND (action_phase IS NOT NULL) = (operation NOT LIKE 'webhook.%')
            WHEN 'error' THEN
                operation NOT LIKE 'webhook.%' AND action_status IS NOT NULL
                AND action_phase IS NULL AND action_millis IS NULL AND action_count IS NULL
                AND (action_code IS NULL OR action_status IN (400, 403))
            WHEN 'drop' THEN
                operation LIKE 'webhook.%' AND action_phase IS NULL AND action_millis IS NULL
                AND action_status IS NULL AND action_code IS NULL AND action_count IS NULL
            ELSE -- duplicate
                operation LIKE 'webhook.%' AND action_count IS NOT NULL AND action_phase IS NULL
                AND action_millis IS NULL AND action_status IS NULL AND action_code IS NULL
        END)
);

CREATE INDEX fault_rule_match ON stripe_mock.fault_rule (scenario, operation, created_at, id) WHERE remaining > 0;
