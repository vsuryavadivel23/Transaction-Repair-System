package com.repair.service;

import com.repair.config.AsyncConfig;
import com.repair.config.RetryProperties;
import com.repair.domain.FailureCategory;
import com.repair.domain.Transaction;
import com.repair.domain.TransactionStatus;
import com.repair.repository.ParkedTransactionRepository;
import com.repair.repository.TransactionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.Executor;

/**
 * Background housekeeping:
 * <ol>
 *   <li>retries TECHNICAL / DOWNSTREAM failures whose backoff has elapsed;</li>
 *   <li>recovers transactions whose worker died (app crash / restart) so none stays in limbo.</li>
 * </ol>
 */
@Component
public class RetryScheduler {

    private static final Logger log = LoggerFactory.getLogger(RetryScheduler.class);

    private final ParkedTransactionRepository parked;
    private final TransactionRepository transactions;
    private final RepairService repairService;
    private final TransactionProcessor processor;
    private final RetryProperties retry;
    private final Executor executor;
    private final Clock clock;

    public RetryScheduler(ParkedTransactionRepository parked, TransactionRepository transactions,
                          RepairService repairService, TransactionProcessor processor, RetryProperties retry,
                          @Qualifier(AsyncConfig.PROCESSING_EXECUTOR) Executor executor, Clock clock) {
        this.parked = parked;
        this.transactions = transactions;
        this.repairService = repairService;
        this.processor = processor;
        this.retry = retry;
        this.executor = executor;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${app.retry.poll-interval-ms}", initialDelayString = "${app.retry.poll-interval-ms}")
    public void run() {
        retryDueTransactions();
        recoverStuckTransactions();
    }

    void retryDueTransactions() {
        for (String transactionId : parked.findDueForAutoRetry(Instant.now(clock))) {
            try {
                if (repairService.autoRetry(transactionId)) {
                    log.info("Auto-retry scheduled for {}", transactionId);
                }
            } catch (RuntimeException e) {
                log.warn("Auto-retry of {} skipped: {}", transactionId, e.getMessage());
            }
        }
    }

    void recoverStuckTransactions() {
        Instant cutoff = Instant.now(clock).minus(retry.stuckProcessingThreshold());

        // Worker died mid-flight: park it. Re-sending later is safe thanks to the downstream idempotency key.
        for (Transaction tx : transactions.findByStatusAndUpdatedAtBefore(TransactionStatus.PROCESSING, cutoff)) {
            processor.park(tx.getId(), FailureCategory.TECHNICAL, "STUCK_PROCESSING",
                    "No result after " + retry.stuckProcessingThreshold() + " (worker crashed or restarted)");
        }
        // Persisted but never dispatched (crash between commit and hand-off): dispatch again.
        for (Transaction tx : transactions.findByStatusAndUpdatedAtBefore(TransactionStatus.RECEIVED, cutoff)) {
            log.info("Re-dispatching transaction {} left in RECEIVED", tx.getId());
            executor.execute(() -> processor.process(tx.getId()));
        }
    }
}
