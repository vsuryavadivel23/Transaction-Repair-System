package com.repair.service;

import com.repair.domain.AuditEvent;
import com.repair.domain.AuditEventType;
import com.repair.domain.TransactionStatus;
import com.repair.repository.AuditEventRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

/**
 * Writes audit events in the <b>same</b> database transaction as the state change they
 * describe, so a state change can never be committed without its audit record (and vice versa).
 */
@Service
public class AuditService {

    private final AuditEventRepository repository;
    private final Clock clock;

    public AuditService(AuditEventRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(String transactionId, AuditEventType type, String actor,
                       TransactionStatus from, TransactionStatus to, String details) {
        repository.save(new AuditEvent(transactionId, type, actor, from, to, details, Instant.now(clock)));
    }

    @Transactional(readOnly = true)
    public List<AuditEvent> history(String transactionId) {
        return repository.findByTransactionIdOrderByIdAsc(transactionId);
    }

    @Transactional(readOnly = true)
    public List<AuditEvent> recent() {
        return repository.findTop200ByOrderByIdDesc();
    }
}
