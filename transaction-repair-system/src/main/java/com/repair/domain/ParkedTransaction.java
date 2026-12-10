package com.repair.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.UUID;

/**
 * A repair case: one row per transaction that has failed at least once.
 * The row is reused if the same transaction fails again after a retry/release,
 * so the support team always sees a single, current entry per transaction.
 * The full history lives in {@code audit_events}.
 */
@Entity
@Table(name = "parked_transactions")
public class ParkedTransaction {

    private static final int MAX_MESSAGE = 1000;

    @Id
    @Column(length = 36)
    private String id;

    @Column(name = "transaction_id", nullable = false, length = 36)
    private String transactionId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ParkState state;

    @Enumerated(EnumType.STRING)
    @Column(name = "failure_category", nullable = false, length = 20)
    private FailureCategory failureCategory;

    @Column(name = "failure_code", nullable = false, length = 50)
    private String failureCode;

    @Column(name = "failure_message", length = MAX_MESSAGE)
    private String failureMessage;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    @Column(name = "auto_retry_count", nullable = false)
    private int autoRetryCount;

    @Column(name = "next_retry_at")
    private Instant nextRetryAt;

    @Column(name = "first_parked_at", nullable = false)
    private Instant firstParkedAt;

    @Column(name = "last_failed_at", nullable = false)
    private Instant lastFailedAt;

    @Column(name = "release_count", nullable = false)
    private int releaseCount;

    @Column(name = "released_by", length = 100)
    private String releasedBy;

    @Column(name = "released_at")
    private Instant releasedAt;

    @Column(name = "release_comment", length = 500)
    private String releaseComment;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Version
    private Long version; // null until first persist, so Spring Data treats the entity as new

    protected ParkedTransaction() {
        // JPA
    }

    /** Opens a repair case for a transaction's first failure. */
    public static ParkedTransaction open(String transactionId, FailureCategory category, String code,
                                         String message, Instant nextRetryAt, Instant now) {
        ParkedTransaction p = new ParkedTransaction();
        p.id = UUID.randomUUID().toString();
        p.transactionId = transactionId;
        p.firstParkedAt = now;
        p.recordFailure(category, code, message, nextRetryAt, now);
        return p;
    }

    /**
     * Records a (new) failure and puts the case back to OPEN.
     *
     * @param nextRetryAt when the scheduler should retry automatically, or {@code null} to wait for an operator
     */
    public void recordFailure(FailureCategory category, String code, String message,
                              Instant nextRetryAt, Instant now) {
        this.state = ParkState.OPEN;
        this.failureCategory = category;
        this.failureCode = code;
        this.failureMessage = truncate(message);
        this.attemptCount++;
        this.nextRetryAt = nextRetryAt;
        this.lastFailedAt = now;
        this.resolvedAt = null;
    }

    public void startAutoRetry() {
        requireState(ParkState.OPEN);
        this.state = ParkState.RETRYING;
        this.autoRetryCount++;
        this.nextRetryAt = null;
    }

    public void release(String operator, String comment, Instant now) {
        requireState(ParkState.OPEN);
        this.state = ParkState.RELEASED;
        this.releaseCount++;
        this.releasedBy = operator;
        this.releasedAt = now;
        this.releaseComment = comment;
        this.nextRetryAt = null;
        // An operator has looked at the problem: give transient failures a fresh retry budget.
        this.autoRetryCount = 0;
    }

    public void resolve(Instant now) {
        this.state = ParkState.RESOLVED;
        this.nextRetryAt = null;
        this.resolvedAt = now;
    }

    public boolean isOpen() {
        return state == ParkState.OPEN;
    }

    private void requireState(ParkState expected) {
        if (state != expected) {
            throw new IllegalStateException(
                    "Repair case for transaction " + transactionId + " expected " + expected + " but was " + state);
        }
    }

    private static String truncate(String s) {
        return s == null || s.length() <= MAX_MESSAGE ? s : s.substring(0, MAX_MESSAGE);
    }

    public String getId() { return id; }
    public String getTransactionId() { return transactionId; }
    public ParkState getState() { return state; }
    public FailureCategory getFailureCategory() { return failureCategory; }
    public String getFailureCode() { return failureCode; }
    public String getFailureMessage() { return failureMessage; }
    public int getAttemptCount() { return attemptCount; }
    public int getAutoRetryCount() { return autoRetryCount; }
    public Instant getNextRetryAt() { return nextRetryAt; }
    public Instant getFirstParkedAt() { return firstParkedAt; }
    public Instant getLastFailedAt() { return lastFailedAt; }
    public int getReleaseCount() { return releaseCount; }
    public String getReleasedBy() { return releasedBy; }
    public Instant getReleasedAt() { return releasedAt; }
    public String getReleaseComment() { return releaseComment; }
    public Instant getResolvedAt() { return resolvedAt; }
    public Long getVersion() { return version; }
}
