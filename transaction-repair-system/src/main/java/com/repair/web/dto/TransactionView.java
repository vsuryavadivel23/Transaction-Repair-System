package com.repair.web.dto;

import com.repair.domain.Transaction;
import com.repair.domain.TransactionStatus;

import java.math.BigDecimal;
import java.time.Instant;

public record TransactionView(
        String id,
        String clientReference,
        String customerId,
        BigDecimal amount,
        String currency,
        TransactionStatus status,
        String customerCode,
        String downstreamRef,
        Instant createdAt,
        Instant updatedAt,
        Instant sentAt) {

    public static TransactionView of(Transaction t) {
        return new TransactionView(t.getId(), t.getClientReference(), t.getCustomerId(), t.getAmount(),
                t.getCurrency(), t.getStatus(), t.getCustomerCode(), t.getDownstreamRef(),
                t.getCreatedAt(), t.getUpdatedAt(), t.getSentAt());
    }
}
