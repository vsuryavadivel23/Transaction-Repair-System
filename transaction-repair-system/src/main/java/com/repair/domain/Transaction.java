package com.repair.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "transactions")
public class Transaction {

    @Id
    @Column(length = 36)
    private String id;

    @Column(name = "client_reference", nullable = false, length = 64)
    private String clientReference;

    @Column(name = "customer_id", nullable = false, length = 64)
    private String customerId;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(nullable = false, length = 3)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private TransactionStatus status;

    @Column(name = "customer_code", length = 64)
    private String customerCode;

    @Column(name = "downstream_ref", length = 64)
    private String downstreamRef;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "sent_at")
    private Instant sentAt;

    @Version
    private Long version; // null until first persist, so Spring Data treats the entity as new

    protected Transaction() {
        // JPA
    }

    public static Transaction receive(String clientReference, String customerId, BigDecimal amount,
                                      String currency, Instant now) {
        Transaction t = new Transaction();
        t.id = UUID.randomUUID().toString();
        t.clientReference = clientReference;
        t.customerId = customerId;
        t.amount = amount;
        t.currency = currency;
        t.status = TransactionStatus.RECEIVED;
        t.createdAt = now;
        t.updatedAt = now;
        return t;
    }

    public void codeRetrieved(String code, Instant now) {
        this.customerCode = code;
        this.updatedAt = now;
    }

    public void park(Instant now) {
        requireStatus(TransactionStatus.PROCESSING);
        this.status = TransactionStatus.PARKED;
        this.updatedAt = now;
    }

    /**
     * Also allowed from PARKED: if a slow worker was presumed stuck and its transaction parked,
     * but the worker then got a downstream acknowledgement, the transaction really was delivered.
     */
    public void markSent(String downstreamRef, Instant now) {
        if (status != TransactionStatus.PROCESSING && status != TransactionStatus.PARKED) {
            throw new IllegalStateException("Transaction " + id + " cannot be marked SENT from " + status);
        }
        this.status = TransactionStatus.SENT;
        this.downstreamRef = downstreamRef;
        this.sentAt = now;
        this.updatedAt = now;
    }

    private void requireStatus(TransactionStatus expected) {
        if (status != expected) {
            throw new IllegalStateException(
                    "Transaction " + id + " expected status " + expected + " but was " + status);
        }
    }

    public String getId() { return id; }
    public String getClientReference() { return clientReference; }
    public String getCustomerId() { return customerId; }
    public BigDecimal getAmount() { return amount; }
    public String getCurrency() { return currency; }
    public TransactionStatus getStatus() { return status; }
    public String getCustomerCode() { return customerCode; }
    public String getDownstreamRef() { return downstreamRef; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Instant getSentAt() { return sentAt; }
    public Long getVersion() { return version; }
}
