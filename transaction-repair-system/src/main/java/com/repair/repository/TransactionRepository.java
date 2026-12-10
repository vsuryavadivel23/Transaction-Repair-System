package com.repair.repository;

import com.repair.domain.Transaction;
import com.repair.domain.TransactionStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface TransactionRepository extends JpaRepository<Transaction, String> {

    Optional<Transaction> findByClientReference(String clientReference);

    List<Transaction> findTop200ByOrderByCreatedAtDesc();

    List<Transaction> findTop200ByStatusOrderByCreatedAtDesc(TransactionStatus status);

    List<Transaction> findByStatusAndUpdatedAtBefore(TransactionStatus status, Instant cutoff);

    /**
     * Atomic compare-and-set on the status column. This is the single gate that decides
     * who may (re)process a transaction: if two operators release the same transaction,
     * or an operator and the retry scheduler race, exactly one update returns 1.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update Transaction t
               set t.status = :to, t.updatedAt = :now, t.version = t.version + 1
             where t.id = :id and t.status = :from
            """)
    int transition(@Param("id") String id,
                   @Param("from") TransactionStatus from,
                   @Param("to") TransactionStatus to,
                   @Param("now") Instant now);
}
