package com.repair.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** Immutable, append-only record of something that happened to a transaction. */
@Entity
@Table(name = "audit_events")
public class AuditEvent {

    public static final String SYSTEM_ACTOR = "system";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "transaction_id", nullable = false, length = 36, updatable = false)
    private String transactionId;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", nullable = false, length = 40, updatable = false)
    private AuditEventType eventType;

    @Column(nullable = false, length = 100, updatable = false)
    private String actor;

    @Enumerated(EnumType.STRING)
    @Column(name = "from_status", length = 20, updatable = false)
    private TransactionStatus fromStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "to_status", length = 20, updatable = false)
    private TransactionStatus toStatus;

    @Column(length = 1000, updatable = false)
    private String details;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    protected AuditEvent() {
        // JPA
    }

    public AuditEvent(String transactionId, AuditEventType eventType, String actor,
                      TransactionStatus fromStatus, TransactionStatus toStatus,
                      String details, Instant occurredAt) {
        this.transactionId = transactionId;
        this.eventType = eventType;
        this.actor = actor;
        this.fromStatus = fromStatus;
        this.toStatus = toStatus;
        this.details = details != null && details.length() > 1000 ? details.substring(0, 1000) : details;
        this.occurredAt = occurredAt;
    }

    public Long getId() { return id; }
    public String getTransactionId() { return transactionId; }
    public AuditEventType getEventType() { return eventType; }
    public String getActor() { return actor; }
    public TransactionStatus getFromStatus() { return fromStatus; }
    public TransactionStatus getToStatus() { return toStatus; }
    public String getDetails() { return details; }
    public Instant getOccurredAt() { return occurredAt; }
}
