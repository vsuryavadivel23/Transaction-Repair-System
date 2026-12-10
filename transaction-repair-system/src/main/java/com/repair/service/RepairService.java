package com.repair.service;

import com.repair.domain.AuditEvent;
import com.repair.domain.AuditEventType;
import com.repair.domain.ParkState;
import com.repair.domain.ParkedTransaction;
import com.repair.domain.TransactionStatus;
import com.repair.repository.ParkedTransactionRepository;
import com.repair.repository.TransactionRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import java.time.Clock;
import java.time.Instant;

/**
 * Everything that moves a transaction out of the parking lot: manual release by the
 * support team, automatic retry by the scheduler, and recovery of stuck workers.
 */
@Service
public class RepairService {

    private final TransactionRepository transactions;
    private final ParkedTransactionRepository parked;
    private final AuditService audit;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    public RepairService(TransactionRepository transactions, ParkedTransactionRepository parked,
                         AuditService audit, ApplicationEventPublisher events, Clock clock) {
        this.transactions = transactions;
        this.parked = parked;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
    }

    /**
     * Manual release by an operator. Re-processing starts asynchronously after commit.
     *
     * @throws ConflictException if the transaction is not currently parked (already released,
     *                           being retried, or already sent): this is what prevents double processing
     */
    @Transactional
    public ParkedTransaction release(String transactionId, String operator, String comment) {
        if (!parked.existsByTransactionId(transactionId)) {
            throw new NotFoundException("No repair case for transaction " + transactionId);
        }
        // Claim first: the compare-and-set clears the persistence context, so entities are loaded after it.
        // Throwing below rolls the claim back with the rest of this transaction.
        claim(transactionId);
        ParkedTransaction p = parked.findByTransactionId(transactionId).orElseThrow();
        if (!p.isOpen()) {
            throw new ConflictException("Transaction " + transactionId + " cannot be released: repair case is "
                    + p.getState());
        }
        p.release(operator, comment, Instant.now(clock));

        audit.record(transactionId, AuditEventType.MANUAL_RELEASE, operator, TransactionStatus.PARKED,
                TransactionStatus.PROCESSING,
                "Released for re-processing (was " + p.getFailureCategory() + "/" + p.getFailureCode() + ")"
                        + (comment == null || comment.isBlank() ? "" : ". Comment: " + comment));
        events.publishEvent(new ProcessingRequested(transactionId, "manual-release:" + operator));
        return p;
    }

    /** Called by the scheduler for TECHNICAL / DOWNSTREAM cases whose backoff has elapsed. */
    @Transactional
    public boolean autoRetry(String transactionId) {
        if (transactions.transition(transactionId, TransactionStatus.PARKED, TransactionStatus.PROCESSING,
                Instant.now(clock)) != 1) {
            return false; // released by an operator in the meantime
        }
        ParkedTransaction p = parked.findByTransactionId(transactionId).orElse(null);
        if (p == null || p.getState() != ParkState.OPEN || p.getNextRetryAt() == null) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly(); // undo the claim
            return false;
        }
        p.startAutoRetry();
        audit.record(transactionId, AuditEventType.AUTO_RETRY, AuditEvent.SYSTEM_ACTOR, TransactionStatus.PARKED,
                TransactionStatus.PROCESSING, "Automatic retry #" + p.getAutoRetryCount()
                        + " after " + p.getFailureCategory() + "/" + p.getFailureCode());
        events.publishEvent(new ProcessingRequested(transactionId, "auto-retry"));
        return true;
    }

    private void claim(String transactionId) {
        int updated = transactions.transition(transactionId, TransactionStatus.PARKED,
                TransactionStatus.PROCESSING, Instant.now(clock));
        if (updated != 1) {
            throw new ConflictException("Transaction " + transactionId
                    + " is no longer parked (it was released or retried by someone else)");
        }
    }
}
