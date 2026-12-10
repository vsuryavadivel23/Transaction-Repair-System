package com.repair.service;

import com.repair.domain.AuditEvent;
import com.repair.domain.AuditEventType;
import com.repair.domain.Transaction;
import com.repair.domain.TransactionStatus;
import com.repair.repository.TransactionRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;

/**
 * Step 1 of the flow: accept the request from the mobile app and persist it <b>before</b>
 * calling anything external, so the transaction can never be lost.
 */
@Service
public class TransactionIntakeService {

    private final TransactionRepository transactions;
    private final AuditService audit;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate txTemplate;
    private final Clock clock;

    public TransactionIntakeService(TransactionRepository transactions, AuditService audit,
                                    ApplicationEventPublisher events, TransactionTemplate txTemplate, Clock clock) {
        this.transactions = transactions;
        this.audit = audit;
        this.events = events;
        this.txTemplate = txTemplate;
        this.clock = clock;
    }

    public IntakeResult receive(String clientReference, String customerId, BigDecimal amount, String currency) {
        // Idempotent intake: a retried request from the app returns the original transaction.
        var existing = transactions.findByClientReference(clientReference);
        if (existing.isPresent()) {
            return new IntakeResult(existing.get(), false);
        }
        try {
            Transaction created = txTemplate.execute(status -> {
                Transaction tx = Transaction.receive(clientReference, customerId, amount,
                        currency.toUpperCase(), Instant.now(clock));
                transactions.saveAndFlush(tx);
                audit.record(tx.getId(), AuditEventType.RECEIVED, AuditEvent.SYSTEM_ACTOR, null,
                        TransactionStatus.RECEIVED, "Received from mobile app, clientReference=" + clientReference);
                events.publishEvent(new ProcessingRequested(tx.getId(), "intake"));
                return tx;
            });
            return new IntakeResult(created, true);
        } catch (DataIntegrityViolationException e) {
            // Two identical requests raced; the unique constraint on client_reference picked a winner.
            return transactions.findByClientReference(clientReference)
                    .map(tx -> new IntakeResult(tx, false))
                    .orElseThrow(() -> e);
        }
    }

    public record IntakeResult(Transaction transaction, boolean created) {
    }
}
