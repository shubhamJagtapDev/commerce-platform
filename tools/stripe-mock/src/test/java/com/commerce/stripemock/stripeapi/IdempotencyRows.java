package com.commerce.stripemock.stripeapi;

import com.commerce.stripemock.support.StripeMockTestApplication;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Reads and writes {@code idempotency_record} as schema.md 2.1 describes it, without the code of stripe-mock. */
final class IdempotencyRows {

    private final StripeMockTestApplication stripeMock;

    IdempotencyRows(StripeMockTestApplication stripeMock) {
        this.stripeMock = stripeMock;
    }

    /** A call that still runs, or that a stop cut. {@code hashedText} is the text of api.md 2.5. */
    void insertClaim(String key, String hashedText) {
        stripeMock.jdbc().sql("""
                        insert into stripe_mock.idempotency_record
                               (api_key_hash, idempotency_key, request_hash, request_id, created_at)
                        values (?, ?, ?, 'req_00000000000001', now())
                        """).params(apiKeyHash(), key, sha256(hashedText)).update();
    }

    void insertSavedReplies(String keyPrefix, int count, String age) {
        stripeMock
                .jdbc()
                .sql("""
                        insert into stripe_mock.idempotency_record
                               (api_key_hash, idempotency_key, request_hash, request_id, response_status,
                                response_body, created_at)
                        select ?, ? || number, ?, 'req_00000000000002', 200, '{}', now() - cast(? as interval)
                          from generate_series(1, ?) number
                        """)
                .params(apiKeyHash(), keyPrefix, sha256(""), age, count)
                .update();
    }

    int count(String keyPrefix) {
        return stripeMock
                .jdbc()
                .sql("select count(*) from stripe_mock.idempotency_record where starts_with(idempotency_key, ?)")
                .param(keyPrefix)
                .query(Integer.class)
                .single();
    }

    private byte[] apiKeyHash() {
        return sha256(stripeMock.property("stripe-mock.api-key"));
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
