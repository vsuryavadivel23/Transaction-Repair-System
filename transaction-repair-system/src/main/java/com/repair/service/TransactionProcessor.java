package com.repair.service;

import com.repair.config.RetryProperties;
import com.repair.domain.AuditEvent;
import com.repair.domain.AuditEventType;
import com.repair.domain.FailureCategory;
import com.repair.domain.ParkedTransaction;
import com.repair.domain.Transaction;
import com.repair.domain.TransactionStatus;
import com.repair.integration.CodeLookupException;
import com.repair.integration.CodeServiceClient;
import com.repair.integration.DownstreamClient;
import com.repair.integration.DownstreamException;
import com.repair.repository.ParkedTransactionRepository;
import com.repair.repository.TransactionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;

/**
 * Runs steps 3-4 of the flow (getCode, then send downstream) for one transaction.
 *
 * <p>External calls are made <b>outside</b> database transactions so a slow API never holds
 * DB locks. Each state change is its own short transaction together with its audit record.
 * Any failure ends in {@link #park}, so a transaction is never silently dropped.</p>
 */
@Service
public class TransactionProcessor {

    private static final Logger log = LoggerFactory.getLogger(TransactionProcessor.class);

    private final TransactionRepository transactions;
    private final ParkedTransactionRepository parked;
    private final CodeServiceClient codeService;
    private final DownstreamClient downstream;
    private final AuditService audit;
    private final RetryProperties retry;
    private final TransactionTemplate txTemplate;
    private final Clock clock;

    public TransactionProcessor(TransactionRepository transactions, ParkedTransactionRepository parked,
                                CodeServiceClient codeService, DownstreamClient downstream, AuditService audit,
                                RetryProperties retry, TransactionTemplate txTemplate, Clock clock) {
        this.transactions = transactions;
        this.parked = parked;
        this.codeService = codeService;
        this.downstream = downstream;
        this.audit = audit;
        this.retry = retry;
        this.txTemplate = txTemplate;
        this.clock = clock;
    }

    public void process(String transactionId) {
        if (!claim(transactionId)) {
            return;
        }
        try {
            Transaction tx = transactions.findById(transactionId).orElseThrow();

            if (tx.getCustomerCode() == null) {
                String code = codeService.getCode(tx.getCustomerId());
                tx = saveCode(transactionId, code);
            }
            // else: code obtained on an earlier attempt (failure was downstream); don't call getCode again.

            String downstreamRef = downstream.send(tx);
            markSent(transactionId, downstreamRef);

        } catch (CodeLookupException e) {
            park(transactionId, e.getCategory(), e.getFailureCode(), e.getMessage());
        } catch (DownstreamException e) {
            park(transactionId, FailureCategory.DOWNSTREAM, e.getFailureCode(), e.getMessage());
        } catch (RuntimeException e) {
            log.error("Unexpected error processing transaction {}", transactionId, e);
            park(transactionId, FailureCategory.TECHNICAL, "UNEXPECTED_ERROR", e.toString());
        }
    }

    /**
     * New transactions arrive as RECEIVED and are claimed here. Retries and releases are
     * claimed (PARKED -> PROCESSING) by {@link RepairService} before the event is published.
     */
    private boolean claim(String transactionId) {
        Boolean ok = txTemplate.execute(s -> {
            Transaction tx = transactions.findById(transactionId).orElse(null);
            if (tx == null) {
                log.warn("Transaction {} not found, skipping", transactionId);
                return false;
            }
            if (tx.getStatus() == TransactionStatus.PROCESSING) {
                return true;
            }
            if (tx.getStatus() == TransactionStatus.RECEIVED
                    && transactions.transition(transactionId, TransactionStatus.RECEIVED,
                    TransactionStatus.PROCESSING, now()) == 1) {
                audit.record(transactionId, AuditEventType.PROCESSING_STARTED, AuditEvent.SYSTEM_ACTOR,
                        TransactionStatus.RECEIVED, TransactionStatus.PROCESSING, "Calling getCode");
                return true;
            }
            log.info("Transaction {} is {}, nothing to process", transactionId, tx.getStatus());
            return false;
        });
        return Boolean.TRUE.equals(ok);
    }

    private Transaction saveCode(String transactionId, String code) {
        return txTemplate.execute(s -> {
            Transaction tx = transactions.findById(transactionId).orElseThrow();
            tx.codeRetrieved(code, now());
            audit.record(transactionId, AuditEventType.CODE_RETRIEVED, AuditEvent.SYSTEM_ACTOR,
                    tx.getStatus(), tx.getStatus(), "getCode returned " + code);
            return tx;
        });
    }

    private void markSent(String transactionId, String downstreamRef) {
        txTemplate.executeWithoutResult(s -> {
            Transaction tx = transactions.findById(transactionId).orElseThrow();
            TransactionStatus from = tx.getStatus();
            tx.markSent(downstreamRef, now());
            parked.findByTransactionId(transactionId).ifPresent(p -> p.resolve(now()));
            audit.record(transactionId, AuditEventType.SENT, AuditEvent.SYSTEM_ACTOR, from,
                    TransactionStatus.SENT, "Accepted downstream, ref=" + downstreamRef);
        });
        log.info("Transaction {} sent downstream ({})", transactionId, downstreamRef);
    }

    void park(String transactionId, FailureCategory category, String failureCode, String message) {
        txTemplate.executeWithoutResult(s -> {
            Transaction tx = transactions.findById(transactionId).orElseThrow();
            if (tx.getStatus() != TransactionStatus.PROCESSING) {
                log.warn("Not parking {}: status is already {}", transactionId, tx.getStatus());
                return;
            }
            Instant now = now();
            tx.park(now);

            ParkedTransaction p = parked.findByTransactionId(transactionId).orElse(null);
            int autoRetriesUsed = p == null ? 0 : p.getAutoRetryCount();
            Instant nextRetryAt = nextRetry(category, autoRetriesUsed, now);
            if (p == null) {
                p = parked.save(ParkedTransaction.open(transactionId, category, failureCode, message, nextRetryAt, now));
            } else {
                p.recordFailure(category, failureCode, message, nextRetryAt, now);
            }

            String plan = nextRetryAt != null
                    ? "auto-retry " + (p.getAutoRetryCount() + 1) + "/" + retry.maxAutoRetries() + " at " + nextRetryAt
                    : "waiting for manual release";
            audit.record(transactionId, AuditEventType.PARKED, AuditEvent.SYSTEM_ACTOR, TransactionStatus.PROCESSING,
                    TransactionStatus.PARKED, category + "/" + failureCode + ": " + message + " -> " + plan);
        });
        log.warn("Transaction {} parked: {}/{} {}", transactionId, category, failureCode, message);
    }

    private Instant nextRetry(FailureCategory category, int autoRetriesUsed, Instant now) {
        if (!category.isAutoRetryable() || autoRetriesUsed >= retry.maxAutoRetries()) {
            return null;
        }
        return now.plus(retry.backoffFor(autoRetriesUsed + 1));
    }

    private Instant now() {
        return Instant.now(clock);
    }
}
