package com.repair.service;

import com.repair.config.AsyncConfig;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Hands work to the worker pool <b>after commit</b>. This guarantees a worker never
 * looks for a row that is not yet visible, and that nothing is processed if the
 * request that created / released it rolled back.
 */
@Component
public class ProcessingDispatcher {

    private final TransactionProcessor processor;

    public ProcessingDispatcher(TransactionProcessor processor) {
        this.processor = processor;
    }

    @Async(AsyncConfig.PROCESSING_EXECUTOR)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onProcessingRequested(ProcessingRequested event) {
        processor.process(event.transactionId());
    }
}
