package com.commerce.stripemock.stripeapi;

import java.time.Instant;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Each write starts its own transaction, or joins the transaction of its caller.
 *
 * <p>Do not set {@code clearAutomatically} here. It would drop a new object that the work persisted but Hibernate has
 * not inserted yet, and the client would get the ID of an object that does not exist.
 */
@Repository
interface IdempotencyRecords extends JpaRepository<IdempotencyRecord, IdempotencyRecordId> {

    /** 1: the call owns the key. 0: another call was first. A plain insert would throw instead. */
    @Transactional
    @Modifying
    @Query("""
        insert into IdempotencyRecord (apiKeyHash, idempotencyKey, requestHash, requestId, createdAt)
         values (:apiKeyHash, :idempotencyKey, :requestHash, :requestId, :now)
         on conflict (apiKeyHash, idempotencyKey) do nothing
        """)
    int insertClaim(byte[] apiKeyHash, String idempotencyKey, byte[] requestHash, String requestId, Instant now);

    /**
     * 0: the claim of this call is gone. The request ID limits the update to its own claim, and the empty status protects
     * a saved reply.
     */
    @Transactional
    @Modifying
    @Query("""
    update IdempotencyRecord record set record.responseStatus = :status, record.responseBody = :body
    where record.apiKeyHash = :apiKeyHash and record.idempotencyKey = :idempotencyKey
    and record.requestId = :requestId and record.responseStatus is null
""")
    int saveReply(byte[] apiKeyHash, String idempotencyKey, String requestId, short status, String body);

    /** Deletes only the claim of this call, and never a saved reply. */
    @Transactional
    @Modifying
    @Query("""
            delete from IdempotencyRecord r
             where r.apiKeyHash = :apiKeyHash and r.idempotencyKey = :key
               and r.requestId = :requestId and r.responseStatus is null
            """)
    int deleteClaim(byte[] apiKeyHash, String key, String requestId);

    /** Only for the start, before the port opens: no claim is live then. */
    @Transactional
    @Modifying
    @Query("delete from IdempotencyRecord r where r.responseStatus is null")
    int deleteAllClaims();

    /** At most {@code batchSize} rows, the oldest first. PostgreSQL has no limit for a delete, so the subquery picks the rows. */
    @Transactional
    @Modifying
    @Query("""
    delete from IdempotencyRecord record
    where (record.apiKeyHash, record.idempotencyKey) in (
    select old.apiKeyHash, old.idempotencyKey from IdempotencyRecord old
    where old.createdAt < :createdBefore order by old.createdAt limit :batchSize)
   """)
    int deleteOldBatch(Instant createdBefore, int batchSize);
}
