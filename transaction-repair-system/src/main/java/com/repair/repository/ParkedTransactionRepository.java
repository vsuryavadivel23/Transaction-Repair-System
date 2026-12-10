package com.repair.repository;

import com.repair.domain.ParkState;
import com.repair.domain.ParkedTransaction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface ParkedTransactionRepository extends JpaRepository<ParkedTransaction, String> {

    Optional<ParkedTransaction> findByTransactionId(String transactionId);

    boolean existsByTransactionId(String transactionId);

    List<ParkedTransaction> findByStateInOrderByLastFailedAtDesc(List<ParkState> states);

    @Query("""
            select p.transactionId from ParkedTransaction p
             where p.state = com.repair.domain.ParkState.OPEN
               and p.nextRetryAt is not null and p.nextRetryAt <= :now
             order by p.nextRetryAt
            """)
    List<String> findDueForAutoRetry(@Param("now") Instant now);
}
