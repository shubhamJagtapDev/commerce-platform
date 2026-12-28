CREATE TABLE stripe_mock.idempotency_record
(
    api_key_hash    bytea       NOT NULL
        CONSTRAINT idempotency_record_api_key_hash_length CHECK (octet_length(api_key_hash) = 32),
    idempotency_key text        NOT NULL
        CONSTRAINT idempotency_record_key_length CHECK (length(idempotency_key) BETWEEN 1 AND 255),
    request_hash    bytea       NOT NULL
        CONSTRAINT idempotency_record_request_hash_length CHECK (octet_length(request_hash) = 32),
    request_id      text        NOT NULL
        CONSTRAINT idempotency_record_request_id_format CHECK (request_id ~ '^req_[0-9A-Za-z]{14}$'),
    response_status smallint
        CONSTRAINT idempotency_record_response_status CHECK (response_status BETWEEN 200 AND 599),
    response_body   text,
    created_at      timestamptz NOT NULL,
    PRIMARY KEY (api_key_hash, idempotency_key),
    CONSTRAINT idempotency_record_reply_complete
        CHECK ((response_status IS NULL) = (response_body IS NULL))
);

CREATE INDEX idempotency_record_created_at ON stripe_mock.idempotency_record (created_at);
